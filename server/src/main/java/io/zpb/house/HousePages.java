package io.zpb.house;

import static io.zpb.house.HouseStore.sql;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 先从紧凑索引中选取当页主键，再读取展示内容。老客户端使用的全量接口仍然可用。 */
@RestController
@RequestMapping("/api/houses")
record HousePages(HouseStore store) {
    record Page(
            List<HouseStore.View> items,
            long total,
            Map<String, Long> counts,
            int page,
            String revision,
            String nextCode) {}

    record Options(
            List<String> districts, List<String> communities, List<String> orientations, List<String> decorations) {}

    record Revision(String revision) {}

    private static final String START_ID = UUID.randomUUID().toString();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final List<String> STATES = List.of("空置", "在租", "待入住", "维修中");

    private static String revision(Connection c) throws SQLException {
        try (var query = c.createStatement();
                var row = query.executeQuery("SELECT value FROM house_revision WHERE id=1")) {
            if (!row.next()) throw new SQLException("缺少房源修订标识");
            return START_ID + "-" + LocalDate.now(ZONE) + "-" + row.getLong(1);
        }
    }

    private static String nextCode(Connection c) throws SQLException {
        // 只做预览，不写入或保留编号。多台电脑同时建档以实际 INSERT 返回的编号为准。
        try (var q = c.createStatement();
                var r = q.executeQuery("SELECT seq FROM sqlite_sequence WHERE name='houses'")) {
            return HouseStore.code(r.next() ? r.getLong(1) + 1 : 1);
        }
    }

    @GetMapping("/revision")
    Revision currentRevision() throws SQLException {
        return store.tx(false, c -> new Revision(revision(c)));
    }

    @GetMapping("/options")
    Options options(@RequestParam(defaultValue = "false") boolean deleted) throws SQLException {
        if (deleted) Actor.requireAdmin();
        return store.tx(
                false,
                c -> new Options(
                        distinct(c, deleted, "district"), distinct(c, deleted, "community"),
                        distinct(c, deleted, "orientation"), distinct(c, deleted, "decoration")));
    }

    private static List<String> distinct(Connection c, boolean deleted, String field) throws SQLException {
        var values = new ArrayList<String>();
        try (var q = sql(
                        c,
                        "SELECT DISTINCT " + field + " FROM house_index WHERE deleted=? AND " + field + "<>'' ORDER BY "
                                + field,
                        deleted ? 1 : 0);
                var r = q.executeQuery()) {
            while (r.next()) values.add(r.getString(1));
        }
        return values;
    }

    @GetMapping("/page")
    Page page(@RequestParam Map<String, String> params) throws SQLException {
        var filter = new Filter(params);
        if (filter.deleted) Actor.requireAdmin();
        return store.tx(false, c -> {
            // 分组统计忽略当前状态标签，其他筛选条件保持一致。
            Map<String, Long> counts = filter.statusCounts(c);
            long total = filter.status.isEmpty()
                    ? counts.values().stream().mapToLong(Long::longValue).sum()
                    : counts.get(filter.status);
            long lastPage = Math.max(1, (total + filter.size - 1) / filter.size);
            int number = (int) Math.min(filter.requested, lastPage);
            List<Long> ids = total == 0 ? List.of() : filter.ids(c, number);
            return new Page(store.pageItems(c, ids, filter.deleted), total, counts, number, revision(c), nextCode(c));
        });
    }

    /** 列名和排序方向只取服务端白名单。用户输入一律由 PreparedStatement 绑定。 */
    static final class Filter {
        private final Map<String, String> params;
        private final boolean deleted;
        private final int requested, size;
        private final String status, order;
        private final List<Object> args = new ArrayList<>();
        private final StringBuilder where = new StringBuilder(" FROM house_index i WHERE i.deleted=?");

