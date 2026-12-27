package io.zpb.house.service;

import io.zpb.house.dao.Mappers;
import io.zpb.house.dao.mapper.HouseHistoryMapper;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 在同一个读事务中还原每次保存的前后值。游标翻页不会因他人新增记录而重复。 */
@Component
public record HouseHistory(HouseService store) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int LIMIT = 20;

    public record Change(String field, String from, String to) {}

    public record Entry(long id, String actor, String event, long time, List<Change> changes) {}

    public record Page(List<Entry> items, boolean more) {}

    public Page history(long id, long before) throws SQLException {
        Actor.current();
        return store.tx(false, c -> {
            HouseService.activeHouse(c, id);
            List<Entry> rows = new ArrayList<>();
            long cursor = before == 0 ? Long.MAX_VALUE : before;
            var snapshots = Mappers.call(c, HouseHistoryMapper.class, mapper -> mapper.page(id, cursor, LIMIT + 1));
            for (var snapshot : snapshots) {
                if (rows.size() == LIMIT) return new Page(rows, true);
                String actor = "租约自动生效".equals(snapshot.event()) ? "系统" : snapshot.actor();
                rows.add(new Entry(
                        snapshot.id(),
                        actor,
                        snapshot.event(),
                        snapshot.happenedAt(),
                        changes(snapshot.before(), snapshot.after())));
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
