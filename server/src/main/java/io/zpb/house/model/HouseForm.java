package io.zpb.house.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.zpb.house.exception.ApiError;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 仅允许批量修改基础档案。编号、创建人、照片、跟进、回收状态由各自操作维护。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record HouseForm(
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) Long version,
        String district,
        String community,
        String building,
        String unit,
        String room,
        String address,
        String orientation,
        String decoration,
        String elevator,
        String year,
        String facilities,
        String keys,
        String availableDate,
        String notes,
        String status,
        String payment,
        String tags,
        BigDecimal area,
        BigDecimal rent,
        Integer bedrooms,
        Integer living,
        Integer bathrooms,
        Integer kitchens,
        Integer balconies,
        Integer floor,
        Integer totalFloors,
        List<Owner> owners) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Owner(String name, String phone, String wechat, String notes) {}

    public static String field(String raw, String label, int limit, boolean required) {
        String value = raw == null ? "" : raw.strip();
        if (required && value.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)))
            throw new ApiError(400, "请填写" + label);
        if (value.length() > limit || value.indexOf('\0') != -1)
            throw new ApiError(400, label + "不合法或超过 " + limit + " 个字符");
        return value;
    }

    public static String date(String raw, String label) {
        String value = field(raw, label, 10, false);
        if (value.isEmpty()) return value;
        try {
            var day = LocalDate.parse(value);
            if (day.getYear() >= 1 && day.getYear() <= 9999) return day.toString();
        } catch (DateTimeParseException ignored) {
            // 非法日期统一提示正确格式。
        }
        throw new ApiError(400, label + "应为有效日期，格式为 YYYY-MM-DD");
    }

    private static int number(Integer raw, int min, int max, String label) {
        int value = raw == null ? 0 : raw;
        if (value < min || value > max) throw new ApiError(400, label + "应在 " + min + " 至 " + max + " 之间");
        return value;
    }

    private static BigDecimal decimal(BigDecimal raw, boolean allowZero, int max, String label) {
        BigDecimal value = raw == null ? BigDecimal.ZERO : raw.stripTrailingZeros();
        if (value.signum() < 0
                || (!allowZero && value.signum() == 0)
                || value.compareTo(BigDecimal.valueOf(max)) > 0
                || value.scale() > 2)
            throw new ApiError(400, label + "应为" + (allowZero ? "非负数" : "正数") + "且不超过 " + max + "，最多两位小数");
        return value.scale() < 0 ? value.setScale(0) : value;
    }

    public HouseForm validated() {
        if (owners == null || owners.isEmpty() || owners.size() > 20) throw new ApiError(400, "请填写 1 至 20 位房东联系人");
        List<Owner> checked = new ArrayList<>();
        for (var owner : owners) {
            if (owner == null) throw new ApiError(400, "请检查房东资料");
            String phone = field(owner.phone, "房东电话", 100, true);
            if (!phone.matches("[0-9０-９+()（） ,，;；/\\-#转]+")
                    || phone.replaceAll("[^0-9０-９]", "").length() < 3) {
                throw new ApiError(400, "请检查房东电话，多个号码可用空格或逗号分隔");
            }
            checked.add(new Owner(
                    field(owner.name, "房东姓名", 100, true),
                    phone,
                    field(owner.wechat, "微信", 100, false),
                    field(owner.notes, "联系人备注", 1000, false)));
        }
        String state = field(status, "出租情况", 20, false);
        if (state.isEmpty()) state = "空置";
        if (!Set.of("空置", "在租", "待入住", "维修中").contains(state)) throw new ApiError(400, "请选择正确的出租情况");
        int level = number(floor, -50, 500, "所在楼层");
        if (level == 0) throw new ApiError(400, "请填写所在楼层，不能为 0");
        int total = number(totalFloors, 0, 500, "总楼层");
        if (total > 0 && level > total) throw new ApiError(400, "楼层不能高于总楼层");
        return new HouseForm(
                version,
                field(district, "区县", 100, true),
                field(community, "小区", 160, true),
                field(building, "楼栋", 60, true),
                field(unit, "单元", 60, true),
                field(room, "房号", 60, true),
                field(address, "详细地址", 500, true),
                field(orientation, "朝向", 50, false),
                field(decoration, "装修", 50, false),
                field(elevator, "电梯", 50, false),
                field(year, "建筑年代", 20, false),
                field(facilities, "配套", 1000, false),
                field(keys, "钥匙", 200, false),
                date(availableDate, "可入住日"),
                field(notes, "备注", 5000, false),
                state,
                field(payment, "付款方式", 100, false),
                field(tags, "标签", 500, false),
                decimal(area, false, 1_000_000, "建筑面积"),
                decimal(rent, true, 100_000_000, "月租"),
                number(bedrooms, 1, 100, "室数"),
                number(living, 0, 100, "厅数"),
                number(bathrooms, 0, 100, "卫生间数"),
                number(kitchens, 0, 100, "厨房数"),
                number(balconies, 0, 100, "阳台数"),
                level,
                total,
                List.copyOf(checked));
    }

    public HouseForm locatedAt(Location location) {
        if (district.equals(location.district()) && community.equals(location.community())) return this;
        return new HouseForm(
                version,
                location.district(),
                location.community(),
                building,
                unit,
                room,
                address,
                orientation,
                decoration,
                elevator,
                year,
                facilities,
                keys,
                availableDate,
                notes,
                status,
                payment,
                tags,
                area,
                rent,
                bedrooms,
                living,
                bathrooms,
                kitchens,
                balconies,
                floor,
                totalFloors,
                owners);
    }

    private static String compact(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("(?U)\\s+", "")
                .toLowerCase(Locale.ROOT);
    }

    /** 地址比较保留各字段边界和房号前导零，避免把不同门牌合并。 */
    public List<String> addressKey() {
        String normalizedUnit = compact(unit);
        if (normalizedUnit.equals("无单元") || normalizedUnit.equals("无")) normalizedUnit = "";
        return List.of(
                compact(district),
                compact(community),
                compact(building).replaceFirst("(?<=.)(号楼|号栋|#楼|号|楼|栋|幢|座|#)$", ""),
                normalizedUnit.replaceFirst("(?<=.)单元$", ""),
                compact(room).replaceFirst("(?<=.)(号房|房|室|号)$", ""));
    }
}
