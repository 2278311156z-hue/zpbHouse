package io.zpb.house.dao;

import static io.zpb.house.dao.Mappers.call;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.zpb.house.dao.entity.UserEntity;
import io.zpb.house.dao.mapper.UserMapper;
import io.zpb.house.model.AccountModels.Person;
import io.zpb.house.model.AccountModels.Ticket;
import io.zpb.house.model.AccountModels.User;
import io.zpb.house.model.Actor;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** 账号的数据库操作。停用和待办交接必须使用同一连接。 */
public final class AccountRepository {
    public record Login(Ticket ticket, String digest, boolean enabled) {}

    public record Profile(String name, String phone, boolean admin, boolean enabled, String digest) {}

    private final Db db;

    public AccountRepository(Db db) {
        this.db = db;
    }

    public boolean needsSetup() throws SQLException {
        try (var connection = db.open()) {
            return call(connection, UserMapper.class, mapper -> !mapper.exists(Wrappers.lambdaQuery(UserEntity.class)));
        }
    }

    public Login login(String phone) throws SQLException {
        try (var connection = db.open()) {
            var row = call(
                    connection,
                    UserMapper.class,
                    mapper -> mapper.selectOne(Wrappers.lambdaQuery(UserEntity.class)
                            .select(
                                    UserEntity::getId,
                                    UserEntity::getRevision,
                                    UserEntity::getPasswordHash,
                                    UserEntity::getEnabled)
                            .eq(UserEntity::getPhone, phone)));
            if (row == null) return null;
            var ticket = new Ticket(row.getId(), row.getRevision());
            return new Login(ticket, row.getPasswordHash(), row.getEnabled());
        }
    }

    private static LambdaQueryWrapper<UserEntity> activeTicket(Ticket ticket) {
        return Wrappers.lambdaQuery(UserEntity.class)
                .eq(UserEntity::getId, ticket.id())
                .eq(UserEntity::getRevision, ticket.revision())
                .eq(UserEntity::getEnabled, true);
    }

    private static Actor readActor(UserEntity row) {
        // 旧库可能还保留 must_change=1，兼容旧客户端时同样允许直接使用。
        return new Actor(row.getId(), row.getName(), row.getPhone(), row.getAdmin(), false);
    }

    public Actor resolve(Ticket ticket) throws SQLException {
        try (var connection = db.open()) {
            var row = call(
                    connection,
                    UserMapper.class,
                    mapper -> mapper.selectOne(activeTicket(ticket)
                            .select(
                                    UserEntity::getId,
                                    UserEntity::getName,
                                    UserEntity::getPhone,
                                    UserEntity::getAdmin)));
            return row == null ? null : readActor(row);
        }
    }

    public Long insert(String name, String phone, String digest, boolean admin, boolean initial) throws SQLException {
        try (var connection = db.open()) {
            return call(
                    connection,
                    UserMapper.class,
                    mapper -> mapper.createAccount(name, phone, digest, admin, System.currentTimeMillis(), initial));
        }
    }

    public List<User> users() throws SQLException {
        try (var connection = db.open()) {
            var rows = call(
                    connection,
                    UserMapper.class,
                    mapper -> mapper.selectList(Wrappers.lambdaQuery(UserEntity.class)
                            .select(
                                    UserEntity::getId,
                                    UserEntity::getName,
                                    UserEntity::getPhone,
                                    UserEntity::getAdmin,
                                    UserEntity::getEnabled)
                            .orderByDesc(UserEntity::getEnabled, UserEntity::getAdmin)
                            .orderByAsc(UserEntity::getId)));
            return rows.stream().map(AccountRepository::toUser).toList();
        }
    }

    private static User toUser(UserEntity row) {
        var actor = readActor(row);
        return new User(actor.id(), actor.name(), actor.phone(), actor.admin(), actor.mustChange(), row.getEnabled());
    }

    public List<Person> people() throws SQLException {
        try (var connection = db.open()) {
            var rows = call(
                    connection,
                    UserMapper.class,
                    mapper -> mapper.selectList(Wrappers.lambdaQuery(UserEntity.class)
                            .select(UserEntity::getId, UserEntity::getName)
                            .eq(UserEntity::getEnabled, true)
                            .orderByAsc(UserEntity::getId)));
            return rows.stream()
                    .map(row -> new Person(row.getId(), row.getName()))
                    .toList();
        }
    }

    public String passwordHash(Ticket ticket) throws SQLException {
        try (var connection = db.open()) {
            var row = call(
                    connection,
                    UserMapper.class,
                    mapper -> mapper.selectOne(activeTicket(ticket).select(UserEntity::getPasswordHash)));
            return row == null ? null : row.getPasswordHash();
        }
    }

    public boolean replacePassword(Ticket ticket, String digest) throws SQLException {
        try (var connection = db.open()) {
            return call(
                    connection,
                    UserMapper.class,
                    mapper -> mapper.update(
                                    null,
                                    Wrappers.lambdaUpdate(UserEntity.class)
                                            .set(UserEntity::getPasswordHash, digest)
                                            .set(UserEntity::getMustChange, false)
                                            .setIncrBy(UserEntity::getRevision, 1)
                                            .eq(UserEntity::getId, ticket.id())
                                            .eq(UserEntity::getRevision, ticket.revision())
                                            .eq(UserEntity::getEnabled, true))
                            == 1);
        }
    }

    public static boolean enabled(Connection connection, long id) throws SQLException {
        return call(
                connection,
                UserMapper.class,
                mapper -> mapper.exists(Wrappers.lambdaQuery(UserEntity.class)
                        .eq(UserEntity::getId, id)
                        .eq(UserEntity::getEnabled, true)));
    }

    public static boolean matchesRole(Connection connection, Actor actor) throws SQLException {
        return call(
                connection,
                UserMapper.class,
                mapper -> mapper.exists(Wrappers.lambdaQuery(UserEntity.class)
                        .eq(UserEntity::getId, actor.id())
                        .eq(UserEntity::getEnabled, true)
                        .eq(UserEntity::getAdmin, actor.admin())));
    }

    public static boolean isActiveAdmin(Connection connection, Ticket operator) throws SQLException {
        return call(
                connection,
                UserMapper.class,
                mapper -> mapper.exists(activeTicket(operator).eq(UserEntity::getAdmin, true)));
    }

    @FunctionalInterface
    public interface AfterUpdate {
        void run(Connection connection) throws SQLException;
    }

    public boolean update(long id, Profile profile, AfterUpdate afterUpdate) throws SQLException {
        try (var connection = db.open()) {
            connection.setAutoCommit(false);
            try {
                // 优先取得写锁，再次核实操作人。禁止两名管理员在并发请求中互相降级。
                int updated = call(
                        connection,
                        UserMapper.class,
                        mapper -> mapper.update(
                                null,
                                Wrappers.lambdaUpdate(UserEntity.class)
                                        .set(UserEntity::getName, profile.name())
                                        .set(UserEntity::getPhone, profile.phone())
                                        .set(UserEntity::getAdmin, profile.admin())
                                        .set(UserEntity::getEnabled, profile.enabled())
                                        .set(profile.digest() != null, UserEntity::getPasswordHash, profile.digest())
                                        .set(UserEntity::getMustChange, false)
                                        .setIncrBy(UserEntity::getRevision, 1)
                                        .eq(UserEntity::getId, id)));
                if (updated == 0) {
                    connection.rollback();
                    return false;
                }
                afterUpdate.run(connection);
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException problem) {
                connection.rollback();
                throw problem;
            }
        }
    }
}
