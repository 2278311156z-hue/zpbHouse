package io.zpb.house.dao;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.zpb.house.dao.entity.HouseEntity;
import io.zpb.house.dao.entity.HouseIndexEntry;
import io.zpb.house.dao.entity.NewFollow;
import io.zpb.house.dao.mapper.HouseMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

public final class HouseRepository {
    private HouseRepository() {}

    /** 与停用用户共享事务。回收站中尚未完成的待办也交接，恢复后不会指派给已停用用户。 */
    public static void reassign(Connection connection, long fromUserId, long toUserId) throws SQLException {
        Mappers.call(connection, HouseMapper.class, mapper -> mapper.reassign(fromUserId, toUserId));
    }

    public static HouseEntity findActiveOwner(Connection c, long id) throws SQLException {
        return Mappers.call(
                c,
                HouseMapper.class,
                mapper -> mapper.selectOne(Wrappers.lambdaQuery(HouseEntity.class)
                        .select(HouseEntity::getCreatorId)
                        .eq(HouseEntity::getId, id)
                        .eq(HouseEntity::getDeleted, false)));
    }

    public static HouseEntity findDuplicate(Connection c, String key, long except) throws SQLException {
        return Mappers.call(
                c,
                HouseMapper.class,
                mapper -> mapper.selectOne(Wrappers.lambdaQuery(HouseEntity.class)
                        .select(HouseEntity::getId, HouseEntity::getDeleted)
                        .eq(HouseEntity::getAddressKey, key)
                        .ne(HouseEntity::getId, except)));
    }

    public static void event(Connection c, long house, String event, long actorId, long now) throws SQLException {
        Mappers.call(c, HouseMapper.class, mapper -> {
            mapper.update(Wrappers.lambdaUpdate(HouseEntity.class)
                    .set(HouseEntity::getUpdatedAt, now)
                    .eq(HouseEntity::getId, house));
            return mapper.addEvent(house, actorId, event, now);
        });
    }

    public static Long create(Connection c, String key, String payload, long actorId, long now) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.create(key, payload, actorId, now));
    }

    public static HouseMapper.Archive findActive(Connection c, long id) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.findActive(id));
    }

    /** 资料快照和带版本号的写入总在同一个事务中完成。 */
    public static int replace(
            Connection c, long id, long version, String payload, String key, String event, long actorId, long now)
            throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> {
            mapper.snapshot(id, actorId, event, now);
            return mapper.replace(id, version, payload, key, now);
        });
    }

    public static List<HouseMapper.Archive> communityBatch(Connection c, long communityId, long afterId)
            throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.findCommunityBatch(communityId, afterId));
    }

    public static int toggleDeleted(Connection c, long id, boolean restore) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.toggleDeleted(id, restore));
    }

    public static void addFollow(Connection c, NewFollow follow) throws SQLException {
        Mappers.call(c, HouseMapper.class, mapper -> mapper.addFollow(follow));
    }

    public static HouseMapper.Task findTask(Connection c, long followId) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.findTask(followId));
    }

    public static void finishTask(Connection c, long followId) throws SQLException {
        Mappers.call(c, HouseMapper.class, mapper -> mapper.finishTask(followId));
    }

    public static List<HouseMapper.Archive> missingIndex(Connection c, long cursor) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.missingIndex(cursor));
    }

    public static void addIndex(Connection c, HouseIndexEntry entry) throws SQLException {
        Mappers.call(c, HouseMapper.class, mapper -> mapper.addIndex(entry));
    }
}
