package io.zpb.house.dao;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import io.zpb.house.Application;
import io.zpb.house.dao.mapper.BackupMapper;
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
public final class BackupFiles {
    public record Item(String id, String kind, long createdAt, long size, boolean archive) {}

    private static final Pattern ID = Pattern.compile("([0-9]{13})-(auto|manual|safety|import)-[a-f0-9]{12}");
    static final String FORMAT = Application.DEMO ? "qiju-demo-1" : "qiju-prod-1";
    static final String DB = "house.db", INDEX = "manifest.properties", SIZE = "summary.txt";
    private final Db db;
    private final Path root;
    private final Path pending;
    private final BackupCatalog catalog;

    public BackupFiles(Db db) {
        this.db = db;
        root = db.dir().resolve("backups");
        pending = root.resolve("pending.txt");
        catalog = new BackupCatalog(root);
    }

    static void check(boolean ok) throws IOException {
        if (!ok) throw new IOException("房管备份内容不完整或格式不符");
    }

    static boolean directory(Path dir) {
        return Files.isDirectory(dir, NOFOLLOW_LINKS);
    }

    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    static String newId(long now, String kind) throws IOException {
        String id = now + "-" + kind + "-" + UUID.randomUUID().toString().substring(24);
        check(validId(id));
        return id;
    }

    public BackupArchive archive() {
        return new BackupArchive(root, this, catalog);
    }

    static boolean file(Path path) {
        return Files.isRegularFile(path, NOFOLLOW_LINKS);
    }

    Path folder(String id) throws IOException {
        check(directory(root) && ID.matcher(id).matches());
        Path dir = root.resolve(id);
        check(directory(dir) && directory(dir.resolve("photos")));
        return dir;
    }

    static Properties index(Path dir) throws IOException {
        var manifest = dir.resolve(INDEX);
        check(file(manifest));
        var properties = new Properties();
        try (var in = Files.newInputStream(manifest)) {
            properties.load(in);
        }
        check(FORMAT.equals(properties.getProperty("format")));
        return properties;
    }

    Path zip(String id) throws IOException {
        check(directory(root) && validId(id));
        return root.resolve(id + ".zip");
    }

    String expectedHash(String id) throws IOException {
        var hash = catalog.hash(id);
        check(hash != null);
        return hash;
    }

    static Item item(String id, long size, boolean archive) throws IOException {
        var match = ID.matcher(id);
        check(match.matches() && size > 0);
        return new Item(id, match.group(2), Long.parseLong(match.group(1)), size, archive);
    }

    /** 异盘只镜像系统有记录的本机压缩包。 */
    public List<Item> managed() throws IOException {
        var items = new ArrayList<Item>();
        if (Files.notExists(root)) return items;
        for (var entry : catalog.read().entries()) {
            Path path = zip(entry.id());
            if (file(path) && Files.size(path) > 0) items.add(item(entry.id(), Files.size(path), true));
        }
        return items;
    }

