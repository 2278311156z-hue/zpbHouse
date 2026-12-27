package io.zpb.house.dao;

import static io.zpb.house.dao.BackupFiles.DB;
import static io.zpb.house.dao.BackupFiles.INDEX;
import static io.zpb.house.dao.BackupFiles.SIZE;
import static io.zpb.house.dao.BackupFiles.check;
import static io.zpb.house.dao.BackupFiles.directory;
import static io.zpb.house.dao.BackupFiles.file;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import io.zpb.house.dao.BackupDisks.Volume;
import io.zpb.house.dao.BackupFiles.Item;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** 只接受程序生成的快照编号，外接盘不提供源路径或待删除文件名。 */
public final class MirrorFiles {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 绑定与已完成清单只保存在本机。业务数据库回退不会改变异盘归属。 */
    public record Binding(String volume, UUID folder, long lastSuccess, List<String> ids) {
        public boolean bound() {
            return lastSuccess > 0;
        }

        public boolean accepts(Volume target) {
            return !bound() || volume.equals(target.id());
        }
    }

    private final Path config;
    private final BackupFiles local;

    public MirrorFiles(Db db, BackupFiles local) {
        this.config = db.dir().resolve("backup-target.json");
        this.local = local;
    }

    public Binding binding() throws IOException {
        if (Files.notExists(config, NOFOLLOW_LINKS)) return null;
        check(file(config) && Files.size(config) < 8 * 1024 * 1024);
        var binding = JSON.readValue(Files.readAllBytes(config), Binding.class);
        check(binding != null
                && binding.volume() != null
                && !binding.volume().isBlank()
                && binding.folder() != null
                && binding.lastSuccess() >= 0
                && binding.ids() != null
                && binding.ids().stream().allMatch(BackupFiles::validId));
        return binding;
    }

    /** 首次复制前先保留目录编号，意外断电后可以复用目录。完成第一份校验才固定卷。 */
    public Binding reserve(Volume target, Binding saved) throws IOException {
        if (saved != null && saved.volume().equals(target.id())) return saved;
        UUID slot = saved == null ? UUID.randomUUID() : saved.folder();
        var draft = new Binding(target.id(), slot, 0, List.of());
        save(draft);
        return draft;
    }

