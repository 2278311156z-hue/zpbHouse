package io.zpb.house.service;

import static io.zpb.house.model.HouseForm.field;
import static io.zpb.house.service.LeaseService.today;

import io.zpb.house.dao.LeaseRepository;
import io.zpb.house.dao.entity.LeasePageFilter;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.LeaseModels.Bill;
import io.zpb.house.model.LeaseModels.Lease;
import io.zpb.house.model.RentPeriod;
import io.zpb.house.model.SearchKey;
import io.zpb.house.model.vo.LeaseViews.Detail;
import io.zpb.house.model.vo.LeaseViews.Entry;
import io.zpb.house.model.vo.LeaseViews.Page;
import io.zpb.house.model.vo.LeaseViews.RentStatistics;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.stereotype.Service;

/** 列表的筛选计数和分页共用同一快照。写入后的详情在原事务中读取。 */
@Service
public final class LeaseQueries {
    private final BusinessTransactions transactions;

    public LeaseQueries(BusinessTransactions transactions) {
        this.transactions = transactions;
    }

    private static final List<String> TABS = List.of("全部租约", "待收款", "已欠租", "即将到期", "待退租", "待结算", "已结束");

    public Page page(String q, String tab, int page, int size) throws SQLException {
        if (!TABS.contains(tab) || size < 1 || size > 50) throw new ApiError(400, "请检查筛选条件");
        String text = SearchKey.normalize(field(q, "关键词", 100, false));
        return transactions.read(c -> {
            LocalDate day = today();
            var filter = new LeasePageFilter(
                    text, text.contains("-"), day.toString(), day.plusDays(30).toString());
            var totals = LeaseRepository.totals(c, filter);
            var counts = new LinkedHashMap<String, Integer>();
            counts.put("全部租约", totals.all());
            counts.put("待收款", totals.due());
            counts.put("已欠租", totals.overdue());
            counts.put("即将到期", totals.expiring());
            counts.put("待退租", totals.checkout());
            counts.put("待结算", totals.settling());
            counts.put("已结束", totals.closed());
            long count = counts.get(tab);
            int current = (int) Math.max(1, Math.min(page, (count + size - 1) / size));
            List<Lease> items = count == 0
                    ? List.of()
                    : LeaseRepository.page(c, filter, tab, size, (current - 1L) * size).stream()
                            .map(row -> LeaseService.read(row, day, null))
                            .toList();
            return new Page(items, current, counts, day.toString(), HousePageService.revision(c, day));
        });
    }

    /** 按应收日统计账单，并在同一事务按实际收付日汇总租金流水。 */
    public RentStatistics rentStatistics(String value) throws SQLException {
        var period = RentPeriod.parse(value);
        return transactions.read(c -> {
            LocalDate day = today();
            var summary = new RentSummary(period, day);
            for (var terms : LeaseRepository.rentTerms(c, period)) {
                summary.add(terms);
            }
            var years = summary.years(LeaseRepository.rentSchedules(c), LeaseRepository.rentPaymentYears(c));
            return summary.report(LeaseRepository.rentCash(c, period), years, HousePageService.revision(c, day));
        });
    }

    public Detail detail(long id) throws SQLException {
        return transactions.read(c -> load(c, id));
    }

    public static Detail load(Connection c, long id) throws SQLException {
        LocalDate day = today();
        var bills = new ArrayList<Bill>();
        var row = LeaseRepository.detail(c, id);
        if (row == null) throw new ApiError(404, "租约不存在");
        Lease lease = LeaseService.read(row, day, bills);
        var payments = LeaseRepository.payments(c, id).stream()
                .map(payment -> new Entry(
                        payment.id(),
                        payment.category(),
                        payment.delta(),
                        payment.paidOn(),
                        payment.note(),
                        payment.operator(),
                        payment.createdAt(),
                        payment.voidedBy(),
                        payment.voidedAt(),
                        payment.reason()))
                .toList();
        return new Detail(lease, bills, payments, day.toString());
    }
}
