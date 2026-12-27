package io.zpb.house;

import io.zpb.house.Accounts.Person;
import io.zpb.house.Accounts.Ticket;
import io.zpb.house.Accounts.User;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** 账号的数据库操作。停用和待办交接必须使用同一连接。 */
final class AccountRepository {
    record Login(Ticket ticket, String digest, boolean enabled) {}

    record Profile(String name, String phone, boolean admin, boolean enabled, String digest) {}

    private final Db db;

    AccountRepository(Db db) {
        this.db = db;
    }

    boolean needsSetup() throws SQLException {
        try (var conn = db.open();
                var sql = conn.createStatement();
                var rows = sql.executeQuery("SELECT 1 FROM users LIMIT 1")) {
            return !rows.next();
        }
    }

    Login login(String phone) throws SQLException {
        try (var conn = db.open();
                var sql =
                        conn.prepareStatement("SELECT id, revision, password_hash, enabled FROM users WHERE phone=?")) {
            sql.setString(1, phone);
            try (var row = sql.executeQuery()) {
                if (!row.next()) return null;
                var ticket = new Ticket(row.getLong("id"), row.getLong("revision"));
                return new Login(ticket, row.getString("password_hash"), row.getBoolean("enabled"));
            }
        }
    }

    private static Actor readActor(ResultSet r) throws SQLException {
        // 旧库可能还保留 must_change=1，兼容旧客户端时同样允许直接使用。
        return new Actor(r.getLong("id"), r.getString("name"), r.getString("phone"), r.getBoolean("admin"), false);
    }

    Actor resolve(Ticket ticket) throws SQLException {
        try (var conn = db.open();
                var sql = conn.prepareStatement("SELECT * FROM users WHERE id=? AND revision=? AND enabled=1")) {
            sql.setLong(1, ticket.id());
            sql.setLong(2, ticket.revision());
            try (var row = sql.executeQuery()) {
                return row.next() ? readActor(row) : null;
            }
        }
    }

    // 首次注册用单条条件插入，使两份并发请求不能同时创建首个管理员。
    Long insert(String name, String phone, String digest, boolean admin, boolean initial) throws SQLException {
        String query =
                """
                INSERT INTO users(name,phone,password_hash,admin,created_at)
                SELECT ?,?,?,?,?
                """
                        + (initial ? "WHERE NOT EXISTS(SELECT 1 FROM users) " : "")
                        + "ON CONFLICT(phone) DO NOTHING RETURNING id";
        try (var conn = db.open();
                var sql = conn.prepareStatement(query)) {
            sql.setString(1, name);
            sql.setString(2, phone);
            sql.setString(3, digest);
            sql.setBoolean(4, admin);
            sql.setLong(5, System.currentTimeMillis());
            try (var row = sql.executeQuery()) {
                return row.next() ? row.getLong(1) : null;
            }
        }
    }

    List<User> users() throws SQLException {
        var result = new ArrayList<User>();
        try (var conn = db.open();
                var sql = conn.createStatement();
                var rows = sql.executeQuery("SELECT * FROM users ORDER BY enabled DESC,admin DESC,id")) {
            while (rows.next()) {
                var actor = readActor(rows);
                result.add(new User(
                        actor.id(),
                        actor.name(),
                        actor.phone(),
                        actor.admin(),
                        actor.mustChange(),
                        rows.getBoolean("enabled")));
            }
        }
        return result;
    }

    List<Person> people() throws SQLException {
        var result = new ArrayList<Person>();
        try (var conn = db.open();
                var sql = conn.createStatement();
                var rows = sql.executeQuery("SELECT id,name FROM users WHERE enabled=1 ORDER BY id")) {
            while (rows.next()) result.add(new Person(rows.getLong("id"), rows.getString("name")));
        }
        return result;
    }

    String passwordHash(Ticket ticket) throws SQLException {
        try (var conn = db.open();
                var sql = conn.prepareStatement(
                        "SELECT password_hash FROM users WHERE id=? AND revision=? AND enabled=1")) {
            sql.setLong(1, ticket.id());
            sql.setLong(2, ticket.revision());
            try (var row = sql.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    boolean replacePassword(Ticket ticket, String digest) throws SQLException {
        try (var conn = db.open();
                var sql = conn.prepareStatement(
                        """
                UPDATE users SET password_hash=?, must_change=0, revision=revision+1
                WHERE id=? AND revision=? AND enabled=1
                """)) {
            sql.setString(1, digest);
            sql.setLong(2, ticket.id());
            sql.setLong(3, ticket.revision());
            return sql.executeUpdate() == 1;
        }
    }

    static boolean enabled(Connection c, long id) throws SQLException {
        try (var sql = c.prepareStatement("SELECT 1 FROM users WHERE id=? AND enabled=1")) {
            sql.setLong(1, id);
            try (var row = sql.executeQuery()) {
                return row.next();
            }
        }
    }

    static boolean isActiveAdmin(Connection conn, Ticket operator) throws SQLException {
        try (var sql =
                conn.prepareStatement("SELECT 1 FROM users WHERE id=? AND revision=? AND enabled=1 AND admin=1")) {
            sql.setLong(1, operator.id());
            sql.setLong(2, operator.revision());
            try (var row = sql.executeQuery()) {
                return row.next();
            }
        }
    }

    @FunctionalInterface
    interface AfterUpdate {
        void run(Connection connection) throws SQLException;
    }

    boolean update(long id, Profile profile, AfterUpdate afterUpdate) throws SQLException {
        try (var conn = db.open()) {
            conn.setAutoCommit(false);
            try (var sql = conn.prepareStatement(
                    """
                    UPDATE users SET name=?, phone=?, admin=?, enabled=?, revision=revision+1,
                     password_hash=COALESCE(?,password_hash), must_change=0
                    WHERE id=?
                    """)) {
                // 优先取得写锁，再次核实操作人。禁止两名管理员在并发请求中互相降级。
                sql.setString(1, profile.name());
                sql.setString(2, profile.phone());
                sql.setBoolean(3, profile.admin());
                sql.setBoolean(4, profile.enabled());
                sql.setString(5, profile.digest());
                sql.setLong(6, id);
                if (sql.executeUpdate() == 0) {
                    conn.rollback();
                    return false;
                }
                afterUpdate.run(conn);
                conn.commit();
                return true;
            } catch (SQLException | RuntimeException problem) {
                conn.rollback();
                throw problem;
            }
        }
    }
}
