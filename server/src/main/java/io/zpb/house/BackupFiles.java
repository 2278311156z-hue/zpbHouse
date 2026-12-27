package io.zpb.house;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;

/** 快照只含完整业务库和它引用的照片，不包含授权、日志、程序配置或备份自身。 */
final class BackupFiles {
    record Item(String id, String kind, long createdAt, long size) {}

    private static final Pattern ID = Pattern.compile("([0-9]{13})-(auto|manual|safety)-[a-f0-9]{12}");
    private static final String FORMAT = Application.DEMO ? "qiju-demo-1" : "qiju-prod-1";
    private static final String DB = "house.db", INDEX = "manifest.properties", SIZE = "summary.txt";
    private final Db db;
    private final Path root;
    private final Path pending;

    BackupFiles(Db db) {
        this.db = db;
        root = db.dir().resolve("backups");
        pending = root.resolve("pending.txt");
    }

    private static void check(boolean ok) throws IOException {
        if (!ok) throw new IOException("房管备份内容不完整或格式不符");
    }

    private static boolean directory(Path dir) {
        return Files.isDirectory(dir, NOFOLLOW_LINKS);
    }

    private static boolean file(Path path) {
        return Files.isRegularFile(path, NOFOLLOW_LINKS);
    }

    private Path folder(String id) throws IOException {
        check(directory(root) && ID.matcher(id).matches());
        Path dir = root.resolve(id);
        check(directory(dir) && directory(dir.resolve("photos")));
        return dir;
    }

    private static Properties index(Path dir) throws IOException {
        var manifest = dir.resolve(INDEX);
        check(file(manifest));
        var properties = new Properties();
        try (var in = Files.newInputStream(manifest)) {
            properties.load(in);
        }
        check(FORMAT.equals(properties.getProperty("format")));
        return properties;
    }

