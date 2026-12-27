package io.zpb.house;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 只有不可变的 ID 和账号版本进入会话，更名、停用、改密和降级后旧会话立即失效。 */
@Component
final class Accounts {
    record Ticket(long id, long revision) {}
    record User(long id, String name, String phone, boolean admin, boolean mustChange, boolean enabled) {}
    record Person(long id, String name) {}
    record Form(String name, String phone, Boolean admin, Boolean enabled, String password, Long transferTo) {}

    private static final Pattern PHONE = Pattern.compile("1[0-9]{10}");
    private static final String DEFAULT_USER_PASSWORD = "123456";
    private final Db db;
    private final PasswordEncoder encoder = passwordEncoder();
    private final String dummy = encoder.encode(java.util.UUID.randomUUID().toString());

    Accounts(Db db) {
        this.db = db;
    }

    private static String checkName(String value) {
        if (value == null || value.isBlank() || value.strip().length() > 40 ||
                value.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiError(400, "请输入 1～40 个字符的姓名");
        }
        return value.strip();
    }

    private static String checkPhone(String value) {
        if (value == null || !PHONE.matcher(value.strip()).matches()) throw new ApiError(400, "请输入 11 位手机号");
        return value.strip();
    }

    private static PasswordEncoder passwordEncoder() {
        // 新密码使用带版本前缀的 PBKDF2，保留无前缀 BCrypt 旧账号的登录和改密能力。
        String scheme = "pbkdf2-sha256-600k";
        var pbkdf2 = new Pbkdf2PasswordEncoder("", 16, 600_000,
                Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
        var passwords = new DelegatingPasswordEncoder(scheme, Map.of(scheme, pbkdf2));
        passwords.setDefaultPasswordEncoderForMatches(new BCryptPasswordEncoder(11));
        return passwords;
    }

    private String hash(String value) {
        if (value == null || value.codePointCount(0, value.length()) < 6) {
            throw new ApiError(400, "密码至少 6 个字符");
        }
        return encoder.encode(value);
    }

    private boolean matches(String value, String digest) {
        if (value == null || value.isEmpty()) return false;
        // 旧库不可能含有超过 BCrypt 字节范围的密码，避免按相同前缀误匹配。
        if (digest.startsWith("$2") && value.getBytes(StandardCharsets.UTF_8).length > 72) return false;
        return encoder.matches(value, digest);
    }

    boolean needsSetup() throws SQLException {
        try (var conn = db.open(); var sql = conn.createStatement(); var rows = sql.executeQuery("SELECT 1 FROM users LIMIT 1")) {
            return !rows.next();
        }
    }

    Ticket authenticate(String phone, String password) throws SQLException {
        String digest = dummy;
        Ticket result = null;
        boolean enabled = false;
        try (var conn = db.open(); var sql = conn.prepareStatement(
                "SELECT id, revision, password_hash, enabled FROM users WHERE phone=?")) {
            sql.setString(1, checkPhone(phone));
            try (var row = sql.executeQuery()) {
                if (row.next()) {
                    result = new Ticket(row.getLong("id"), row.getLong("revision"));
                    digest = row.getString("password_hash");
                    enabled = row.getBoolean("enabled");
                }
            }
        }
        if (!matches(password, digest) || result == null) {
            throw new ApiError(401, "手机号或密码错误");
        }
        // 只有密码验证通过后才告知账号状态。
        if (!enabled) throw new ApiError(401, "账号已停用，请联系管理员");
        return result;
    }

    private static Actor readActor(ResultSet r) throws SQLException {
        // 旧库可能还保留 must_change=1，兼容旧客户端时同样允许直接使用。
        return new Actor(r.getLong("id"), r.getString("name"), r.getString("phone"),
                r.getBoolean("admin"), false);
    }

    Actor resolve(Ticket ticket) throws SQLException {
        try (var conn = db.open(); var sql = conn.prepareStatement(
                "SELECT * FROM users WHERE id=? AND revision=? AND enabled=1")) {
            sql.setLong(1, ticket.id());
            sql.setLong(2, ticket.revision());
            try (var row = sql.executeQuery()) {
                return row.next() ? readActor(row) : null;
            }
        }
    }

    // 首次注册用单条条件插入，使两份并发请求不能同时创建首个管理员。
    Ticket create(Form user, boolean initial) throws SQLException {
        String phone = checkPhone(user.phone());
        String name = checkName(user.name());
        String password = user.password();
        if (!initial && (password == null || password.isEmpty())) password = DEFAULT_USER_PASSWORD;
        String digest = hash(password);
        String query = """
                INSERT INTO users(name,phone,password_hash,admin,created_at)
                SELECT ?,?,?,?,?
                """ + (initial ? "WHERE NOT EXISTS(SELECT 1 FROM users) " : "") +
                "ON CONFLICT(phone) DO NOTHING RETURNING id";
        try (var conn = db.open(); var sql = conn.prepareStatement(query)) {
            sql.setString(1, name);
            sql.setString(2, phone);
            sql.setString(3, digest);
            sql.setBoolean(4, initial || Boolean.TRUE.equals(user.admin()));
            sql.setLong(5, System.currentTimeMillis());
            try (var row = sql.executeQuery()) {
                if (!row.next()) throw new ApiError(409, initial ? "管理员已初始化，请直接登录" : "该手机号已登记");
                return new Ticket(row.getLong(1), 1L);
            }
        }
    }

    List<User> users() throws SQLException {
        var result = new ArrayList<User>();
        try (var conn = db.open(); var sql = conn.createStatement();
             var rows = sql.executeQuery("SELECT * FROM users ORDER BY enabled DESC,admin DESC,id")) {
            while (rows.next()) {
                var actor = readActor(rows);
                result.add(new User(actor.id(), actor.name(), actor.phone(), actor.admin(),
                        actor.mustChange(), rows.getBoolean("enabled")));
            }
        }
        return result;
    }

    List<Person> people() throws SQLException {
        var result = new ArrayList<Person>();
        try (var conn = db.open(); var sql = conn.createStatement();
             var rows = sql.executeQuery("SELECT id,name FROM users WHERE enabled=1 ORDER BY id")) {
            while (rows.next()) result.add(new Person(rows.getLong("id"), rows.getString("name")));
        }
        return result;
    }

    Ticket changePassword(Ticket ticket, String oldPassword, String newPassword) throws SQLException {
        String saved;
        try (var conn = db.open(); var sql = conn.prepareStatement(
                "SELECT password_hash FROM users WHERE id=? AND revision=? AND enabled=1")) {
            sql.setLong(1, ticket.id());
            sql.setLong(2, ticket.revision());
            try (var row = sql.executeQuery()) {
                if (!row.next()) throw new ApiError(401, "登录已失效，请重新登录");
                saved = row.getString(1);
            }
        }
        if (!matches(oldPassword, saved)) throw new ApiError(400, "原密码错误");
        String digest = hash(newPassword);
        try (var conn = db.open(); var sql = conn.prepareStatement("""
                UPDATE users SET password_hash=?, must_change=0, revision=revision+1
                WHERE id=? AND revision=? AND enabled=1
                """)) {
            sql.setString(1, digest);
            sql.setLong(2, ticket.id());
            sql.setLong(3, ticket.revision());
            if (sql.executeUpdate() != 1) throw new ApiError(401, "账号已变更，请重新登录");
            return new Ticket(ticket.id(), ticket.revision()+1);
        }
    }

    private static boolean enabled(Connection c, long id) throws SQLException {
        try (var sql = c.prepareStatement("SELECT 1 FROM users WHERE id=? AND enabled=1")) {
            sql.setLong(1, id);
            try (var row = sql.executeQuery()) {
                return row.next();
            }
        }
    }

    private static void verifyOperator(Connection conn, Ticket operator) throws SQLException {
        try (var sql = conn.prepareStatement(
                "SELECT 1 FROM users WHERE id=? AND revision=? AND enabled=1 AND admin=1")) {
            sql.setLong(1, operator.id());
            sql.setLong(2, operator.revision());
            try (var row = sql.executeQuery()) {
                if (!row.next()) throw new ApiError(403, "管理员身份已变更，请重新登录");
            }
        }
    }

    void update(Ticket operator, long id, Form user) throws SQLException {
        if (user.admin() == null || user.enabled() == null) throw new ApiError(400, "角色和启用状态不能为空");
        boolean reset = user.password() != null && !user.password().isEmpty();
        if (operator.id() == id && (!user.admin() || !user.enabled() || reset)) {
            throw new ApiError(400, "不能停用、降级或重置自己的账号，请从个人菜单修改密码");
        }
        String phone = checkPhone(user.phone());
        String name = checkName(user.name());
        String digest = reset ? hash(user.password()) : null;
        try (var conn = db.open()) {
            conn.setAutoCommit(false);
            try (var sql = conn.prepareStatement("""
                    UPDATE users SET name=?, phone=?, admin=?, enabled=?, revision=revision+1,
                     password_hash=COALESCE(?,password_hash), must_change=0
                    WHERE id=?
                    """)) {
                // 优先取得写锁，再次核实操作人。禁止两名管理员在并发请求中互相降级。
                sql.setString(1, name);
                sql.setString(2, phone);
                sql.setBoolean(3, user.admin());
                sql.setBoolean(4, user.enabled());
                sql.setString(5, digest);
                sql.setLong(6, id);
                if (sql.executeUpdate() == 0) throw new ApiError(404, "用户不存在");
                if (operator.id() != id) verifyOperator(conn, operator);
                else verifyOperator(conn, new Ticket(operator.id(), operator.revision() + 1));
                if (!user.enabled()) {
                    long to = user.transferTo() == null ? operator.id() : user.transferTo();
                    if (to == id || !enabled(conn, to)) throw new ApiError(400, "请选择其他在职员工接手待办");
                    HouseStore.reassign(conn, id, to);
                }
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                if (e instanceof SQLException sql && sql.getErrorCode() == 19) throw new ApiError(409, "该手机号已登记");
                throw e;
            }
        }
    }
}
