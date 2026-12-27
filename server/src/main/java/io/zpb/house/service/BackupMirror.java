package io.zpb.house.service;

import io.zpb.house.dao.BackupDisks;
import io.zpb.house.dao.BackupDisks.Volume;
import io.zpb.house.dao.BackupFiles;
import io.zpb.house.dao.BackupFiles.Item;
import io.zpb.house.dao.Db;
import io.zpb.house.dao.MirrorFiles;
import io.zpb.house.dao.MirrorFiles.Binding;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.LoggerFactory;

/** 异盘任务只读取已完成的本机快照。单独排队，慢盘和断盘不阻塞本机备份、收款和恢复。 */
public final class BackupMirror {
    public record State(String status, String path, long lastSuccess, String message, List<String> ids) {}

    private final Path data;
    private final BackupDisks disks;
    private final BackupFiles local;
    private final MirrorFiles store;
    private volatile State state;
    private boolean running;
    private boolean queued;
    private boolean verifyNext;

    public BackupMirror(Db db, BackupDisks disks) {
        data = db.dir();
        this.disks = disks;
        local = new BackupFiles(db);
        store = new MirrorFiles(db, local);
        state = disks == null
                ? new State("disabled", "", 0, "", List.of())
                : new State("ready", "", 0, "将在本机备份后自动检测独立硬盘", List.of());
    }

    public State state() {
        return state;
    }

    /** 合并重叠请求，扫描期间新建的备份会在本轮结束后补传。 */
    public synchronized void request(boolean verify) {
        if (disks == null) return;
        verifyNext |= verify;
        if (running) {
            queued = true;
            return;
        }
        running = true;
        state = checking();
        Thread.ofVirtual().name("backup-mirror").start(this::run);
    }

    private State checking() {
        return new State("checking", "", state.lastSuccess(), "正在检测独立硬盘", List.of());
    }

    private void run() {
        while (true) {
            boolean verify;
            synchronized (this) {
                verify = verifyNext;
                verifyNext = false;
                queued = false;
            }
            State result;
            try {
                result = sync(verify);
            } catch (Exception failure) {
                LoggerFactory.getLogger(BackupMirror.class)
                        .warn("异盘备份未完成 [{}]", failure.getClass().getSimpleName());
                result = new State(
                        "error", state.path(), state.lastSuccess(), "请检查硬盘连接、写入权限、剩余空间和备份完整性。稍后自动重试。", state.ids());
            }
            synchronized (this) {
                if (!queued) {
                    state = result;
                    running = false;
                    return;
                }
                state = checking();
            }
        }
    }

    private State sync(boolean verify) throws IOException, SQLException {
        Binding saved = store.binding();
        long last = saved == null ? 0 : saved.lastSuccess();
        state = new State("checking", "", last, "正在检测独立硬盘", List.of());
        boolean bound = saved != null && saved.bound();
        var candidates = disks.candidates(data).stream()
                .filter(volume -> saved == null || saved.accepts(volume))
                .sorted(Volume.PREFERENCE)
                .toList();
        if (candidates.isEmpty()) {
            String reason = !bound ? "未检测到独立硬盘，仅保留本机备份" : "备份盘未连接，接回原盘后自动补备份";
            return new State("missing", "", last, reason, List.of());
        }
        var items = local.list();
        if (items.isEmpty()) {
            return new State("ready", "", last, "已检测到独立硬盘，等待本机备份", List.of());
        }
        // 首次只在可写且至少能放下最新快照的卷上创建目录。绑定后不改用其他设备。
        for (var volume : candidates) {
            if (!bound && volume.freeBytes() < items.getFirst().size()) continue;
            if (!disks.matches(volume)) continue;
            var binding = store.reserve(volume, saved);
            Path folder;
            try {
                folder = store.open(volume, binding);
            } catch (IOException denied) {
                if (bound || volume.equals(candidates.getLast())) throw denied;
                continue;
            }
            return transfer(volume, folder, binding, items, verify);
        }
        return new State("error", "", last, "没有可用的独立硬盘，请检查连接、剩余空间和写入权限。", List.of());
    }

    private State transfer(Volume volume, Path folder, Binding binding, List<Item> items, boolean verify)
            throws IOException, SQLException {
        var ids = new ArrayList<String>();
        String path = folder.toString();
        var missing = new ArrayList<Item>();
        boolean damaged = false;
        state = new State("copying", path, binding.lastSuccess(), "正在核对备份清单", List.of());
        for (Item item : items) {
            requireCurrent(volume);
            boolean known = binding.ids().contains(item.id());
            boolean present;
            try {
                present = store.present(folder, item, verify || !known);
            } catch (IOException | SQLException failure) {
                binding = store.invalidate(binding, item.id());
                damaged = true;
                continue;
            }
            if (present) {
                if (!known) binding = store.remember(binding, item.id());
                ids.add(item.id());
            } else {
                missing.add(item);
            }
        }
        // 先复制最新一份。旧副本损坏时仍要保护今天的快照，保留损坏现场供管理员核查。
        for (Item item : missing) {
            requireCurrent(volume);
            state = new State("copying", path, binding.lastSuccess(), "正在复制并校验备份", List.copyOf(ids));
            if (item.size()
                    > Math.min(volume.freeBytes(), Files.getFileStore(folder).getUsableSpace())) {
                return new State("error", path, binding.lastSuccess(), "备份盘空间不足，释放空间后会自动重试。", List.copyOf(ids));
            }
            store.copy(folder, item);
            requireCurrent(volume);
            binding = store.remember(binding, item.id());
            ids.add(item.id());
        }
        if (damaged) {
            return new State("error", path, binding.lastSuccess(), "有副本未通过校验，已保留原文件。请检查未标记的备份。", List.copyOf(ids));
        }
        requireCurrent(volume);
        store.prune(folder, binding, items);
        return new State("synced", path, binding.lastSuccess(), "本机备份已同步到独立硬盘", List.copyOf(ids));
    }

    private void requireCurrent(Volume volume) throws IOException {
        if (!disks.matches(volume)) throw new IOException("备份盘已断开或更换");
    }
}
