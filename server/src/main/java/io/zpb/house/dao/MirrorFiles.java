package io.zpb.house.dao;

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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** 只接受程序生成的快照编号，外接盘不提供源路径或待删除文件名。 */
public final class MirrorFiles {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 绑定与已完成清单只保存在本机。业务数据库回退不会改变异盘归属。 */
    public record Binding(String volume, UUID folder, long lastSuccess, List<String> ids, Map<String, String> owned) {
        public Binding {
            // 升级自目录版时只沿用卷和专用目录，旧目录不参与 ZIP 轮换。
            if (owned == null) {
                owned = Map.of();
                ids = List.of();
            }
        }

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
                && binding.ids().stream().allMatch(BackupFiles::validId)
                && binding.owned().keySet().stream().allMatch(BackupFiles::validId)
                && binding.owned().values().stream().allMatch(hash -> hash != null && hash.matches("[a-f0-9]{64}")));
        return binding;
    }

    /** 首次复制前先保留目录编号，意外断电后可以复用目录。完成第一份校验才固定卷。 */
    public Binding reserve(Volume target, Binding saved) throws IOException {
        if (saved != null && saved.volume().equals(target.id())) return saved;
        UUID slot = saved == null ? UUID.randomUUID() : saved.folder();
        var draft = new Binding(target.id(), slot, 0, List.of(), Map.of());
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

    /** 自有副本快速扫描大小，手动复查或首次发现时按本机保存的摘要核对完整 ZIP。 */
    public boolean present(Path folder, Item item, boolean verify) throws IOException {
        var path = folder.resolve(item.id() + ".zip");
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false;
        check(file(path) && Files.size(path) == item.size());
        if (verify) check(local.expectedHash(item.id()).equals(BackupFiles.digest(path)));
        return true;
    }

    /** 同卷临时文件保存并校验成功后才对外可见。外接盘的内容不回传给 SQLite。 */
    public String copy(Path folder, Item item) throws IOException {
        var source = local.zip(item.id());
        var hash = local.expectedHash(item.id());
        var dest = folder.resolve(item.id() + ".zip");
        guard(folder);
        check(file(source) && Files.notExists(dest, NOFOLLOW_LINKS));
        var staging = Files.createTempFile(folder, ".copying-", ".tmp");
        try {
            Files.copy(source, staging, NOFOLLOW_LINKS, REPLACE_EXISTING);
            check(hash.equals(BackupFiles.digest(staging)));
            guard(folder);
            check(Files.notExists(dest, NOFOLLOW_LINKS));
            Files.move(staging, dest, ATOMIC_MOVE);
            return hash;
        } finally {
            guard(folder);
            Files.deleteIfExists(staging);
        }
    }

    public Binding invalidate(Binding binding, String id) throws IOException {
        if (!binding.ids().contains(id)) return binding;
        var ids = binding.ids().stream().filter(value -> !value.equals(id)).toList();
        var updated = new Binding(binding.volume(), binding.folder(), binding.lastSuccess(), ids, binding.owned());
        save(updated);
        return updated;
    }

    public Binding remember(Binding binding, String id, String writtenHash) throws IOException {
        var ids = new ArrayList<>(binding.ids());
        if (!ids.contains(id)) ids.add(id);
        var hashes = new HashMap<>(binding.owned());
        if (writtenHash != null) hashes.put(id, writtenHash);
        var updated = new Binding(
                binding.volume(), binding.folder(), System.currentTimeMillis(), List.copyOf(ids), Map.copyOf(hashes));
        save(updated);
        return updated;
    }

    /** 等本机两份 ZIP 都完整同步再清理。仅删除本服务生成且摘要未变的历史压缩包。 */
    public void prune(Path folder, Binding binding, List<Item> verified) throws IOException {
        if (verified.size() < BackupCatalog.LIMIT) return;
        var keep = verified.stream().map(Item::id).toList();
        if (keep.containsAll(binding.ids()) && keep.containsAll(binding.owned().keySet())) return;
        guard(folder);
        for (var item : verified) check(present(folder, item, true));
        var hashes = new HashMap<>(binding.owned());
        for (var old : binding.owned().entrySet()) {
            if (keep.contains(old.getKey())) continue;
            guard(folder);
            BackupCatalog.deleteOwned(folder, old.getKey(), old.getValue());
            hashes.remove(old.getKey());
        }
        save(new Binding(binding.volume(), binding.folder(), binding.lastSuccess(), keep, Map.copyOf(hashes)));
    }
}
