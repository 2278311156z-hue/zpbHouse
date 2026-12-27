package io.zpb.house;

import static io.zpb.house.HouseStore.sql;
import static io.zpb.house.HouseStore.update;

import java.sql.Connection;
import java.sql.SQLException;

/** 地址管理沿用调用方的事务连接，与关联房源和列表版本一起提交。 */
final class AddressRepository {
    private AddressRepository() {}

    static void clearDefault(Connection c, long userId) throws SQLException {
        update(c, "DELETE FROM address_default WHERE user_id=?", userId);
    }

    static void setDefault(Connection c, long userId, long districtId) throws SQLException {
        update(
                c,
                """
                INSERT INTO address_default(user_id,district_id) VALUES(?,?)
                ON CONFLICT(user_id) DO UPDATE SET district_id=excluded.district_id
                """,
                userId,
                districtId);
    }

    static boolean hasCommunities(Connection c, long districtId) throws SQLException {
        try (var q = sql(c, "SELECT 1 FROM address_community WHERE district_id=? LIMIT 1", districtId);
                var rows = q.executeQuery()) {
            return rows.next();
        }
    }

    static void deleteDistrict(Connection c, long id) throws SQLException {
        update(c, "DELETE FROM address_district WHERE id=?", id);
    }

    static void deleteCommunity(Connection c, long id) throws SQLException {
        update(c, "DELETE FROM address_community WHERE id=?", id);
    }

    // 即使该小区没有房源，另一区的同名房源也可能需要添加或去掉区县后缀。
    static void incrementHouseRevision(Connection c) throws SQLException {
        update(c, "UPDATE house_revision SET value=value+1 WHERE id=1");
    }
}
