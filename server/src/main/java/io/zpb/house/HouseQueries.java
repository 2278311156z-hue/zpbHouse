package io.zpb.house;

import static io.zpb.house.HouseStore.code;
import static io.zpb.house.HouseStore.sql;

import io.zpb.house.HouseStore.Follow;
import io.zpb.house.HouseStore.Photo;
import io.zpb.house.HouseStore.View;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** 在同一个读快照内批量读取房源、照片和跟进，避免为每套房重复查询。 */
final class HouseQueries {
    private final JsonMapper json;

    HouseQueries(JsonMapper json) {
        this.json = json;
    }

    List<View> load(Connection c, Long id, boolean deleted) throws SQLException {
        return load(c, id == null ? null : List.of(id), deleted, false);
    }

    List<View> pageItems(Connection c, List<Long> ids, boolean deleted) throws SQLException {
        return load(c, ids, deleted, true);
    }

    private List<View> load(Connection c, List<Long> ids, boolean deleted, boolean latestOnly) throws SQLException {
        if (ids != null && ids.isEmpty()) return List.of();
        String filter = " h.deleted=?";
        var args = new ArrayList<Object>();
        args.add(deleted ? 1 : 0);
        if (ids != null) {
            filter += " AND h.id IN (" + "?,".repeat(ids.size() - 1) + "?)";
            args.addAll(ids);
        }
        Object[] values = args.toArray();
        var index = readHouses(c, filter, values);
        if (index.isEmpty()) return List.of();
        appendPhotos(c, filter, values, index);
        appendFollows(c, filter, values, index, latestOnly);
        // 检索页按上游的筛选与排序结果返回，详情和全量列表按更新时间返回。
        return ids == null
                ? List.copyOf(index.values())
                : ids.stream().map(index::get).toList();
    }

    private Map<Long, View> readHouses(Connection c, String filter, Object[] values) throws SQLException {
        var index = new LinkedHashMap<Long, View>();
        try (var stmt = sql(
                        c,
                        "SELECT h.*,u.name," + AddressBook.HOUSE_SHARED_NAME
                                + """
                    FROM houses h JOIN users u ON h.creator_id=u.id
                    WHERE
                    """
                                + filter + " ORDER BY h.updated_at DESC,h.id DESC",
                        values);
                var r = stmt.executeQuery()) {
            while (r.next()) {
                long number = r.getLong("id");
                var view = new View(
                        number,
                        code(number),
                        r.getLong("version"),
                        r.getLong("creator_id"),
                        r.getString("name"),
                        r.getLong("created_at"),
                        r.getLong("updated_at"),
                        json.readValue(r.getString("payload"), HouseForm.class),
                        r.getBoolean("shared_name"),
                        new ArrayList<>(),
                        new ArrayList<>());
                index.put(number, view);
            }
        }
        return index;
    }

    private static void appendPhotos(Connection c, String filter, Object[] values, Map<Long, View> index)
            throws SQLException {
        try (var stmt = sql(
                        c,
                        """
                    SELECT p.* FROM house_photos p JOIN houses h ON h.id=p.house_id
                    WHERE p.removed_at IS NULL AND
                    """
                                + filter + " ORDER BY p.house_id,p.position,p.id",
                        values);
                var r = stmt.executeQuery()) {
            while (r.next()) {
                index.get(r.getLong("house_id"))
                        .photos()
                        .add(new Photo(
                                r.getLong("id"),
                                r.getString("category"),
                                r.getBoolean("cover"),
                                r.getLong("uploader_id")));
            }
        }
    }

    private static void appendFollows(
            Connection c, String filter, Object[] values, Map<Long, View> index, boolean latestOnly)
            throws SQLException {
        String notes = latestOnly
                ? """
                    JOIN house_follows f ON f.id=(
                        SELECT id FROM house_follows WHERE house_id=h.id
                        ORDER BY created_at DESC,id DESC LIMIT 1
                    )
                    """
                : "JOIN house_follows f ON h.id=f.house_id ";
        try (var stmt = sql(
                        c,
                        "SELECT f.*,a.name AS author,u.name AS assignee FROM houses h " + notes
                                + """
                    JOIN users a ON a.id=f.author_id
                    LEFT JOIN users u ON u.id=f.assignee_id
                    WHERE
                    """
                                + filter + " ORDER BY f.house_id,f.id DESC",
                        values);
                var r = stmt.executeQuery()) {
            while (r.next()) {
                long assignee = r.getLong("assignee_id");
                boolean unassigned = r.wasNull();
                var follow = new Follow(
                        r.getLong("id"),
                        r.getLong("author_id"),
                        r.getString("author"),
                        r.getLong("created_at"),
                        r.getString("method"),
                        r.getString("subject"),
                        r.getString("content"),
                        r.getString("next_date"),
                        unassigned ? null : assignee,
                        unassigned ? "" : r.getString("assignee"),
                        r.getBoolean("done"));
                index.get(r.getLong("house_id")).follows().add(follow);
            }
        }
    }
}
