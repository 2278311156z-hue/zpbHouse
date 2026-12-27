package io.zpb.house.model;

import static io.zpb.house.model.HouseForm.field;

import io.zpb.house.exception.ApiError;
import io.zpb.house.model.LeaseModels.Lease;
import io.zpb.house.model.dto.LeaseRequests.Edit;
import io.zpb.house.model.dto.LeaseRequests.Sign;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 签约、续租、编辑共用的条款。日期规范化为 ISO 格式，金额统一存为分。 */
public record LeaseTerms(
        String tenant, String phone, String start, String end, long rent, long deposit, int cycle, String notes) {

    public static LocalDate date(String value, String name) {
        String text = HouseForm.date(value, name);
        if (text.isEmpty()) throw new ApiError(400, "请填写" + name);
        return LocalDate.parse(text);
    }

    public static long cents(BigDecimal value, String name, boolean zero) {
        if (value == null
                || value.signum() < (zero ? 0 : 1)
                || value.compareTo(BigDecimal.valueOf(9999999999L)) > 0
                || value.stripTrailingZeros().scale() > 2)
            throw new ApiError(400, name + (zero ? "不能为负" : "必须大于 0") + "，最多两位小数且小于 100 亿元");
        return value.movePointRight(2).longValueExact();
    }

    public static LeaseTerms validate(Sign form) {
        return validate(
                form.tenant(),
                form.phone(),
                form.start(),
                form.end(),
                form.rent(),
                form.deposit(),
                form.cycle(),
                form.notes());
    }

    public static LeaseTerms validate(Edit form) {
        return validate(
                form.tenant(),
                form.phone(),
                form.start(),
                form.end(),
                form.rent(),
                form.deposit(),
                form.cycle(),
                form.notes());
    }

    public static LeaseTerms validate(
            String name,
            String contact,
            String from,
            String to,
            BigDecimal monthly,
            BigDecimal security,
            int cycle,
            String notes) {
        String tenant = field(name, "租客姓名", 50, true);
        String phone = field(contact, "租客电话", 30, true);
        if (!phone.matches("[0-9+()（） -]+") || phone.replaceAll("[^0-9]", "").length() < 3)
            throw new ApiError(400, "请检查租客电话");
        LocalDate start = date(from, "起租日");
        LocalDate end = date(to, "到期日");
        if (start.isAfter(end) || !end.isBefore(start.plusYears(20))) throw new ApiError(400, "请检查租期，最长支持 20 年");
        if (!Set.of(1, 3, 6, 12).contains(cycle)) throw new ApiError(400, "请选择收租周期");
        return new LeaseTerms(
                tenant,
                phone,
                start.toString(),
                end.toString(),
                cents(monthly, "月租", false),
                cents(security, "押金", true),
                cycle,
                field(notes, "租约备注", 1000, false));
    }

    public List<String> changesFrom(Lease old) {
        var changes = new ArrayList<String>();
        if (!old.tenant().equals(this.tenant) || !old.phone().equals(this.phone)) changes.add("租客信息");
        if (!old.start().equals(this.start)) changes.add("起租日 " + old.start() + " → " + this.start);
        if (!old.end().equals(this.end)) changes.add("到期日 " + old.end() + " → " + this.end);
        if (old.rent() != this.rent)
            changes.add("月租 " + BigDecimal.valueOf(old.rent(), 2) + " → " + BigDecimal.valueOf(this.rent, 2) + " 元");
        if (old.deposit() != this.deposit)
            changes.add(
                    "押金 " + BigDecimal.valueOf(old.deposit(), 2) + " → " + BigDecimal.valueOf(this.deposit, 2) + " 元");
        if (old.cycle() != this.cycle) changes.add("收租周期 " + old.cycle() + " → " + this.cycle + " 个月");
        if (!old.notes().equals(this.notes)) changes.add("备注");
        return changes;
    }
}