    public List<Item> list() throws IOException {
        if (Files.notExists(root)) return List.of();
        check(directory(root));
        var items = managed();
        var extra = new ArrayList<Item>();
        try (var entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                boolean zipped = name.endsWith(".zip");
                String id = zipped ? name.substring(0, name.length() - 4) : name;
                if (!validId(id) || items.stream().anyMatch(item -> item.id().equals(id))) continue;
                try {
                    // 旧快照和用户手动放回的 ZIP 都可恢复，但不会被系统轮换。
                    if (zipped) {
                        if (file(entry) && archive().hasSummary(entry)) extra.add(item(id, Files.size(entry), true));
                        continue;
                    }
                    if (file(zip(id))) continue;
                    var dir = folder(id);
                    var text = dir.resolve(SIZE);
                    check(file(text) && Files.size(text) < 64 && file(dir.resolve(INDEX)) && file(dir.resolve(DB)));
                    var summary = Files.readString(text).split(" ");
                    check(summary.length == 2 && FORMAT.equals(summary[0]));
                    extra.add(item(id, Long.parseLong(summary[1]), false));
                } catch (IOException | IllegalArgumentException invalid) {
                    LoggerFactory.getLogger(BackupFiles.class).warn("备份清单不可用，已跳过 {}", id);
                }
            }
        }
        extra.sort(Comparator.comparingLong(Item::createdAt).reversed());
        items.addAll(extra);
        return items;
    }

    public boolean hasPending() {
        return directory(root) && file(pending);
    }

    public String pendingId() throws IOException {
        return hasPending() ? Files.readString(pending).trim() : "";
    }

    static String digest(Path path) throws IOException {
        return writeAndDigest(path, OutputStream.nullOutputStream());
    }

    static String writeAndDigest(Path path, OutputStream target) throws IOException {
        check(file(path));
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            try (var in = new DigestInputStream(Files.newInputStream(path), hash)) {
                in.transferTo(target);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static List<String> validateDatabase(Path snapshot) throws SQLException, IOException {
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
            check(Mappers.call(c, BackupMapper.class, BackupMapper::hasAdmin));
            check(Mappers.call(c, BackupMapper.class, BackupMapper::requiredTables) == 7);
            // 软删除照片仍会被恢复，校验每个路径的来源。
            for (String key : Mappers.call(c, BackupMapper.class, BackupMapper::photoKeys)) {
                check(key != null && key.matches("[a-f0-9-]{36}"));
                photos.add(key + ".jpg");
                photos.add(key + "-thumb.jpg");
            }
        }
        return photos;
    }

    private static String day(long now) {
        return Instant.ofEpochMilli(now)
                .atZone(ZoneId.of("Asia/Shanghai"))
                .toLocalDate()
                .toString();
    }

    /** VACUUM INTO 包含 WAL 中已提交的内容。照片不可变，直接从原文件读入 ZIP。 */
    public Item create(String kind, long now, Path recoveryPhotos) throws IOException, SQLException {
        return create(kind, now, recoveryPhotos, null);
    }

    private Item create(String kind, long now, Path recoveryPhotos, String protectedId)
            throws IOException, SQLException {
        check(!hasPending());
        Files.createDirectories(root);
        check(directory(root));
        String id = newId(now, kind);
        var temp = Files.createTempDirectory(root, ".building-");
        var snapshot = temp.resolve(DB);
        try {
            try (var c = db.open();
                    var q = c.prepareStatement("VACUUM INTO ?")) {
                q.setString(1, snapshot.toString());
                q.execute();
            }
            var names = validateDatabase(snapshot);
            var photos = db.dir().resolve("photos");
            check(names.isEmpty() || directory(photos));
            String daily = kind.equals("auto") || kind.equals("safety") ? day(now) : null;
            archive().create(id, snapshot, photos, recoveryPhotos, names, protectedId, daily);
            return item(id, Files.size(zip(id)), true);
        } finally {
            if (directory(temp)) removeSnapshot(root, temp);
        }
    }

    static void removeSnapshot(Path root, Path dir) throws IOException {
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

    public void daily(long now) throws IOException, SQLException {
        if (hasPending() || day(now).equals(catalog.read().lastDay())) return;
        try (var c = db.open()) {
            if (!Mappers.call(c, BackupMapper.class, BackupMapper::hasAdmin)) return;
        }
        create("auto", now, null);
    }

    static List<String> verify(Path dir) throws IOException, SQLException {
        var manifest = index(dir);
        var snapshot = dir.resolve(DB);
        check(digest(snapshot).equals(manifest.getProperty(DB)));
        var names = validateDatabase(snapshot);
        long size = Files.size(snapshot);
        for (var name : names) {
            var photo = dir.resolve("photos").resolve(name);
            check(digest(photo).equals(manifest.getProperty(name)));
            size += Files.size(photo);
        }
        var summary = dir.resolve(SIZE);
        check(file(summary)
                && Files.size(summary) < 64
                && Files.readString(summary).equals(FORMAT + " " + size));
        return names;
    }

    public void prepare(String id) throws SQLException, IOException {
        check(!hasPending());
        try (var selected = archive().open(id)) {
            check(directory(selected.dir()));
        }
        var temp = Files.createTempFile(root, ".request-", ".tmp");
        try {
            Files.writeString(temp, id);
            Files.move(temp, pending, ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public void cancel() throws IOException {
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
    public String restore() {
        if (!hasPending()) return "";
        try {
            String id = pendingId();
            cancel();
            try (var selected = archive().open(id)) {
                Path source = selected.dir();
                Path images = source.resolve("photos");
                var names = selected.photos();
                var live = db.dir().resolve(DB);
                check(file(live));
                var photos = Files.createDirectories(db.dir().resolve("photos"));
                check(directory(photos));
                var safety = create("safety", System.currentTimeMillis(), images, id);
                try (var rollback = archive().open(safety.id())) {
                    var safetyFolder = rollback.dir();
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
                }
            }
        } catch (Exception failure) {
            LoggerFactory.getLogger(BackupFiles.class)
                    .error("恢复备份失败 [{}]", failure.getClass().getSimpleName());
            return "恢复失败，仍使用原数据库。请检查备份和磁盘空间。";
        }
    }
}
