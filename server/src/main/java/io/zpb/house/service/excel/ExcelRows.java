package io.zpb.house.service.excel;

import io.zpb.house.exception.ApiError;
import io.zpb.house.model.HouseForm;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Excel 只导入基础档案。额外房东每人独立四列，避免用逗号切割姓名、电话和备注。 */
public final class ExcelRows {
    static final List<String> FIELDS = List.of(
            "区县", "小区名称", "楼栋", "单元", "房号", "建筑面积", "室", "厅", "卫", "厨", "阳台", "月租金", "房屋状态", "押付方式", "房东姓名", "联系电话",
            "微信", "联系备注", "详细地址", "所在楼层", "总楼层", "朝向", "装修", "梯户", "建筑年代", "可入住日期", "配套设施", "钥匙保管", "房源标签", "房源备注");
    static final List<String> REQUIRED =
            List.of("区县", "小区名称", "楼栋", "单元", "房号", "详细地址", "所在楼层", "建筑面积", "室", "房东姓名", "联系电话");
    static final Set<String> NUMBERS = Set.of("建筑面积", "室", "厅", "卫", "厨", "阳台", "月租金", "所在楼层", "总楼层");
    public static final int MAX_COLUMNS = FIELDS.size() + 19 * 4;

    public static List<String> headers(int owners) {
        var fields = new ArrayList<>(FIELDS);
        for (int i = 2; i <= owners; i++) for (String col : FIELDS.subList(14, 18)) fields.add(col + i);
        return fields;
    }

    public static List<Object> values(HouseForm h) {
        var first = h.owners().getFirst();
        var result = new ArrayList<Object>(List.of(
                h.district(),
                h.community(),
                h.building(),
                h.unit(),
                h.room(),
                h.area(),
                h.bedrooms(),
                h.living(),
                h.bathrooms(),
                h.kitchens(),
                h.balconies(),
                h.rent(),
                h.status(),
                h.payment(),
                first.name(),
                first.phone(),
                first.wechat(),
                first.notes(),
                h.address(),
                h.floor(),
                h.totalFloors(),
                h.orientation(),
                h.decoration(),
                h.elevator(),
                h.year(),
                h.availableDate(),
                h.facilities(),
                h.keys(),
                h.tags(),
                h.notes()));
        for (var o : h.owners().subList(1, h.owners().size()))
            result.addAll(List.of(o.name(), o.phone(), o.wechat(), o.notes()));
        return result;
    }

    public static void validateHeaders(Map<Integer, String> columns) {
        var found = new HashSet<String>();
        var accepted = headers(20);
        columns.replaceAll((k, v) -> v.replace("*", "").strip());
        for (var name : columns.values()) {
            if (name.isEmpty()) continue;
            if (!accepted.contains(name)) throw new ApiError(400, "存在非模板列，请下载模板后重新填写");
            if (!found.add(name)) throw new ApiError(400, "重复的列名：" + name);
        }
        for (var name : REQUIRED) if (!found.contains(name)) throw new ApiError(400, "缺少“" + name + "”列，请使用房源导入模板");
    }

    public record Row(int line, Map<String, String> fields, String issue) {
        String get(String key) {
            return fields.getOrDefault(key, "");
        }

        BigDecimal decimal(String key) {
            String v = get(key);
            if (v.isEmpty()) return null;
            if (!v.matches("[+-]?[0-9]{1,15}(?:\\.[0-9]{1,15})?")) throw new ApiError(400, key + "需要填写数字");
            return new BigDecimal(v);
        }

        Integer integer(String key) {
            BigDecimal n = decimal(key);
            if (n == null) return null;
            try {
                return n.intValueExact();
            } catch (ArithmeticException ignored) {
                throw new ApiError(400, key + "需要填写整数");
            }
        }

        String available() {
            String value = get("可入住日期");
            // Excel 的 1900 日期系统在三月之前含历史闰日偏移。
            if (value.matches("[0-9]{1,7}(?:\\.0+)?")) {
                int n = new BigDecimal(value).intValueExact();
                if (n > 60 && n <= 2958465)
                    return LocalDate.of(1899, 12, 30).plusDays(n).toString();
            }
            return value;
        }

        public HouseForm parse() {
            if (issue != null) throw new ApiError(400, issue);
            var owners = new ArrayList<HouseForm.Owner>();
            for (int i = 1; i <= 20; i++) {
                String suffix = i == 1 ? "" : String.valueOf(i);
                var o = new HouseForm.Owner(
                        get("房东姓名" + suffix), get("联系电话" + suffix), get("微信" + suffix), get("联系备注" + suffix));
                if (i == 1 || !(o.name() + o.phone() + o.wechat() + o.notes()).isEmpty()) owners.add(o);
            }
            return new HouseForm(
                            null,
                            get("区县"),
                            get("小区名称"),
                            get("楼栋"),
                            get("单元"),
                            get("房号"),
                            get("详细地址"),
                            get("朝向"),
                            get("装修"),
                            get("梯户"),
                            get("建筑年代"),
                            get("配套设施"),
                            get("钥匙保管"),
                            available(),
                            get("房源备注"),
                            get("房屋状态"),
                            get("押付方式"),
                            get("房源标签"),
                            decimal("建筑面积"),
                            decimal("月租金"),
                            integer("室"),
                            integer("厅"),
                            integer("卫"),
                            integer("厨"),
                            integer("阳台"),
                            integer("所在楼层"),
                            integer("总楼层"),
                            owners)
                    .validated();
        }
    }
}
