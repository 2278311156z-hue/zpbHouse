package io.zpb.house.service;

import static io.zpb.house.model.HouseForm.field;
import static io.zpb.house.service.LeaseService.today;

import io.zpb.house.dao.Mappers;
import io.zpb.house.dao.mapper.LeaseMapper;
import io.zpb.house.dao.mapper.LeasePaymentMapper;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.LeaseModels.Bill;
import io.zpb.house.model.LeaseModels.Detail;
import io.zpb.house.model.LeaseModels.Entry;
import io.zpb.house.model.LeaseModels.Lease;
import io.zpb.house.model.LeaseModels.Page;
import io.zpb.house.model.SearchKey;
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
    private final HouseService store;

    public LeaseQueries(HouseService store) {
        this.store = store;
    }

    private static final List<String> TABS = List.of("全部租约", "待收款", "已欠租", "即将到期", "待退租", "待结算", "已结束");

    public Page page(String q, String tab, int page, int size) throws SQLException {
        if (!TABS.contains(tab) || size < 1 || size > 50) throw new ApiError(400, "请检查筛选条件");
        String text = SearchKey.normalize(field(q, "关键词", 100, false));
        return store.tx(false, c -> {
            LocalDate day = today();
            var counts = new LinkedHashMap<String, Integer>();
            TABS.forEach(name -> counts.put(name, 0));
            var items = new ArrayList<Lease>();
            var rows = Mappers.call(c, LeaseMapper.class, mapper -> mapper.search(text, text.contains("-")));
            for (var row : rows) {
                var lease = LeaseService.read(row, day, null);
                for (String name : TABS) {
                    if (!matchesTab(name, lease)) continue;
                    counts.merge(name, 1, Integer::sum);
                    if (name.equals(tab)) items.add(lease);
                }
            }
            int current = Math.max(1, Math.min(page, (items.size() + size - 1) / size));
            int from = (current - 1) * size;
            return new Page(
                    List.copyOf(items.subList(from, Math.min(items.size(), from + size))),
                    current,
                    counts,
                    day.toString());
        });
    }

    private static boolean matchesTab(String name, Lease lease) {
        return switch (name) {
            case "全部租约" -> true;
            case "待收款" -> lease.balance().due() > 0 || lease.depositDue() > 0;
            case "已欠租" -> lease.balance().overdue() > 0;
            case "即将到期" -> lease.expiring();
            default -> name.equals(lease.state());
        };
    }

    public Detail detail(long id) throws SQLException {
        return store.tx(false, c -> load(c, id));
    }

    public static Detail load(Connection c, long id) throws SQLException {
        LocalDate day = today();
        var bills = new ArrayList<Bill>();
        var row = Mappers.call(c, LeaseMapper.class, mapper -> mapper.detail(id));
        if (row == null) throw new ApiError(404, "租约不存在");
        Lease lease = LeaseService.read(row, day, bills);
        var payments = Mappers.call(c, LeasePaymentMapper.class, mapper -> mapper.forLease(id)).stream()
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
