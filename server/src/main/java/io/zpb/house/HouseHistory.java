package io.zpb.house;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** 在同一个读事务中还原每次保存的前后值。游标翻页不会因他人新增记录而重复。 */
@RestController
record HouseHistory(HouseStore store) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LIMIT = 20;

    record Change(String field, String from, String to) {}

    record Entry(long id, String actor, String event, long time, List<Change> changes) {}

    record Page(List<Entry> items, boolean more) {}

    @GetMapping("/api/houses/{id}/history")
    Page history(@PathVariable long id, @RequestParam(defaultValue = "0") long before) throws SQLException {
        Actor.current();
        return store.tx(false, c -> {
            HouseStore.activeHouse(c, id);
            List<Entry> rows = new ArrayList<>();
            // “修改后”是下一次修改前的快照，末次取当前值。照片和跟进等事件不参与版本比较。
            try (var query = HouseStore.sql(
                            c,
                            """
                    SELECT e.id,u.name,e.event,e.happened_at,e.previous_payload,
                        CASE WHEN e.previous_payload IS NOT NULL THEN coalesce(
                            (SELECT n.previous_payload FROM house_history n
                             WHERE n.house_id=e.house_id AND n.id>e.id AND n.previous_payload IS NOT NULL
                             ORDER BY n.id LIMIT 1),
                            (SELECT payload FROM houses WHERE id=e.house_id)) END
                    FROM house_history e JOIN users u ON u.id=e.actor_id
                    WHERE e.house_id=? AND e.id<? ORDER BY e.id DESC LIMIT ?
                    """,
                            id,
                            before == 0 ? Long.MAX_VALUE : before,
                            LIMIT + 1);
                    var rs = query.executeQuery()) {
                while (rs.next()) {
                    if (rows.size() == LIMIT) return new Page(rows, true);
                    String event = rs.getString(3);
                    String actor = "租约自动生效".equals(event) ? "系统" : rs.getString(2);
                    rows.add(new Entry(
                            rs.getLong(1), actor, event, rs.getLong(4), changes(rs.getString(5), rs.getString(6))));
                }
            }
            return new Page(rows, false);
        });
    }

    private static List<Change> changes(String oldValue, String newValue) {
        if (oldValue == null) return List.of();
        var old = fields(JSON.readValue(oldValue, HouseForm.class));
        var current = fields(JSON.readValue(newValue, HouseForm.class));
        var changes = new ArrayList<Change>();
        current.keySet().forEach(key -> old.putIfAbsent(key, ""));
        old.forEach((label, from) -> {
            String to = current.getOrDefault(label, "");
            if (!from.equals(to)) changes.add(new Change(label, from, to));
        });
        return changes;
    }

    private static Map<String, String> fields(HouseForm h) {
        Map<String, String> result = new LinkedHashMap<>();
        var fields = new LinkedHashMap<String, Object>();
        fields.put("区县", h.district());
        fields.put("小区名称", h.community());
        fields.put("楼栋", h.building());
        fields.put("单元", h.unit());
        fields.put("房号", h.room());
        fields.put("详细地址", h.address());
        fields.put("室", h.bedrooms());
        fields.put("厅", h.living());
        fields.put("卫", h.bathrooms());
        fields.put("厨", h.kitchens());
        fields.put("阳台", h.balconies());
        fields.put("建筑面积（㎡）", h.area());
        fields.put("所在楼层", h.floor());
        fields.put("总楼层", h.totalFloors());
        fields.put("朝向", h.orientation());
        fields.put("装修", h.decoration());
        fields.put("梯户", h.elevator());
        fields.put("建筑年代", h.year());
        fields.put("配套设施", h.facilities());
        fields.put("钥匙保管", h.keys());
        fields.put("房源标签", h.tags());
        fields.put("房屋状态", h.status());
        fields.put("月租金（元）", h.rent());
        fields.put("押付方式", h.payment());
        fields.put("可入住日期", h.availableDate());
        int index = 0;
        for (var owner : h.owners()) {
            String prefix = ++index == 1 ? "房东" : "联系人 " + index + " ";
            fields.put(prefix + "姓名", owner.name());
            fields.put(prefix + "电话", owner.phone());
            fields.put(prefix + "微信", owner.wechat());
            fields.put(prefix + "备注", owner.notes());
        }
        fields.put("房源备注", h.notes());
        fields.forEach((key, value) -> result.put(
                key,
                value == null
                        ? ""
                        : value instanceof BigDecimal amount
                                ? amount.stripTrailingZeros().toPlainString()
                                : value.toString()));
        return result;
    }
}