    private void save(Binding binding) throws IOException {
        var temp = Files.createTempFile(config.getParent(), ".mirror-", ".tmp");
        try {
            Files.write(temp, JSON.writeValueAsBytes(binding));
            Files.move(temp, config, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    // 逐级检查，不能沿外接盘中的快捷链接、目录联接或嵌套挂载点写到其他位置。
    private static void guard(Path path) throws IOException {
        check(directory(path) && path.toRealPath().equals(path.toAbsolutePath().normalize()));
    }

    private static Path child(Path parent, String name) throws IOException {
        Path dir = parent.resolve(name);
        if (Files.notExists(dir, NOFOLLOW_LINKS)) Files.createDirectory(dir);
        guard(dir);
        return dir;
    }

    public Path open(Volume volume, Binding binding) throws IOException {
        Path root = volume.root().toRealPath();
        Path data = config.getParent().toRealPath();
        check(!root.startsWith(data) && !data.startsWith(root));
        check(root.equals(volume.root().toAbsolutePath().normalize()));
        Path folder = child(child(root, "栖居备份"), binding.folder().toString());
        check(Files.isWritable(folder));
        return folder;
    }

    /** 快速扫描只核对结构和清单。显式复检时，逐项以本机清单为准校验副本。 */
    public boolean present(Path folder, Item item, boolean verify) throws IOException, SQLException {
        var dir = folder.resolve(item.id());
        if (Files.notExists(dir, NOFOLLOW_LINKS)) return false;
        guard(dir);
        guard(dir.resolve("photos"));
        var source = local.folder(item.id());
        check(file(dir.resolve(DB)) && file(dir.resolve(INDEX)) && file(dir.resolve(SIZE)));
        check(Files.mismatch(source.resolve(INDEX), dir.resolve(INDEX)) == -1);
        check(Files.mismatch(source.resolve(SIZE), dir.resolve(SIZE)) == -1);
        check(Files.size(source.resolve(DB)) == Files.size(dir.resolve(DB)));
        if (verify) checkContents(source, dir, false);
        return true;
    }

    private static void transfer(Path from, Path to, String hash, boolean copy) throws IOException {
        check(file(from));
        if (copy) Files.copy(from, to, NOFOLLOW_LINKS);
        check(BackupFiles.digest(to).equals(hash));
    }

    private static void checkContents(Path source, Path dir, boolean copy) throws SQLException, IOException {
        var manifest = BackupFiles.index(source);
        transfer(source.resolve(DB), dir.resolve(DB), manifest.getProperty(DB), copy);
        // 只打开本机数据库。异盘提供的数据和照片文件名不能作为可信的 SQLite 输入。
        var names = BackupFiles.validateDatabase(source.resolve(DB));
        for (String name : names) {
            transfer(
                    source.resolve("photos").resolve(name),
                    dir.resolve("photos").resolve(name),
                    manifest.getProperty(name),
                    copy);
        }
    }

    /** 临时目录与目标同卷。复制或校验中断时，下次只清理本实例留下的半成品。 */
    public void copy(Path folder, Item item) throws IOException, SQLException {
        Path source = local.folder(item.id());
        Path dest = folder.resolve(item.id());
        Path staging = folder.resolve(".copying-" + item.id());
        guard(folder);
        if (Files.exists(staging, NOFOLLOW_LINKS)) remove(folder, staging);
        check(Files.notExists(dest, NOFOLLOW_LINKS));
        Files.createDirectory(staging);
        try {
            Files.createDirectory(staging.resolve("photos"));
            checkContents(source, staging, true);
            for (var name : List.of(SIZE, INDEX)) {
                Path from = source.resolve(name);
                Path to = staging.resolve(name);
                check(file(from));
                Files.copy(from, to, NOFOLLOW_LINKS);
                check(Files.mismatch(from, to) == -1);
            }
            guard(folder);
            check(Files.notExists(dest, NOFOLLOW_LINKS));
            Files.move(staging, dest, ATOMIC_MOVE);
        } finally {
            if (directory(staging)) remove(folder, staging);
        }
    }

    private static void remove(Path folder, Path dir) throws IOException {
        guard(folder);
        guard(dir);
        var photos = dir.resolve("photos");
        if (Files.exists(photos, NOFOLLOW_LINKS)) guard(photos);
        BackupFiles.removeSnapshot(folder, dir);
    }

    /** 已发现损坏的副本必须跨重启复检，不能再凭文件大小将其标成成功。 */
    public Binding invalidate(Binding binding, String id) throws IOException {
        if (!binding.ids().contains(id)) return binding;
        var ids = binding.ids().stream().filter(value -> !value.equals(id)).toList();
        var updated = new Binding(binding.volume(), binding.folder(), binding.lastSuccess(), ids);
        save(updated);
        return updated;
    }

    public Binding remember(Binding binding, String id) throws IOException {
        var ids = new ArrayList<>(binding.ids());
        if (!ids.contains(id)) ids.add(id);
        var updated = new Binding(binding.volume(), binding.folder(), System.currentTimeMillis(), List.copyOf(ids));
        save(updated);
        return updated;
    }

    /** 本机清单之外的内容不参与轮换，手动备份与恢复前快照长期保留。 */
    public void prune(Path folder, Binding binding, List<Item> verified) throws IOException {
        var recent = verified.stream()
                .filter(item -> item.kind().equals("auto"))
                .map(Item::id)
                .toList();
        if (recent.size() < BackupFiles.AUTOMATIC_LIMIT) return;
        var threshold = recent.get(BackupFiles.AUTOMATIC_LIMIT - 1);
        var ids = new ArrayList<>(binding.ids());
        for (String id : binding.ids()) {
            if (!id.contains("-auto-") || id.compareTo(threshold) >= 0) continue;
            var old = folder.resolve(id);
            if (!Files.notExists(old, NOFOLLOW_LINKS)) remove(folder, old);
            ids.remove(id);
        }
        if (ids.size() != binding.ids().size()) {
            save(new Binding(binding.volume(), binding.folder(), binding.lastSuccess(), ids));
        }
    }
}
