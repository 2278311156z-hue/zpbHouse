package io.zpb.house.model;

import io.zpb.house.exception.ApiError;
import java.util.List;
import java.util.Map;

/** 列表和导出共用的已校验查询条件，排序和筛选由 HousePageMapper.xml 解释。 */
public record HouseFilter(
        boolean deleted,
        int requested,
        int size,
        String status,
        String sort,
        boolean asc,
        String search,
        boolean qualified,
        String district,
        int communityId,
        String direction,
        String decor,
        int owner,
        int rooms,
        String price,
        Double minArea,
        Double maxArea,
        String photo) {
    public static final List<String> STATES = List.of("空置", "在租", "待入住", "维修中");

    public static HouseFilter parse(Map<String, String> params) {
        var input = new Parameters(params);
        boolean deleted = input.flag("deleted");
        int page = Math.max(1, input.integer("page", 1));
        int size = input.integer("size", 10);
        if (size < 1 || size > 50) throw new ApiError(400, "每页显示 1 到 50 条房源");
        String status = input.text("status");
        if (!status.isEmpty() && !STATES.contains(status)) throw new ApiError(400, "房源状态无效");
        String sort = input.text("sort");
        if (!List.of("", "updatedAt", "rent", "area", "follow").contains(sort)) throw new ApiError(400, "不支持的排序方式");
        boolean asc = input.flag("asc");
        String search = SearchKey.normalize(input.text("q"));
        String district = input.text("district");
        int communityId = input.integer("communityId", 0);
        if (communityId < 0) throw new ApiError(400, "小区编号无效");
        String direction = input.text("direction");
        String decor = input.text("decor");
        int owner = input.integer("owner", 0);
        if (owner < 0) throw new ApiError(400, "创建人无效");
        int rooms = input.integer("rooms", 0);
        if (rooms < 0 || rooms > 4) throw new ApiError(400, "户型无效");
        String price = input.text("price");
        if (!List.of("", "0-1500", "1500-2500", "2500-4000", "4000-0").contains(price))
            throw new ApiError(400, "月租筛选范围无效");
        Double min = input.area("minArea");
        Double max = input.area("maxArea");
        String photo = input.text("photo");
        if (!List.of("", "有图", "无图").contains(photo)) throw new ApiError(400, "图片筛选条件无效");
        return new HouseFilter(
                deleted,
                page,
                size,
                status,
                sort,
                asc,
                search,
                search.contains("-"),
                district,
                communityId,
                direction,
                decor,
                owner,
                rooms,
                price,
                min,
                max,
                photo);
    }

    private record Parameters(Map<String, String> params) {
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

        private Double area(String key) {
            String value = text(key);
            if (value.isEmpty()) return null;
            try {
                double number = Double.parseDouble(value);
                if (Double.isFinite(number) && number >= 0) {
                    return number;
                }
            } catch (NumberFormatException ignored) {
                // 统一返回无效面积提示。
            }
            throw new ApiError(400, "面积范围应为非负数");
        }
    }
}
