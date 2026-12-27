package io.zpb.house;

import java.sql.Connection;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/** 可从原档重建的查询索引。基础档案、历史记录和原有业务表保持不变。 */
final class HouseIndex {
    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[()（）\\- ]");
    private static final Pattern BUILDING = Pattern.compile("[0-9]+[a-zA-Z]?");
    private static final Pattern UNIT = Pattern.compile("[0-9]+");

    private HouseIndex() {}

    static void install(Connection c, JsonMapper mapper) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("BEGIN IMMEDIATE");
            try {
                s.execute("CREATE INDEX IF NOT EXISTS history_by_house ON house_history(house_id,id)");
                s.execute(
                        """
                        CREATE TABLE IF NOT EXISTS house_index (
                            id INTEGER PRIMARY KEY REFERENCES houses(id) ON DELETE CASCADE,
                            deleted INTEGER NOT NULL, updated_at INTEGER NOT NULL, creator_id INTEGER NOT NULL,
                            status TEXT NOT NULL, district TEXT NOT NULL, community TEXT NOT NULL,
                            orientation TEXT NOT NULL, decoration TEXT NOT NULL,
                            bedrooms INTEGER NOT NULL, area REAL NOT NULL, rent REAL NOT NULL,
                            follow_at INTEGER NOT NULL, keywords TEXT NOT NULL
                        )
                        """);
                s.execute(
                        """
                        CREATE INDEX IF NOT EXISTS house_latest_note
                        ON house_follows(house_id,created_at DESC,id DESC)
                        """);
                s.execute(
                        """
                        CREATE INDEX IF NOT EXISTS house_active_photos
                        ON house_photos(house_id,cover DESC,position,id) WHERE removed_at IS NULL
                        """);
                // 回退到旧版服务后编辑过的档案同样会失效；新版保存会在本事务中立即重建这一条。
                s.execute(
                        """
                        CREATE TRIGGER IF NOT EXISTS house_reindex AFTER UPDATE OF payload ON houses BEGIN
                            DELETE FROM house_index WHERE id=NEW.id;
                        END
                        """);
                s.execute(
                        """
                        CREATE TRIGGER IF NOT EXISTS house_touch AFTER UPDATE OF deleted,updated_at ON houses BEGIN
                            UPDATE house_index SET deleted=NEW.deleted,updated_at=NEW.updated_at WHERE id=NEW.id;
                        END
                        """);
                s.execute(
                        """
                        CREATE TRIGGER IF NOT EXISTS house_note_time AFTER INSERT ON house_follows BEGIN
                            UPDATE house_index SET follow_at=max(follow_at,NEW.created_at) WHERE id=NEW.house_id;
                        END
                        """);
                // 主表已有的每种业务变更都会写 house_history；员工姓名和待办交接也要使列表失效。
                s.execute(
                        """
                        CREATE TABLE IF NOT EXISTS house_revision (
                            id INTEGER PRIMARY KEY CHECK(id=1), value INTEGER NOT NULL
                        )
                        """);
                s.execute("INSERT OR IGNORE INTO house_revision VALUES(1,1)");
                for (var change : new String[] {"INSERT ON house_history", "INSERT ON users", "UPDATE ON users"}) {
                    s.execute("CREATE TRIGGER IF NOT EXISTS rev_" + change.replace(' ', '_') + " AFTER " + change
                            + " BEGIN UPDATE house_revision SET value=value+1 WHERE id=1; END");
                }
                AddressBook.install(c);
                backfill(c, mapper);
                AddressBook.linkExisting(c);
                for (String column : new String[] {
                    "updated_at",
                    "rent",
                    "area",
                    "follow_at",
                    "district",
                    "community",
                    "orientation",
                    "decoration",
                    "creator_id",
                    "bedrooms"
                }) {
                    s.execute("CREATE INDEX IF NOT EXISTS browse_" + column + " ON house_index(deleted," + column
                            + " DESC,id DESC)");
                }
                s.execute(
                        "CREATE INDEX IF NOT EXISTS browse_status ON house_index(deleted,status,updated_at DESC,id DESC)");
                s.execute("COMMIT");
            } catch (SQLException | RuntimeException ex) {
                try {
                    s.execute("ROLLBACK");
                } catch (SQLException ignored) {
                    ex.addSuppressed(ignored);
                }
                throw ex;
            }
        }
    }

    private record Existing(long id, HouseForm form) {}

    /** 首次升级按主键分批读取旧档，避免将全部房屋、相册和跟进加载到 JVM 内存中。 */
    private static void backfill(Connection c, JsonMapper mapper) throws SQLException {
        long last = 0;
        var batch = new ArrayList<Existing>();
        do {
            batch.clear();
            try (var query = HouseStore.sql(
                            c,
                            """
                    SELECT h.id,h.payload FROM houses h
                    WHERE h.id>? AND NOT EXISTS (SELECT 1 FROM house_index i WHERE i.id=h.id)
                    ORDER BY h.id LIMIT 256
                    """,
                            last);
                    var rows = query.executeQuery()) {
                while (rows.next()) {
                    last = rows.getLong(1);
                    batch.add(new Existing(last, mapper.readValue(rows.getString(2), HouseForm.class)));
                }
            }
            for (var entry : batch) index(c, entry.id(), entry.form(), null);
        } while (batch.size() == 256);
    }

    static String normalize(String value) {
        return SPACES.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC))
                .replaceAll("")
                .toLowerCase(Locale.ROOT);
    }

    private static String keywords(long id, HouseForm f) {
        StringBuilder text = new StringBuilder(HouseStore.code(id));
        text.append('|').append(f.district()).append(f.community()).append(f.building());
        if (BUILDING.matcher(f.building()).matches()) text.append("栋");
        text.append(f.unit());
        if (UNIT.matcher(f.unit()).matches()) text.append("单元");
        text.append(f.room()).append('|').append(String.join("", f.addressKey()));
        text.append('|').append(f.address()).append('|').append(f.tags());
        for (var owner : f.owners()) {
            text.append('|').append(owner.name()).append('|').append(owner.phone());
            text.append('|').append(PHONE_SEPARATORS.matcher(owner.phone()).replaceAll(""));
        }
        return normalize(text.toString());
    }

    static void index(Connection c, long id, HouseForm f, Long communityId) throws SQLException {
        HouseStore.update(
                c,
                """
                INSERT INTO house_index(id,deleted,updated_at,creator_id,status,district,community,
                      orientation,decoration,bedrooms,area,rent,follow_at,keywords,community_id)
                SELECT h.id,h.deleted,h.updated_at,h.creator_id,?,?,?,?,?,?,?,?,
                    coalesce((SELECT created_at FROM house_follows WHERE house_id=h.id
                              ORDER BY created_at DESC,id DESC LIMIT 1),0),?,?
                FROM houses h WHERE h.id=?
                """,
                f.status(),
                f.district(),
                f.community(),
                f.orientation(),
                f.decoration(),
                f.bedrooms(),
                f.area().doubleValue(),
                f.rent().doubleValue(),
                keywords(id, f),
                communityId,
                id);
    }
}
