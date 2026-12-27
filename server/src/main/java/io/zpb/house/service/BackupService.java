package io.zpb.house.service;

import io.zpb.house.dao.BackupArchive;
import io.zpb.house.dao.BackupFiles;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.network.Lan;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.sql.SQLException;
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
            BackupMirror.State mirror,
            String importedId) {}

    private final BackupFiles files;
    private final BackupMirror mirror;
    private final String localPath;
    private String busy = "";
    private String message = "";
    private String error = "";
    private String importedId = "";

    public BackupService(Db db, BackupMirror mirror) {
        this.mirror = mirror;
        localPath = db.dir().resolve("backups").toString();
        files = new BackupFiles(db);
        if (db.restoreResult.startsWith("恢复失败")) error = db.restoreResult;
        else message = db.restoreResult;
    }

    private static void requireLocalAdmin(String remoteAddress) {
        Actor.requireAdmin();
        if (!Lan.local(remoteAddress)) throw new ApiError(403, "请在服务端本机打开客户端进行操作");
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
        return new State(files.list(), files.pendingId(), busy, message, error, localPath, mirror.state(), importedId);
    }

    @FunctionalInterface
    private interface Work {
        void run() throws Exception;
    }

    // 调度、手动备份、文件传输和恢复共享一个任务标记，耗时的磁盘与网络操作不占用锁。
    private synchronized void begin(String task) {
        if (!busy.isEmpty() || pending()) throw new ApiError(409, "已有备份或恢复任务，请稍后再试");
        busy = task;
    }

    private synchronized void start(String task, Work work, String success) {
        begin(task);
        Thread.startVirtualThread(() -> runTask(task, work, success));
    }

    private void runTask(String task, Work work, String success) {
        try {
            work.run();
            synchronized (this) {
                if (success != null || error.startsWith("自动备份")) {
                    importedId = "";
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

    /** 请求体只在当前请求中流式消费。与定时备份、待恢复标记互斥，传输中仍可读取状态。 */
    public State importZip(String remoteAddress, InputStream source, long length) throws IOException {
        requireLocalAdmin(remoteAddress);
        synchronized (this) {
            begin("导入备份");
            importedId = "";
            message = "";
        }
        try {
            if (length <= 0) throw new ApiError(400, "请选择完整的 ZIP 备份文件");
            if (length > BackupArchive.MAX_UPLOAD) {
                throw new ApiError(413, "ZIP 文件不能超过 8 GB，请复制原名 ZIP 到备份目录，再打开备份窗口。");
            }
            String id = files.archive().read(source, length);
            mirror.request(false);
            synchronized (this) {
                importedId = id;
                message = "备份已导入并通过校验，当前数据未改变。";
                error = "";
            }
        } catch (IOException | SQLException | IllegalArgumentException failure) {
            throw new ApiError(400, "导入失败，请检查磁盘空间，并确认 ZIP 只包含一份完整的栖居备份。");
        } finally {
            synchronized (this) {
                busy = "";
            }
        }
        return state();
    }

    /** 导出期间暂停备份轮换，避免自动清理正在读取的快照。 */
    public void exportZip(String id, String remoteAddress, OutputStream target) {
        requireLocalAdmin(remoteAddress);
        begin("导出备份");
        try {
            files.archive().write(id, target);
        } catch (IOException | SQLException | IllegalArgumentException failure) {
            throw new ApiError(400, "备份导出失败，请检查备份文件是否完整。");
        } finally {
            synchronized (this) {
                busy = "";
            }
        }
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
        importedId = "";
        message = "已撤销恢复，继续使用当前数据。";
        error = "";
        return snapshot();
    }
}
