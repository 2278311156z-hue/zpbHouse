package io.zpb.house.dao;

import static io.zpb.house.dao.BackupFiles.DB;
import static io.zpb.house.dao.BackupFiles.INDEX;
import static io.zpb.house.dao.BackupFiles.SIZE;
import static io.zpb.house.dao.BackupFiles.check;
import static io.zpb.house.dao.BackupFiles.directory;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.slf4j.LoggerFactory;

/** 仅交换业务快照。ZIP 中的目录名不能决定写入位置，也不能直接成为恢复标记。 */
public final class BackupArchive {
    public static final long MAX_UPLOAD = 8L << 30;
    private static final long MAX_EXPANDED = 16L << 30;
    private static final long MINIMUM_FREE = 256L << 20;
    private static final int MAX_ENTRIES = 100_000;
    private static final Pattern PHOTO = Pattern.compile("photos/[a-f0-9-]{36}(-thumb)?\\.jpg");
    private final Path root;
    private final BackupFiles files;

    private final BackupCatalog catalog;

    BackupArchive(Path root, BackupFiles files, BackupCatalog catalog) {
        this.root = root;
        this.files = files;
        this.catalog = catalog;
    }

    record Snapshot(Path dir, List<String> photos, long createdAt, Path cleanupRoot) implements AutoCloseable {
        @Override
        public void close() {
            if (cleanupRoot == null) return;
            try {
                BackupFiles.removeSnapshot(cleanupRoot, dir);
            } catch (IOException busy) {
                LoggerFactory.getLogger(BackupArchive.class).warn("暂时无法清理快照校验目录");
            }
        }
    }

    /** 已在本机登记的 ZIP 按摘要验证后直接发送，旧快照目录仍可按原格式导出。 */
    public void write(String id, OutputStream target) throws IOException, SQLException {
        Path path = files.zip(id);
        String hash = catalog.hash(id);
        if (hash != null) {
            check(hash.equals(BackupFiles.digest(path)));
            Files.copy(path, target);
            return;
        }
        try (var selected = open(id)) {
            pack(id, selected.dir().resolve(DB), selected.dir().resolve("photos"), null, selected.photos(), target);
        }
    }

    Snapshot open(String id) throws IOException, SQLException {
        Path path = files.zip(id);
        String hash = catalog.hash(id);
        if (hash != null) check(hash.equals(BackupFiles.digest(path)));
        if (BackupFiles.file(path)) return extract(path, hash != null);
        Path dir = files.folder(id);
        return new Snapshot(dir, BackupFiles.verify(dir), Long.parseLong(id.substring(0, 13)), null);
    }

