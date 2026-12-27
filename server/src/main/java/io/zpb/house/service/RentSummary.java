package io.zpb.house.service;

import io.zpb.house.dao.entity.RentCash;
import io.zpb.house.dao.entity.RentSchedule;
import io.zpb.house.dao.entity.RentTerms;
import io.zpb.house.model.RentPeriod;
import io.zpb.house.model.vo.LeaseViews.RentStatistics;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TreeSet;

/** 单次查询的账单汇总。每份租约只展开所选范围内的应收日。 */
final class RentSummary {
    private final RentPeriod period;
    private final LocalDate today;
    private int bills;
    private int unpaid;
    private long billed;
    private long paid;
    private long overdue;

    RentSummary(RentPeriod period, LocalDate today) {
        this.period = period;
        this.today = today;
    }

    private static int firstOffset(LocalDate start, LocalDate from, int cycle) {
        long months = ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(from));
        return Math.ceilDiv((int) Math.max(0, months), cycle) * cycle;
    }

    /** 跨年租期未必每年都有应收日，使用与账单统计相同的起租日锚点逐年核对。 */
    List<String> years(List<RentSchedule> schedules, List<String> paymentYears) {
        var years = new TreeSet<>(paymentYears);
        years.add(today.toString().substring(0, 4));
        for (var schedule : schedules) {
            LocalDate start = LocalDate.parse(schedule.start());
            LocalDate end = LocalDate.parse(schedule.end());
            for (int year = start.getYear(); year <= end.getYear(); year++) {
                int offset = firstOffset(start, LocalDate.of(year, 1, 1), schedule.cycle());
                LocalDate due = start.plusMonths(offset);
                if (!due.isAfter(end)) years.add(due.toString().substring(0, 4));
            }
        }
        return List.copyOf(years);
    }

    void add(RentTerms terms) {
        LocalDate start = LocalDate.parse(terms.start());
        LocalDate limit = LocalDate.parse(terms.end()).plusDays(1);
        int cycle = terms.cycle();
        // 先跳过范围之前的完整账期。以起租日为锚点，月末、闰日和提前退租与详情一致。
        int offset = firstOffset(start, period.first(), cycle);
        long remaining = Math.max(0, terms.received() - terms.rent() * offset);
        for (int i = offset; ; i += cycle) {
            LocalDate due = start.plusMonths(i);
            if (!due.isBefore(limit) || due.isAfter(period.last())) return;
            long amount = LeaseService.charge(start, limit, cycle, terms.rent(), i);
            long covered = Math.min(remaining, amount);
            remaining -= covered;
            bills++;
            billed += amount;
            paid += covered;
            if (covered < amount) {
                unpaid++;
                if (due.isBefore(today)) overdue += amount - covered;
            }
        }
    }

    RentStatistics report(RentCash cash, List<String> years, String revision) {
        return new RentStatistics(
                period.key(),
                today.toString(),
                years,
                bills,
                unpaid,
                billed,
                paid,
                overdue,
                cash.collected(),
                cash.refunded(),
                revision);
    }
}
