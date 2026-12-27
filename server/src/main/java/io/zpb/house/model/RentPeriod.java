package io.zpb.house.model;

import io.zpb.house.exception.ApiError;
import java.time.LocalDate;
import java.time.YearMonth;

/** 统计范围包含首尾日，全部覆盖系统允许的完整日期区间。 */
public record RentPeriod(String key, LocalDate first, LocalDate last) {
    public static RentPeriod parse(String value) {
        if ("all".equals(value)) {
            return new RentPeriod(value, LocalDate.of(1, 1, 1), LocalDate.of(9999, 12, 31));
        }
        if (value == null || value.startsWith("0000") || !value.matches("[0-9]{4}(-(0[1-9]|1[0-2]))?")) {
            throw new ApiError(400, "请选择全部、有效年份或月份");
        }
        if (value.length() == 4) {
            int year = Integer.parseInt(value);
            return new RentPeriod(value, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
        }
        var month = YearMonth.parse(value);
        return new RentPeriod(value, month.atDay(1), month.atEndOfMonth());
    }
}