    List<Item> list() throws IOException {
        if (Files.notExists(root)) return List.of();
        check(directory(root));
        var items = new ArrayList<Item>();
        try (var entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                String id = entry.getFileName().toString();
                var match = ID.matcher(id);
                if (!match.matches()) continue;
                try {
                    // 列表只读小型摘要，避免每次刷新都重新读取所有照片的校验清单。
                    var dir = folder(id);
                    var text = dir.resolve(SIZE);
                    check(file(text) && file(dir.resolve(INDEX)) && file(dir.resolve(DB)));
                    var summary = Files.readString(text).split(" ");
                    check(summary.length == 2 && FORMAT.equals(summary[0]));
                    items.add(new Item(id, match.group(2), Long.parseLong(match.group(1)), Long.parseLong(summary[1])));
                } catch (IOException | IllegalArgumentException invalid) {
                    LoggerFactory.getLogger(BackupFiles.class).warn("备份清单不可用，已跳过 {}", id);
                }
            }
        }
        items.sort(Comparator.comparingLong(Item::createdAt).reversed());
        return items;
    }

    boolean hasPending() {
        return directory(root) && file(pending);
    }

    String pendingId() throws IOException {
        return hasPending() ? Files.readString(pending).trim() : "";
    }

    private static String digest(Path path) throws IOException {
        check(file(path));
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            try (var in = new DigestInputStream(Files.newInputStream(path), hash)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static List<String> validateDatabase(Path snapshot) throws SQLException, IOException {
        check(file(snapshot));
        var photos = new ArrayList<String>();
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + snapshot);
                var s = c.createStatement()) {
            s.execute("PRAGMA query_only=ON");
            try (var r = s.executeQuery("PRAGMA integrity_check")) {
                check(r.next() && "ok".equals(r.getString(1)));
            }
            try (var r = s.executeQuery("PRAGMA foreign_key_check")) {
                check(!r.next());
            }
            try (var r = s.executeQuery("SELECT 1 FROM users WHERE admin=1 AND enabled=1")) {
                check(r.next());
            }
            try (var r = s.executeQuery(
                    """
                    SELECT count(*) FROM sqlite_schema WHERE type='table' AND name IN
                    ('houses','house_history','house_photos','house_follows','address_community','leases','lease_payments')
                    """)) {
                check(r.next() && r.getInt(1) == 7);
            }
            // 移除照片是软删除，保留历史文件及回收站内容。路径只从校验过的服务端 UUID 生成。
            try (var r = s.executeQuery("SELECT storage_key FROM house_photos")) {
                while (r.next()) {
                    String key = r.getString(1);
                    check(key.matches("[a-f0-9-]{36}"));
                    photos.add(key + ".jpg");
                    photos.add(key + "-thumb.jpg");
                }
            }
        }
        return photos;
    }

    private static void copyPhoto(Path source, Path previous, Path target) throws IOException {
        // 不能链接到在线文件。只在独立备份之间复用同名且内容一致的只读照片。
        if (previous != null
                && file(previous)
                && !Files.isSameFile(previous, source)
                && Files.mismatch(source, previous) == -1) {
            try {
                Files.createLink(target, previous);
                return;
            } catch (UnsupportedOperationException | IOException noHardLinks) {
                // FAT / exFAT 等不支持硬链接的分区回退到普通复制。
            }
        }
        Files.copy(source, target);
    }

    /** VACUUM INTO 包含 WAL 中已提交的内容。照片先写文件再插入索引，之后从不原地修改。 */
    Item create(String kind, long now, Path recoveryPhotos) throws IOException, SQLException {
        Files.createDirectories(root);
        check(directory(root));
        String id = now + "-" + kind + "-" + UUID.randomUUID().toString().substring(24);
        check(ID.matcher(id).matches());
        var previous = list();
        var prior = previous.isEmpty() ? null : folder(previous.getFirst().id()).resolve("photos");
        var temp = Files.createTempDirectory(root, ".building-");
        var snapshot = temp.resolve(DB);
        try {
            try (var c = db.open();
                    var q = c.prepareStatement("VACUUM INTO ?")) {
                q.setString(1, snapshot.toString());
                q.execute();
            }
            var names = validateDatabase(snapshot);
            var manifest = new Properties();
            manifest.setProperty("format", FORMAT);
            manifest.setProperty(DB, digest(snapshot));
            long size = Files.size(snapshot);
            var output = Files.createDirectory(temp.resolve("photos"));
            var photos = db.dir().resolve("photos");
            check(names.isEmpty() || directory(photos));
            for (var name : names) {
                Path source = photos.resolve(name), target = output.resolve(name);
                // 缺图恢复时使用已通过校验的同一 UUID 照片补齐安全副本。
                if (Files.notExists(source) && recoveryPhotos != null) source = recoveryPhotos.resolve(name);
                check(file(source));
                copyPhoto(source, prior == null ? null : prior.resolve(name), target);
                manifest.setProperty(name, digest(target));
                size += Files.size(target);
            }
            Files.writeString(temp.resolve(SIZE), FORMAT + " " + size);
            try (var out = Files.newOutputStream(temp.resolve(INDEX))) {
                manifest.store(out, "Qiju");
            }
            Files.move(temp, root.resolve(id), ATOMIC_MOVE);
            return new Item(id, kind, now, size);
        } finally {
            if (directory(temp)) removeSnapshot(temp);
        }
    }

    private void removeSnapshot(Path dir) throws IOException {
        // 不跟随目录链接，且只清理由本程序创建的快照文件。
        check(root.equals(dir.getParent()) && directory(dir));
        var images = dir.resolve("photos");
        if (directory(images)) {
            try (var entries = Files.newDirectoryStream(images)) {
                for (var entry : entries) {
                    if (entry.getFileName().toString().matches("[a-f0-9-]{36}(-thumb)?\\.jpg") && file(entry))
                        Files.delete(entry);
                }
            }
            Files.delete(images);
        }
        for (String name : List.of(DB, DB + "-journal", DB + "-wal", DB + "-shm", INDEX, SIZE)) {
            if (file(dir.resolve(name))) Files.delete(dir.resolve(name));
        }
        Files.delete(dir);
    }

    void daily(long now) throws IOException, SQLException {
        if (hasPending()) return;
        var zone = ZoneId.of("Asia/Shanghai");
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        var automatic = list().stream().filter(x -> x.kind().equals("auto")).toList();
        if (automatic.stream().noneMatch(x -> Instant.ofEpochMilli(x.createdAt())
                .atZone(zone)
                .toLocalDate()
                .equals(today))) {
            try (var c = db.open();
                    var q = c.createStatement();
                    var users = q.executeQuery("SELECT 1 FROM users WHERE admin=1 AND enabled=1")) {
                if (!users.next()) return;
            }
            create("auto", now, null);
            automatic = list().stream().filter(x -> x.kind().equals("auto")).toList();
        }
        for (var old : automatic.stream().skip(7).toList()) removeSnapshot(folder(old.id()));
    }

    private List<String> verify(Path dir) throws IOException, SQLException {
        var manifest = index(dir);
        var snapshot = dir.resolve(DB);
        check(digest(snapshot).equals(manifest.getProperty(DB)));
        var names = validateDatabase(snapshot);
        for (var name : names) check(digest(dir.resolve("photos").resolve(name)).equals(manifest.getProperty(name)));
        return names;
    }

    void prepare(String id) throws SQLException, IOException {
        check(!hasPending());
        verify(folder(id));
        var temp = Files.createTempFile(root, ".request-", ".tmp");
        try {
            Files.writeString(temp, id);
            Files.move(temp, pending, ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void cancel() throws IOException {
        if (hasPending()) Files.delete(pending);
    }

    private static void restorePhoto(Path source, Path target) throws IOException {
        var temp = Files.createTempFile(target.getParent(), ".restore-", ".tmp");
        try {
            Files.copy(source, temp, REPLACE_EXISTING);
            check(Files.mismatch(source, temp) == -1);
            Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** 只在服务刚启动、尚无业务连接和会话时执行。一次性消费恢复请求，失败也不会反复覆盖。 */
    String restore() {
        if (!hasPending()) return "";
        try {
            String id = pendingId();
            cancel();
            Path source = folder(id), images = source.resolve("photos");
            var names = verify(source);
            var live = db.dir().resolve(DB);
            check(file(live));
            var photos = Files.createDirectories(db.dir().resolve("photos"));
            check(directory(photos));
            var safety = create("safety", System.currentTimeMillis(), images);
            var safetyFolder = folder(safety.id());
            verify(safetyFolder);
            var staged = Files.createTempFile(db.dir(), ".restore-", ".db");
            var changed = new ArrayList<String>();
            try {
                Files.copy(source.resolve(DB), staged, REPLACE_EXISTING);
                check(digest(staged).equals(index(source).getProperty(DB)));
                try (var c = db.open();
                        var q = c.createStatement();
                        var mode = q.executeQuery("PRAGMA journal_mode=DELETE")) {
                    check(mode.next() && "delete".equalsIgnoreCase(mode.getString(1)));
                }
                for (var ext : List.of("-wal", "-shm", "-journal"))
                    check(Files.notExists(live.resolveSibling(DB + ext)));
                // 照片不可变，同一 UUID 通常无需复制。只补齐缺图或从快照修复受损的文件。
                for (var name : names) {
                    var from = images.resolve(name);
                    var to = photos.resolve(name);
                    if (file(to) && Files.mismatch(from, to) == -1) continue;
                    if (file(to)) changed.add(name);
                    restorePhoto(from, to);
                }
                // 同一磁盘原子替换，失败时原库仍在。启动流程随后重新开启 WAL。
                Files.move(staged, live, ATOMIC_MOVE, REPLACE_EXISTING);
                return "已恢复所选备份，恢复前的数据已单独保存。";
            } catch (Exception failure) {
                for (var name : changed) {
                    var original = safetyFolder.resolve("photos").resolve(name);
                    if (file(original)) restorePhoto(original, photos.resolve(name));
                }
                throw failure;
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (Exception failure) {
            LoggerFactory.getLogger(BackupFiles.class)
                    .error("恢复备份失败 [{}]", failure.getClass().getSimpleName());
            return "恢复失败，仍使用原数据库。请检查备份和磁盘空间。";
        }
    }
}
