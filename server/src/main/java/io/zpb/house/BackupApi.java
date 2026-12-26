package io.zpb.house;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/backups")
final class BackupApi {
    record State(List<BackupFiles.Item> items, String pending, String busy, String message, String error) {}
    private final BackupFiles files;
    private String busy = "", message = "", error = "";

    BackupApi(Db db) {
        files = new BackupFiles(db);
        if (db.restoreResult.startsWith("恢复失败")) error = db.restoreResult;
        else message = db.restoreResult;
    }

    private static void localAdmin(HttpServletRequest req) {
        Actor.requireAdmin();
        if (!Lan.local(req.getRemoteAddr())) throw new ApiError(403, "请在服务端本机打开客户端进行恢复");
    }

    boolean pending() { return files.hasPending(); }

    @GetMapping
    synchronized State state() throws IOException {
        Actor.requireAdmin();
        return new State(files.list(), files.pendingId(), busy, message, error);
    }

    @FunctionalInterface
    private interface Work { void run() throws Exception; }

    // 调度、手动备份和恢复串行处理。耗时工作不占用请求线程，也不阻塞授权定时检查。
    private synchronized void start(String task, Work work, String success) {
        if (!busy.isEmpty() || pending()) throw new ApiError(409, "已有备份或恢复任务，请稍后再试");
        busy = task;
        Thread.startVirtualThread(() -> {
            try {
                work.run();
                synchronized (this) {
                    if (success != null || error.startsWith("自动备份")) {
                        message = success == null ? "" : success;
                        error = "";
                    }
                }
            } catch (Exception ex) {
                LoggerFactory.getLogger(BackupApi.class).error("{}失败 [{}]", task, ex.getClass().getSimpleName());
                synchronized (this) {
                    error = task + "失败，请检查备份、照片文件和磁盘空间。";
                    message = "";
                }
            } finally {
                synchronized (this) { busy = ""; }
            }
        });
    }

    @Scheduled(initialDelay = 5_000, fixedDelay = 600_000)
    synchronized void daily() {
        if (busy.isEmpty() && !pending()) start("自动备份", () -> files.daily(System.currentTimeMillis()), null);
    }

    @PostMapping
    synchronized State create() throws IOException {
        Actor.requireAdmin();
        start("手动备份", () -> files.create("manual", System.currentTimeMillis(), null), "备份已完成。");
        return state();
    }

    @PostMapping("/{id}/restore")
    synchronized State restore(@PathVariable String id, HttpServletRequest req) throws IOException {
        localAdmin(req);
        if (files.list().stream().noneMatch(x -> x.id().equals(id))) throw new ApiError(404, "备份不存在");
        start("备份校验", () -> files.prepare(id), "");
        return state();
    }

    @DeleteMapping("/pending")
    synchronized State cancel(HttpServletRequest req) throws IOException {
        localAdmin(req);
        if (!busy.isEmpty()) throw new ApiError(409, "请等待备份校验完成");
        files.cancel();
        message = "已撤销恢复，继续使用当前数据。";
        error = "";
        return state();
    }
}

/** 等待重启期间防止其他人继续写入随后会回退的数据。允许登录和撤销恢复。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 11)
final class BackupWriteGate extends OncePerRequestFilter {
    private static final Set<String> ALLOWED = Set.of("POST /api/login", "POST /api/logout",
            "POST /api/license/activate", "DELETE /api/backups/pending");
    private final BackupApi backups;

    BackupWriteGate(BackupApi backups) { this.backups = backups; }

    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!"GET".equals(req.getMethod()) && !"HEAD".equals(req.getMethod()) &&
                !ALLOWED.contains(req.getMethod() + " " + req.getRequestURI()) && backups.pending()) {
            res.setStatus(409);
            res.setContentType("application/json;charset=UTF-8");
            res.getWriter().write("""
                    {"code":"RESTORE_PENDING","message":"服务端等待恢复备份，暂时只读。请联系管理员重启服务或撤销恢复。"}
                    """);
            return;
        }
        chain.doFilter(req, res);
    }
}