        Filter(Map<String, String> params) {
            this.params = params;
            deleted = flag("deleted");
            requested = Math.max(1, integer("page", 1));
            size = integer("size", 10);
            if (size < 1 || size > 50) throw new ApiError(400, "每页显示 1 到 50 条房源");
            status = text("status");
            if (!status.isEmpty() && !STATES.contains(status)) throw new ApiError(400, "房源状态无效");
            String sort =
                    switch (text("sort")) {
                        case "", "updatedAt" -> "i.updated_at";
                        case "rent" -> "i.rent";
                        case "area" -> "i.area";
                        case "follow" -> "i.follow_at";
                        default -> throw new ApiError(400, "不支持的排序方式");
                    };
            order = " ORDER BY " + sort + (flag("asc") ? " ASC" : " DESC") + ",i.id DESC";
            args.add(deleted ? 1 : 0);
            String search = HouseIndex.normalize(text("q"));
            if (search.contains("-")) {
                add("(instr(i.keywords,?)>0 OR " + AddressBook.SEARCH_QUALIFIED + ")", search);
                args.add(search);
            } else if (!search.isEmpty()) add("instr(i.keywords,?)>0", search);
            equal("district", "i.district");
            int communityId = integer("communityId", 0);
            if (communityId < 0) throw new ApiError(400, "小区编号无效");
            if (communityId > 0) add("i.community_id=?", communityId);
            equal("direction", "i.orientation");
            equal("decor", "i.decoration");
            int owner = integer("owner", 0);
            if (owner < 0) throw new ApiError(400, "创建人无效");
            if (owner > 0) add("i.creator_id=?", owner);
            int rooms = integer("rooms", 0);
            if (rooms < 0 || rooms > 4) throw new ApiError(400, "户型无效");
            if (rooms > 0) add(rooms == 4 ? "i.bedrooms>=?" : "i.bedrooms=?", rooms);
            switch (text("price")) {
                case "" -> {}
                case "0-1500" -> add("i.rent>0 AND i.rent<?", 1500);
                case "1500-2500" -> between(1500, 2500);
                case "2500-4000" -> between(2500, 4000);
                case "4000-0" -> add("i.rent>=?", 4000);
                default -> throw new ApiError(400, "月租筛选范围无效");
            }
            area("minArea", "i.area>=?");
            area("maxArea", "i.area<=?");
            String photo = text("photo");
            if (!photo.isEmpty()) {
                if (!photo.equals("有图") && !photo.equals("无图")) throw new ApiError(400, "图片筛选条件无效");
                where.append(photo.equals("有图") ? " AND EXISTS " : " AND NOT EXISTS ")
                        .append("(SELECT 1 FROM house_photos p WHERE p.house_id=i.id AND p.removed_at IS NULL)");
            }
        }

        private String text(String key) {
            return HouseForm.field(params.get(key), "查询条件", 500, false);
        }

        private boolean flag(String key) {
            return switch (text(key)) {
                case "", "false" -> false;
                case "true" -> true;
                default -> throw new ApiError(400, "查询参数无效");
            };
        }

        private int integer(String key, int fallback) {
            String text = text(key);
            if (text.isEmpty()) return fallback;
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException ignored) {
                throw new ApiError(400, "查询参数需要整数");
            }
        }

        private void area(String key, String condition) {
            String value = text(key);
            if (value.isEmpty()) return;
            try {
                double number = Double.parseDouble(value);
                if (Double.isFinite(number) && number >= 0) {
                    add(condition, number);
                    return;
                }
            } catch (NumberFormatException ignored) {
                // 统一返回无效面积提示。
            }
            throw new ApiError(400, "面积范围应为非负数");
        }

        private void between(int lo, int hi) {
            add("i.rent>=?", lo);
            add("i.rent<?", hi);
        }

        private void equal(String key, String column) {
            String text = text(key);
            if (!text.isEmpty()) add(column + "=?", text);
        }

        private void add(String clause, Object argument) {
            where.append(" AND ").append(clause);
            args.add(argument);
        }

        Map<String, Long> statusCounts(Connection c) throws SQLException {
            var result = new LinkedHashMap<String, Long>();
            STATES.forEach(state -> result.put(state, 0L));
            try (var stmt = sql(c, "SELECT i.status,count(*)" + where + " GROUP BY i.status", args.toArray());
                    var r = stmt.executeQuery()) {
                while (r.next()) result.put(r.getString(1), r.getLong(2));
            }
            return result;
        }

        // 导出复用列表的筛选和顺序，只取基础资料，不加载照片与跟进。
        java.sql.PreparedStatement exportRows(Connection c, int limit) throws SQLException {
            if (deleted) throw new ApiError(400, "不支持导出回收站");
            if (!status.isEmpty()) add("i.status=?", status);
            args.add(limit);
            return sql(
                    c,
                    "SELECT (SELECT h.payload FROM houses h WHERE h.id=i.id)" + where + order + " LIMIT ?",
                    args.toArray());
        }

        List<Long> ids(Connection c, int page) throws SQLException {
            var result = new ArrayList<Long>(size);
            if (!status.isEmpty()) add("i.status=?", status);
            args.add(size);
            args.add((long) (page - 1) * size);
            try (var stmt = sql(c, "SELECT i.id" + where + order + " LIMIT ? OFFSET ?", args.toArray());
                    var r = stmt.executeQuery()) {
                while (r.next()) result.add(r.getLong(1));
            }
            return result;
        }
    }
}
