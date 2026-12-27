package io.zpb.house.dao;

import static io.zpb.house.dao.Mappers.call;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.zpb.house.dao.entity.CommunityEntity;
import io.zpb.house.dao.entity.DistrictEntity;
import io.zpb.house.dao.mapper.AddressMapper;
import io.zpb.house.dao.mapper.AddressMapper.AddressPair;
import io.zpb.house.dao.mapper.AddressMapper.CommunityRow;
import io.zpb.house.dao.mapper.AddressMapper.LocationRow;
import io.zpb.house.dao.mapper.AddressMapper.Seed;
import io.zpb.house.dao.mapper.DistrictMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** 地址管理沿用调用方的事务连接，与关联房源和列表版本一起提交。 */
public final class AddressRepository {
    // 每条小区记录对应三个 SQL 参数，分批控制单次绑定的参数数量。
    private static final int SEED_BATCH_SIZE = 256;

    private AddressRepository() {}

    public static void install(Connection connection) throws SQLException {
        SchemaScripts.run(connection, "addresses.sql");
        if (!call(connection, AddressMapper.class, AddressMapper::hasCommunityColumn)) {
            call(connection, AddressMapper.class, AddressMapper::addCommunityColumn);
        }
        SchemaScripts.run(connection, "address-indexes.sql");
    }

    public static boolean hasSource(Connection connection, long checksum) throws SQLException {
        return call(connection, AddressMapper.class, mapper -> mapper.hasSource(checksum));
    }

    public static List<AddressPair> importedAddresses(Connection connection) throws SQLException {
        return call(connection, AddressMapper.class, AddressMapper::importedAddresses);
    }

    public static void importSeed(Connection connection, Map<String, String> districts, List<Seed> items, long checksum)
            throws SQLException {
        call(connection, DistrictMapper.class, mapper -> {
            districts.forEach((key, name) -> mapper.seedDistrict(name, key));
            return null;
        });
        call(connection, AddressMapper.class, mapper -> {
            for (int from = 0; from < items.size(); from += SEED_BATCH_SIZE) {
                var batch = items.subList(from, Math.min(from + SEED_BATCH_SIZE, items.size()));
                mapper.addSeedCommunities(batch);
                mapper.markImported(batch);
            }
            return mapper.updateSource(checksum);
        });
    }

    public static List<AddressPair> unlinkedAddresses(Connection connection, int limit) throws SQLException {
        return call(connection, AddressMapper.class, mapper -> mapper.unlinkedAddresses(limit));
    }

    public static void linkHouses(Connection connection, AddressPair source, LocationRow target) throws SQLException {
        call(connection, AddressMapper.class, mapper -> mapper.linkHouses(source, target));
    }

    public static long defaultDistrict(Connection connection, long userId) throws SQLException {
        Long id = call(connection, AddressMapper.class, mapper -> mapper.defaultDistrict(userId));
        return id == null ? 0 : id;
    }

    public static void clearDefault(Connection connection, long userId) throws SQLException {
        call(connection, AddressMapper.class, mapper -> mapper.clearDefault(userId));
    }

    public static void setDefault(Connection connection, long userId, long districtId) throws SQLException {
        call(connection, AddressMapper.class, mapper -> mapper.setDefault(userId, districtId));
    }

    public static List<DistrictEntity> districts(Connection connection) throws SQLException {
        return call(
                connection,
                DistrictMapper.class,
                mapper -> mapper.selectList(Wrappers.lambdaQuery(DistrictEntity.class)
                        .orderByDesc(DistrictEntity::getBuiltin)
                        .orderByAsc(DistrictEntity::getId)));
    }

    public static DistrictEntity districtById(Connection connection, Long id) throws SQLException {
        if (id == null) return null;
        return call(connection, DistrictMapper.class, mapper -> mapper.selectById(id));
    }

    public static DistrictEntity districtByKey(Connection connection, String key) throws SQLException {
        return call(
                connection,
                DistrictMapper.class,
                mapper -> mapper.selectOne(
                        Wrappers.lambdaQuery(DistrictEntity.class).eq(DistrictEntity::getNameKey, key)));
    }

    public static long createDistrict(Connection connection, String name, String key) throws SQLException {
        Long id = call(connection, DistrictMapper.class, mapper -> mapper.createDistrict(name, key));
        if (id == null) throw new SQLException("未返回区县 ID");
        return id;
    }

    public static boolean hasCommunities(Connection connection, long districtId) throws SQLException {
        return call(
                connection,
                AddressMapper.class,
                mapper -> mapper.exists(
                        Wrappers.lambdaQuery(CommunityEntity.class).eq(CommunityEntity::getDistrictId, districtId)));
    }

    public static void deleteDistrict(Connection connection, long id) throws SQLException {
        call(connection, DistrictMapper.class, mapper -> mapper.deleteById(id));
    }

    public static List<CommunityRow> communities(Connection connection, Long id, boolean admin) throws SQLException {
        return call(connection, AddressMapper.class, mapper -> mapper.communities(id, admin));
    }

    public static LocationRow lookup(Connection connection, long districtId, String key, long except, boolean qualified)
            throws SQLException {
        return call(connection, AddressMapper.class, mapper -> mapper.lookup(districtId, key, except, qualified));
    }

    public static long createCommunity(Connection connection, long districtId, String name, String key)
            throws SQLException {
        Long id = call(connection, AddressMapper.class, mapper -> mapper.createCommunity(districtId, name, key));
        if (id == null) throw new SQLException("未返回小区 ID");
        return id;
    }

    public static void changeCommunity(Connection connection, long id, long districtId, String name, String key)
            throws SQLException {
        call(
                connection,
                AddressMapper.class,
                mapper -> mapper.update(
                        null,
                        Wrappers.lambdaUpdate(CommunityEntity.class)
                                .set(CommunityEntity::getDistrictId, districtId)
                                .set(CommunityEntity::getName, name)
                                .set(CommunityEntity::getNameKey, key)
                                .setIncrBy(CommunityEntity::getVersion, 1)
                                .eq(CommunityEntity::getId, id)));
    }

    public static void deleteCommunity(Connection connection, long id) throws SQLException {
        call(connection, AddressMapper.class, mapper -> mapper.deleteById(id));
    }

    // 即使该小区没有房源，另一区的同名房源也可能需要添加或去掉区县后缀。
    public static void incrementHouseRevision(Connection connection) throws SQLException {
        call(connection, AddressMapper.class, AddressMapper::incrementHouseRevision);
    }
}
