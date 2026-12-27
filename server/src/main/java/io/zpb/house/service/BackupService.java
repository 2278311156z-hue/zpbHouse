package io.zpb.house.service;

import io.zpb.house.dao.BackupFiles;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.network.Lan;
import java.io.IOException;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 手动备份、定时任务和恢复校验共享一个任务状态。只读拦截器从同一服务检查恢复标记。 */
@Service
public final class BackupService {
    public record State(
            List<BackupFiles.Item> items,
            String pending,
            String busy,
            String message,
            String error,
            String localPath,
            BackupMirror.State mirror) {}

    private final BackupFiles files;
    private final BackupMirror mirror;
    private final String localPath;
    private String busy = "";
    private String message = "";
    private String error = "";

    public BackupService(Db db, BackupMirror mirror) {
        this.mirror = mirror;
        localPath = db.dir().resolve("backups").toString();
        files = new BackupFiles(db);
        if (db.restoreResult.startsWith("恢复失败")) error = db.restoreResult;
        else message = db.restoreResult;
    }

    private static void requireLocalAdmin(String remoteAddress) {
        Actor.requireAdmin();
        if (!Lan.local(remoteAddress)) throw new ApiError(403, "请在服务端本机打开客户端进行恢复");
    }

    /** 只读拦截器应直接检查持久化的恢复标记，无需登录上下文。 */
    public boolean pending() {
        return files.hasPending();
    }

    public synchronized State state() throws IOException {
        Actor.requireAdmin();
        return snapshot();
    }

    // 调用方持有服务锁，将任务名、消息和备份列表作为一次响应返回。
    private State snapshot() throws IOException {
        return new State(files.list(), files.pendingId(), busy, message, error, localPath, mirror.state());
    }

    @FunctionalInterface
    private interface Work {
        void run() throws Exception;
    }

    // 调度、手动备份和恢复串行处理。耗时工作不占用请求线程，也不阻塞授权定时检查。
    private synchronized void start(String task, Work work, String success) {
        if (!busy.isEmpty() || pending()) throw new ApiError(409, "已有备份或恢复任务，请稍后再试");
        busy = task;
        Thread.startVirtualThread(() -> runTask(task, work, success));
    }

    private void runTask(String task, Work work, String success) {
        try {
            work.run();
            synchronized (this) {
                if (success != null || error.startsWith("自动备份")) {
                    message = success == null ? "" : success;
                    error = "";
                }
            }
        } catch (Exception ex) {
            LoggerFactory.getLogger(BackupService.class)
                    .error("{}失败 [{}]", task, ex.getClass().getSimpleName());
            synchronized (this) {
                error = task + "失败，请检查备份、照片文件和磁盘空间。";
                message = "";
            }
        } finally {
            synchronized (this) {
                busy = "";
            }
        }
    }

    @Scheduled(initialDelay = 5_000, fixedDelay = 600_000)
    public synchronized void daily() {
        if (!busy.isEmpty() || pending()) return;
        start(
                "自动备份",
                () -> {
                    files.daily(System.currentTimeMillis());
                    mirror.request(false);
                },
                null);
    }

    public synchronized State create() throws IOException {
        Actor.requireAdmin();
        start(
                "手动备份",
                () -> {
                    files.create("manual", System.currentTimeMillis(), null);
                    mirror.request(false);
                },
                "备份已完成。");
        return snapshot();
    }

    public synchronized State mirror(String remoteAddress) throws IOException {
        Actor.requireAdmin();
        if (!Lan.local(remoteAddress)) throw new ApiError(403, "请在服务器本机重新检测备份盘");
        if (pending()) throw new ApiError(409, "正在等待恢复，请完成恢复后再试");
        mirror.request(true);
        return snapshot();
    }

    public synchronized State restore(String id, String remoteAddress) throws IOException {
        requireLocalAdmin(remoteAddress);
        if (files.list().stream().noneMatch(item -> item.id().equals(id))) {
            throw new ApiError(404, "备份不存在");
        }
        start("备份校验", () -> files.prepare(id), "");
        return snapshot();
    }

    public synchronized State cancel(String remoteAddress) throws IOException {
        requireLocalAdmin(remoteAddress);
        if (!busy.isEmpty()) throw new ApiError(409, "请等待备份校验完成");
        files.cancel();
        message = "已撤销恢复，继续使用当前数据。";
        error = "";
        return snapshot();
    }
}
