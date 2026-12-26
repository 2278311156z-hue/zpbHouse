package io.zpb.house;

import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.zip.CRC32;

import static io.zpb.house.HouseStore.sql;
import static io.zpb.house.HouseStore.update;

/** 字典与房源共用一个事务。房屋档案保留原来可独立读取的 JSON，检索索引关联稳定的小区 ID。 */
final class AddressBook {
    record District(long id, String name, boolean builtin) {}
    record Community(long id, long districtId, String name, boolean builtin,
                     long count, long archived, long version) {}
    record Directory(List<District> districts, List<Community> communities, long defaultDistrictId) {}
    record Location(long id, String district, String community) {}
    private record Pair(String district, String community) {}

    private AddressBook() {}

    /** 在 HouseIndex 的升级事务中运行，任何一条失败都不留下半份字典。 */
    static void install(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE IF NOT EXISTS address_district(
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT NOT NULL, name_key TEXT NOT NULL UNIQUE,
                        builtin INTEGER NOT NULL DEFAULT 0)
                    """);
            s.execute("""
                    CREATE TABLE IF NOT EXISTS address_community(
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        district_id INTEGER NOT NULL REFERENCES address_district(id),
                        name TEXT NOT NULL, name_key TEXT NOT NULL,
                        builtin INTEGER NOT NULL DEFAULT 0, version INTEGER NOT NULL DEFAULT 1,
                        UNIQUE(district_id,name_key))
                    """);
            s.execute("""
                    CREATE TABLE IF NOT EXISTS address_default(
                        user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                        district_id INTEGER NOT NULL REFERENCES address_district(id) ON DELETE CASCADE)
                    """);
            s.execute("""
                    CREATE TABLE IF NOT EXISTS address_seed(
                        district_key TEXT NOT NULL, community_key TEXT NOT NULL,
                        PRIMARY KEY(district_key,community_key)) WITHOUT ROWID
                    """);
            s.execute("""
                    CREATE TABLE IF NOT EXISTS address_source(
                        id INTEGER PRIMARY KEY CHECK(id=1), checksum INTEGER NOT NULL)
                    """);
            boolean linked;
            try (var column = s.executeQuery("SELECT 1 FROM pragma_table_info('house_index') WHERE name='community_id'")) {
                linked = column.next();
            }
            if (!linked) s.execute("ALTER TABLE house_index ADD COLUMN community_id INTEGER REFERENCES address_community(id)");
            s.execute("CREATE INDEX IF NOT EXISTS house_by_community ON house_index(community_id,deleted)");
            s.execute("""
                    CREATE INDEX IF NOT EXISTS house_unlinked ON house_index(district,community)
                    WHERE community_id IS NULL
                    """);
        }
        seed(c);
    }

    /** 文件变动时仅补充从未导入的名称，管理员删除、改名、调区都不会被下一次升级撤销。 */
    private static void seed(Connection c) throws SQLException {
        byte[] data;
        try {
            data = new ClassPathResource("xian.tsv").getContentAsByteArray();
        } catch (IOException ex) {
            throw new SQLException("读取西安小区清单失败", ex);
        }
        importSeed(c, data);
    }

    static void importSeed(Connection c, byte[] data) throws SQLException {
        var hash = new CRC32();
        hash.update(data);
        try (var q = sql(c, "SELECT 1 FROM address_source WHERE checksum=?", hash.getValue());
             var r = q.executeQuery()) {
            if (r.next()) return;
        }
        var seen = new HashSet<Pair>();
        try (var q = sql(c, "SELECT district_key,community_key FROM address_seed"); var rows = q.executeQuery()) {
            while (rows.next()) seen.add(new Pair(rows.getString(1), rows.getString(2)));
        }
        var districts = new LinkedHashMap<String, String>();
        var additions = new LinkedHashMap<Pair, String>();
        for (var line : new String(data, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "").lines().toList()) {
            if (line.isBlank()) continue;
            var fields = line.split("\t", -1);
            if (fields.length > 2) throw new SQLException("西安小区清单列数错误");
            String district = name(fields[0], false);
            String districtKey = HouseIndex.normalize(district);
            districts.putIfAbsent(districtKey, district);
            if (fields.length == 1 || fields[1].isBlank()) continue;
            String community = name(fields[1], true);
            var key = new Pair(districtKey, HouseIndex.normalize(community));
            if (!seen.contains(key)) additions.putIfAbsent(key, community);
        }
        if (districts.isEmpty()) throw new SQLException("西安区县清单为空");
        try (var insert = sql(c, """
                INSERT INTO address_district(name,name_key,builtin) VALUES (?,?,1)
                ON CONFLICT(name_key) DO UPDATE SET builtin=1
                """)) {
            for (var pair : districts.entrySet()) {
                insert.setString(1, pair.getValue());
                insert.setString(2, pair.getKey());
                insert.addBatch();
            }
            insert.executeBatch();
        }
        try (var insert = sql(c, """
                     INSERT INTO address_community(district_id,name,name_key,builtin)
                     VALUES ((SELECT id FROM address_district WHERE name_key=?),?,?,1)
                     ON CONFLICT(district_id,name_key) DO NOTHING
                     """);
             var mark = sql(c, "INSERT INTO address_seed(district_key,community_key) VALUES(?,?)")) {
            for (var pair : additions.entrySet()) {
                var key = pair.getKey();
                insert.setString(1, key.district());
                insert.setString(2, pair.getValue());
                insert.setString(3, key.community());
                insert.addBatch();
                mark.setString(1, key.district());
                mark.setString(2, key.community());
                mark.addBatch();
            }
            insert.executeBatch();
            mark.executeBatch();
        }
        update(c, "INSERT OR REPLACE INTO address_source(id,checksum) VALUES(1,?)", hash.getValue());
    }

    /** 按未关联的名称分批回填，含回收站。不重写原档、版本、创建人或历史记录。 */
    static void linkExisting(Connection c) throws SQLException {
        var pairs = new ArrayList<Pair>();
        do {
            pairs.clear();
            try (var q = sql(c, """
                    SELECT DISTINCT district,community FROM house_index
                    WHERE community_id IS NULL ORDER BY district,community LIMIT 256
                    """); var r = q.executeQuery()) {
                while (r.next()) pairs.add(new Pair(r.getString(1), r.getString(2)));
            }
            for (var pair : pairs) {
                var location = resolve(c, pair.district(), pair.community());
                update(c, """
                        UPDATE house_index SET community_id=?,district=?,community=?
                        WHERE community_id IS NULL AND district=? AND community=?
                        """, location.id(), location.district(), location.community(), pair.district(), pair.community());
            }
        } while (pairs.size() == 256);
    }

    private static String name(String raw, boolean community) {
        String label = community ? "小区名称" : "区县名称";
        String value = HouseForm.field(raw, label, community ? 160 : 100, true);
        if (HouseIndex.normalize(value).isEmpty()) throw new ApiError(400, "请填写" + label);
        return value;
    }

    static Directory directory(Connection c, Actor actor) throws SQLException {
        var districts = new ArrayList<District>();
        try (var q = sql(c, "SELECT id,name,builtin FROM address_district ORDER BY builtin DESC,id");
             var r = q.executeQuery()) {
            while (r.next()) districts.add(new District(r.getLong(1), r.getString(2), r.getBoolean(3)));
        }
        long current;
        try (var q = sql(c, "SELECT district_id FROM address_default WHERE user_id=?", actor.id());
             var r = q.executeQuery()) {
            current = r.next() ? r.getLong(1) : 0;
        }
        return new Directory(districts, communities(c, null, actor.admin()), current);
    }

    static District district(Connection c, Long id) throws SQLException {
        try (var q = sql(c, "SELECT id,name,builtin FROM address_district WHERE id=?", id);
             var row = q.executeQuery()) {
            if (!row.next()) throw new ApiError(400, "请选择有效的区县");
            return new District(row.getLong(1), row.getString(2), row.getBoolean(3));
        }
    }

    static District addDistrict(Connection c, String raw, boolean reuse) throws SQLException {
        String value = name(raw, false);
        String key = HouseIndex.normalize(value);
        try (var q = sql(c, "SELECT id,name,builtin FROM address_district WHERE name_key=?", key);
             var row = q.executeQuery()) {
            if (row.next()) {
                if (!reuse) throw new ApiError(409, "该区县已存在，请直接选择");
                return new District(row.getLong(1), row.getString(2), row.getBoolean(3));
            }
        }
        try (var q = sql(c, "INSERT INTO address_district(name,name_key) VALUES(?,?) RETURNING id", value, key);
             var row = q.executeQuery()) {
            if (!row.next()) throw new SQLException("未返回区县 ID");
            return new District(row.getLong(1), value, false);
        }
    }

    private static List<Community> communities(Connection c, Long id, boolean admin) throws SQLException {
        String query = """
                SELECT a.id,a.district_id,a.name,a.builtin,
                       (SELECT count(*) FROM house_index h WHERE h.community_id=a.id AND h.deleted=0),
                       (SELECT count(*) FROM house_index h WHERE h.community_id=a.id AND h.deleted=1),
                       a.version
                FROM address_community a
                """;
        var list = new ArrayList<Community>();
        try (var q = id == null ? sql(c, query + " ORDER BY a.id") : sql(c, query + " WHERE a.id=?", id);
             var row = q.executeQuery()) {
            while (row.next()) {
                list.add(new Community(row.getLong(1), row.getLong(2), row.getString(3), row.getBoolean(4),
                        row.getLong(5), admin ? row.getLong(6) : 0, row.getLong(7)));
            }
        }
        return list;
    }

    static Community community(Connection c, long id, Long version) throws SQLException {
        var list = communities(c, id, true);
        if (list.isEmpty()) throw new ApiError(404, "小区已不存在，请刷新后重试");
        var value = list.getFirst();
        if (version != null && version != value.version()) throw new ApiError(409, "小区资料已修改，请刷新后重试");
        return value;
    }

    /** 已有同名记录时，房源录入复用现有记录；显式新增或改名则提示冲突。 */
    private static Location existing(Connection c, District district, String key, long except, boolean reuse)
            throws SQLException {
        try (var q = sql(c, """
                SELECT id,name FROM address_community WHERE district_id=? AND name_key=? AND id<>?
                """, district.id(), key, except); var row = q.executeQuery()) {
            if (!row.next()) return null;
            if (!reuse) throw new ApiError(409, "该区县下已存在同名小区，请直接选择");
            return new Location(row.getLong(1), district.name(), row.getString(2));
        }
    }

    static Location addCommunity(Connection c, District district, String raw, boolean reuse) throws SQLException {
        String value = name(raw, true);
        String key = HouseIndex.normalize(value);
        var location = existing(c, district, key, 0, reuse);
        if (location != null) return location;
        try (var q = sql(c, """
                INSERT INTO address_community(district_id,name,name_key) VALUES (?,?,?) RETURNING id
                """, district.id(), value, key); var row = q.executeQuery()) {
            if (!row.next()) throw new SQLException("未返回小区 ID");
            return new Location(row.getLong(1), district.name(), value);
        }
    }

    static Location resolve(Connection c, String district, String community) throws SQLException {
        return addCommunity(c, addDistrict(c, district, true), community, true);
    }

    static void change(Connection c, HouseStore store, Community old, District district, String raw)
            throws SQLException {
        String value = name(raw, true);
        if (district.id() == old.districtId() && value.equals(old.name())) return;
        String key = HouseIndex.normalize(value);
        existing(c, district, key, old.id(), false);
        update(c, """
                UPDATE address_community SET district_id=?,name=?,name_key=?,version=version+1 WHERE id=?
                """, district.id(), value, key, old.id());
        store.relocate(c, new Location(old.id(), district.name(), value));
    }
}
