package io.zpb.house.dao;

import static io.zpb.house.dao.BackupFiles.check;
import static io.zpb.house.dao.BackupFiles.digest;
import static io.zpb.house.dao.BackupFiles.file;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** 只有成功发布且摘要仍相同的 ZIP 才参与轮换。用户自己放入的文件和旧版目录只读。 */
final class BackupCatalog {
    static final int LIMIT = 2;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Entry(String id, String hash) {}

    record State(List<Entry> entries, String lastDay) {}

    private final Path index;
    private final Path root;

    BackupCatalog(Path root) {
        this.root = root;
        index = root.resolveSibling("backup-archives.json");
    }

    State read() throws IOException {
        if (Files.notExists(index, NOFOLLOW_LINKS)) return new State(List.of(), "");
        check(file(index) && Files.size(index) < 1024 * 1024);
        var data = JSON.readValue(Files.readAllBytes(index), State.class);
        check(data != null && data.entries() != null && data.lastDay() != null);
        for (var item : data.entries()) {
            check(item != null
                    && BackupFiles.validId(item.id())
                    && item.hash() != null
                    && item.hash().matches("[a-f0-9]{64}"));
        }
        return data;
    }

    String hash(String id) throws IOException {
        return read().entries().stream()
                .filter(entry -> entry.id().equals(id))
                .map(Entry::hash)
                .findFirst()
                .orElse(null);
    }

    private void save(State state) throws IOException {
        var temp = Files.createTempFile(index.getParent(), ".catalog-", ".tmp");
        try {
            Files.write(temp, JSON.writeValueAsBytes(state));
            Files.move(temp, index, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** 导入旧快照时原日期不变，轮换以发布顺序为准。恢复时第二个位置保留本次选中的包。 */
    void publish(Path zip, String id, String protectedId, String day) throws IOException {
        var previous = read();
        var ordered = new ArrayList<Entry>();
        ordered.add(new Entry(id, digest(zip)));
        previous.entries().stream().filter(e -> e.id().equals(protectedId)).forEach(ordered::add);
        previous.entries().stream().filter(e -> !e.id().equals(protectedId)).forEach(ordered::add);
        var next = new State(ordered, day == null ? previous.lastDay() : day);
        var target = root.resolve(id + ".zip");
        check(Files.notExists(target, NOFOLLOW_LINKS));
        Files.move(zip, target, ATOMIC_MOVE);
        try {
            save(next);
        } catch (IOException failure) {
            deleteOwned(root, id, ordered.getFirst().hash());
            throw failure;
        }
        if (ordered.size() <= LIMIT) return;
        try {
            // 至少一份已验证的旧备份与新包同时存在后，才可以清理其他旧版本。
            var retained = new ArrayList<Entry>();
            retained.add(ordered.getFirst());
            for (var old : ordered.subList(1, ordered.size())) {
                var path = root.resolve(old.id() + ".zip");
                if (!file(path) || !old.hash().equals(digest(path))) continue;
                if (retained.size() < LIMIT) retained.add(old);
                else Files.delete(path);
            }
            save(new State(retained, next.lastDay()));
        } catch (IOException busy) {
            // 发布已成功，磁盘忙或崩溃时保留清单，下次备份再试。
            LoggerFactory.getLogger(BackupCatalog.class).warn("暂时无法轮换旧备份，后续备份时重试");
        }
    }

    static void deleteOwned(Path root, String id, String hash) throws IOException {
        check(BackupFiles.validId(id));
        var path = root.resolve(id + ".zip");
        if (file(path) && hash.equals(digest(path))) Files.delete(path);
    }
}
