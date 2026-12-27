package io.zpb.house;

import static io.zpb.house.HouseForm.field;
import static io.zpb.house.HouseStore.sql;
import static io.zpb.house.LeaseBook.today;

import io.zpb.house.LeaseApi.Detail;
import io.zpb.house.LeaseApi.Entry;
import io.zpb.house.LeaseApi.Page;
import io.zpb.house.LeaseBook.Bill;
import io.zpb.house.LeaseBook.Lease;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** 列表的筛选计数和分页共用同一快照。写入后的详情在原事务中读取。 */
final class LeaseQueries {
    private final HouseStore store;

    LeaseQueries(HouseStore store) {
        this.store = store;
    }

    private static final List<String> TABS = List.of("全部租约", "待收款", "已欠租", "即将到期", "待退租", "待结算", "已结束");

    Page page(String q, String tab, int page, int size) throws SQLException {
        if (!TABS.contains(tab) || size < 1 || size > 50) throw new ApiError(400, "请检查筛选条件");
        String text = HouseIndex.normalize(field(q, "关键词", 100, false));
        return store.tx(false, c -> {
            LocalDate day = today();
            var counts = new LinkedHashMap<String, Integer>();
            TABS.forEach(name -> counts.put(name, 0));
            var items = new ArrayList<Lease>();
            String query = LeaseBook.QUERY
                    + """
                    JOIN house_index i ON i.id=h.id
                    WHERE ?='' OR instr(i.keywords,?)>0 OR instr(lower(l.tenant),?)>0 OR instr(l.phone,?)>0
                    """
                    + (text.contains("-") ? " OR " + AddressBook.SEARCH_QUALIFIED : "")
                    + " ORDER BY l.checked_out IS NOT NULL,l.end_date,l.id DESC";
            Object[] args = text.contains("-")
                    ? new Object[] {text, text, text, text, text}
                    : new Object[] {text, text, text, text};
            try (var s = sql(c, query, args);
                    var rows = s.executeQuery()) {
                while (rows.next()) {
                    var lease = LeaseBook.read(rows, day, null);
                    for (String name : TABS) {
                        if (!matchesTab(name, lease)) continue;
                        counts.merge(name, 1, Integer::sum);
                        if (name.equals(tab)) items.add(lease);
                    }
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

    Detail detail(long id) throws SQLException {
        return store.tx(false, c -> load(c, id));
    }

    static Detail load(Connection c, long id) throws SQLException {
        LocalDate day = today();
        var bills = new ArrayList<Bill>();
        var payments = new ArrayList<Entry>();
        Lease lease;
        try (var q = sql(c, LeaseBook.QUERY + " WHERE l.id=?", id);
                var r = q.executeQuery()) {
            if (!r.next()) throw new ApiError(404, "租约不存在");
            lease = LeaseBook.read(r, day, bills);
        }
        try (var q = sql(
                        c,
                        """
                SELECT p.*,a.name AS operator,v.name AS voider FROM lease_payments p
                JOIN users a ON a.id=p.operator_id LEFT JOIN users v ON v.id=p.voided_by
                WHERE p.lease_id=? ORDER BY p.id DESC
                """,
                        id);
                var r = q.executeQuery()) {
            while (r.next())
                payments.add(new Entry(
                        r.getLong("id"),
                        r.getString("category"),
                        r.getLong("delta"),
                        r.getString("paid_on"),
                        r.getString("note"),
                        r.getString("operator"),
                        r.getLong("created_at"),
                        r.getString("voider"),
                        r.getLong("voided_at"),
                        r.getString("reason")));
        }
        return new Detail(lease, bills, payments, day.toString());
    }
}