    boolean hasSummary(Path archive) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            var summary = zip.getEntry(prefix(zip) + SIZE);
            if (summary == null || summary.getSize() <= 0 || summary.getSize() >= 64) return false;
            try (var in = zip.getInputStream(summary)) {
                return new String(in.readNBytes(64), StandardCharsets.UTF_8).startsWith(BackupFiles.FORMAT + " ");
            }
        }
    }

    void create(String id, Path db, Path photos, Path fallback, List<String> names, String protectedId, String day)
            throws IOException, SQLException {
        Path staging = Files.createTempFile(root, ".packing-", ".tmp");
        try {
            try (var out = Files.newOutputStream(staging)) {
                pack(id, db, photos, fallback, names, out);
            }
            // 在发布及轮换前从成品逐项重读，验证 ZIP、数据库、照片和清单。
            try (var checked = extract(staging, true)) {
                check(checked.photos().equals(names));
            }
            catalog.publish(staging, id, protectedId, day);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static void pack(String id, Path db, Path photos, Path fallback, List<String> names, OutputStream target)
            throws IOException {
        try (var zip = new ZipOutputStream(new BufferedOutputStream(target))) {
            zip.setLevel(1);
            var manifest = new Properties();
            manifest.setProperty("format", BackupFiles.FORMAT);
            manifest.setProperty(DB, add(zip, id + "/" + DB, db));
            long size = Files.size(db);
            zip.putNextEntry(new ZipEntry(id + "/photos/"));
            zip.closeEntry();
            for (String name : names) {
                Path source = photos.resolve(name);
                // 仅恢复前安全副本可使用已验证的目标快照补齐本机缺图。
                if (fallback != null && Files.notExists(source, NOFOLLOW_LINKS)) source = fallback.resolve(name);
                manifest.setProperty(name, add(zip, id + "/photos/" + name, source));
                size += Files.size(source);
            }
            zip.putNextEntry(new ZipEntry(id + "/" + INDEX));
            manifest.store(zip, "Qiju");
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(id + "/" + SIZE));
            zip.write((BackupFiles.FORMAT + " " + size).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private static String add(ZipOutputStream zip, String name, Path source) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        var hash = BackupFiles.writeAndDigest(source, zip);
        zip.closeEntry();
        return hash;
    }

    /** 先接收并校验整个 ZIP，沿用备份时间但重新分配本机编号，避免覆盖同名快照。 */
    public String read(InputStream source, long length) throws IOException, SQLException {
        Files.createDirectories(root);
        check(directory(root) && !files.hasPending() && length > 0 && length <= MAX_UPLOAD);
        checkSpace(length);
        var archive = Files.createTempFile(root, ".upload-", ".tmp");
        try {
            try (var out = Files.newOutputStream(archive)) {
                copyExactly(source, out, length);
            }
            String id;
            try (var selected = extract(archive, false)) {
                id = BackupFiles.newId(selected.createdAt(), "import");
            }
            catalog.publish(archive, id, null, null);
            return id;
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    private Snapshot extract(Path archive, boolean managed) throws IOException, SQLException {
        var temp = Files.createTempDirectory(root, ".checking-");
        try {
            Files.createDirectory(temp.resolve("photos"));
            try (var zip = new ZipFile(archive.toFile())) {
                check(zip.size() >= 3 && (managed || zip.size() <= MAX_ENTRIES));
                String prefix = prefix(zip);
                var names = new HashSet<String>();
                long remaining = Files.getFileStore(root).getUsableSpace() - MINIMUM_FREE;
                if (!managed) remaining = Math.min(MAX_EXPANDED, remaining);
                long timestamp = 0;
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String path = path(entry);
                    check(path.startsWith(prefix));
                    String name = path.substring(prefix.length());
                    check(names.add(name));
                    if (path.endsWith("/")) {
                        check((name.isEmpty() || name.equals("photos/")) && entry.getSize() == 0);
                        continue;
                    }
                    check(entry.getSize() > 0
                            && entry.getSize() <= remaining
                            && entry.getSize() <= limit(name, managed));
                    remaining -= entry.getSize();
                    if (name.equals(SIZE)) timestamp = entry.getTime();
                    unpack(zip, entry, temp.resolve(name));
                }
                names.remove("");
                names.remove("photos/");
                check(names.containsAll(List.of(DB, INDEX, SIZE)));
                var photos = BackupFiles.verify(temp);
                check(names.size() == photos.size() + 3);
                return new Snapshot(temp, photos, backupTime(prefix, timestamp), root);
            }
        } catch (IOException | SQLException | RuntimeException failure) {
            if (directory(temp)) BackupFiles.removeSnapshot(root, temp);
            throw failure;
        }
    }

    private void checkSpace(long bytes) throws IOException {
        check(Files.getFileStore(root).getUsableSpace() - MINIMUM_FREE >= bytes);
    }

    private static String path(ZipEntry entry) {
        return entry.getName().replace('\\', '/');
    }

    // 压缩单份快照目录或直接压缩其中的文件都可用。多份快照和任意层级目录不能混合导入。
    private static String prefix(ZipFile zip) throws IOException {
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            String name = path(entries.nextElement());
            if (name.equals(INDEX)) return "";
            if (!name.endsWith("/" + INDEX)) continue;
            String outer = name.substring(0, name.length() - INDEX.length() - 1);
            check(!outer.isBlank()
                    && !outer.equals(".")
                    && !outer.equals("..")
                    && !outer.contains("/")
                    && !outer.contains(":")
                    && !outer.contains("\0"));
            return outer + "/";
        }
        throw new IOException("未找到快照清单");
    }

    private static long backupTime(String prefix, long timestamp) {
        if (!prefix.isEmpty() && BackupFiles.validId(prefix.substring(0, prefix.length() - 1))) {
            return Long.parseLong(prefix.substring(0, 13));
        }
        // 旧版快照的创建时间仅在文件夹名中，平铺打包时使用摘要的写入时间。
        return timestamp >= 1_000_000_000_000L && timestamp < 10_000_000_000_000L
                ? timestamp
                : System.currentTimeMillis();
    }

    private static long limit(String name, boolean managed) throws IOException {
        return switch (name) {
            case DB -> managed ? Long.MAX_VALUE : MAX_EXPANDED;
            case INDEX -> managed ? 128L << 20 : 16L << 20;
            case SIZE -> 64;
            default -> {
                check(PHOTO.matcher(name).matches());
                yield 32L << 20;
            }
        };
    }

    private static void unpack(ZipFile zip, ZipEntry entry, Path target) throws IOException {
        var crc = new CRC32();
        try (var in = new CheckedInputStream(new BufferedInputStream(zip.getInputStream(entry)), crc);
                var out = Files.newOutputStream(target, CREATE_NEW)) {
            copyExactly(in, out, entry.getSize());
        }
        check(crc.getValue() == entry.getCrc());
    }

    private static void copyExactly(InputStream in, OutputStream out, long expected) throws IOException {
        var buffer = new byte[64 * 1024];
        long remaining = expected;
        for (int count = in.read(buffer); count >= 0; count = in.read(buffer)) {
            check(count <= remaining);
            out.write(buffer, 0, count);
            remaining -= count;
        }
        check(remaining == 0);
    }
}
