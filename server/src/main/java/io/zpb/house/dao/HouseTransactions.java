package io.zpb.house.dao;

import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** 每个服务端共用一条写入队列，读事务使用各自的快照。 */
public final class HouseTransactions {
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private final Db db;
    // SQLite 同时只能提交一笔写入。让本进程的写请求按到达顺序排队，避免多个连接反复争锁。
    private final ReentrantLock writers = new ReentrantLock(true);

    public HouseTransactions(Db db) {
        this.db = db;
    }

    public <T> T run(boolean write, Work<T> operation) throws SQLException {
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
        try (var c = db.open()) {
            return transaction(c, write, connection -> {
                if (write && !AccountRepository.matchesRole(connection, Actor.current())) {
                    throw new ApiError(401, "账号状态已发生变化，请重新登录");
                }
                return operation.run(connection);
            });
        }
    }

    /** 写事务先拿锁再校验版本。建表升级和普通写入共用提交、回滚规则。 */
    public static <T> T transaction(Connection c, boolean write, Work<T> operation) throws SQLException {
        try (var control = c.createStatement()) {
            control.execute(write ? "BEGIN IMMEDIATE" : "BEGIN");
            try {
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

    /** SQLite 对同名保存点按后进先出处理，允许预检整批回滚并对子操作单独回滚。 */
    public static <T> T savepoint(Connection c, boolean preview, Work<T> operation) throws SQLException {
        try (var control = c.createStatement()) {
            control.execute("SAVEPOINT house_operation");
            try {
                T result = operation.run(c);
                if (preview) control.execute("ROLLBACK TO house_operation");
                control.execute("RELEASE house_operation");
                return result;
            } catch (SQLException | RuntimeException failure) {
                // 回滚失败必须让外层事务整体失败，不能被当成一条普通的导入错误。
                try {
                    control.execute("ROLLBACK TO house_operation");
                    control.execute("RELEASE house_operation");
                } catch (SQLException rollback) {
                    rollback.addSuppressed(failure);
                    throw rollback;
                }
                throw failure;
            }
        }
    }
}
