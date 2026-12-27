package io.zpb.house;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** 每个服务端共用一条写入队列，读事务使用各自的快照。 */
final class HouseTransactions {
    @FunctionalInterface
    interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private final Db db;
    // SQLite 同时只能提交一笔写入。让本进程的写请求按到达顺序排队，避免多个连接反复争锁。
    private final ReentrantLock writers = new ReentrantLock(true);

    HouseTransactions(Db db) {
        this.db = db;
    }

    <T> T run(boolean write, Work<T> operation) throws SQLException {
        if (!write) return execute(false, operation);
        try {
            if (!writers.tryLock(5, TimeUnit.SECONDS)) {
                throw new ApiError(503, "保存请求较多，请稍后重试");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SQLException("写入已取消", ex);
        }
        try {
            return execute(true, operation);
        } finally {
            writers.unlock();
        }
    }

    private <T> T execute(boolean write, Work<T> operation) throws SQLException {
        try (var c = db.open();
                var control = c.createStatement()) {
            // 写事务先拿锁再判定当前版本、归属和可用状态，避免两个客户端同时通过检查。
            control.execute(write ? "BEGIN IMMEDIATE" : "BEGIN");
            try {
                if (write) {
                    var actor = Actor.current();
                    try (var q = HouseStore.sql(c, "SELECT admin FROM users WHERE id=? AND enabled=1", actor.id());
                            var rs = q.executeQuery()) {
                        if (!rs.next() || actor.admin() != rs.getBoolean(1)) throw new ApiError(401, "账号状态已发生变化，请重新登录");
                    }
                }
                T result = operation.run(c);
                control.execute("COMMIT");
                return result;
            } catch (SQLException | RuntimeException problem) {
                try {
                    control.execute("ROLLBACK");
                } catch (SQLException suppressed) {
                    problem.addSuppressed(suppressed);
                }
                throw problem;
            }
        }
    }
}
