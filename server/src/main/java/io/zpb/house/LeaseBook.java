package io.zpb.house;

import static io.zpb.house.HouseStore.sql;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** 租约、账单和线下流水。数据库和返回值的金额均为分，录入时才由元转换。 */
final class LeaseBook {
    private LeaseBook() {}

    static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai"));
    }

    static LocalDate date(String value, String name) {
        String text = HouseForm.date(value, name);
        if (text.isEmpty()) throw new ApiError(400, "请填写" + name);
        return LocalDate.parse(text);
    }

    static long cents(BigDecimal value, String name, boolean zero) {
        if (value == null
                || value.signum() < (zero ? 0 : 1)
                || value.compareTo(BigDecimal.valueOf(9999999999L)) > 0
                || value.stripTrailingZeros().scale() > 2)
            throw new ApiError(400, name + (zero ? "不能为负" : "必须大于 0") + "，最多两位小数且小于 100 亿元");
        return value.movePointRight(2).longValueExact();
    }

    static void install(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute(
                    """
                    CREATE TABLE IF NOT EXISTS leases (
                        id INTEGER PRIMARY KEY AUTOINCREMENT, house_id INTEGER NOT NULL REFERENCES houses(id),
                        tenant TEXT NOT NULL, phone TEXT NOT NULL, start_date TEXT NOT NULL, end_date TEXT NOT NULL,
                        rent INTEGER NOT NULL CHECK(rent>0), deposit INTEGER NOT NULL CHECK(deposit>=0),
                        cycle INTEGER NOT NULL CHECK(cycle IN (1,3,6,12)), notes TEXT NOT NULL,
                        creator_id INTEGER NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL,
                        checked_out TEXT, closed_by INTEGER REFERENCES users(id), closed_at INTEGER, closing_note TEXT,
                        version INTEGER NOT NULL DEFAULT 1
                    )
                    """);
            s.execute("CREATE INDEX IF NOT EXISTS lease_dates ON leases(house_id,start_date,end_date)");
            // 独立关联表，升级和恢复旧备份时不改写原租约或流水。取消预约仍可回查来源。
            s.execute(
                    """
                    CREATE TABLE IF NOT EXISTS lease_renewals (
                        renewal_id INTEGER PRIMARY KEY REFERENCES leases(id),
                        previous_id INTEGER NOT NULL REFERENCES leases(id),
                        cancelled_on TEXT,
                        CHECK(previous_id < renewal_id)
                    )
                    """);
            s.execute(
                    "CREATE UNIQUE INDEX IF NOT EXISTS lease_next ON lease_renewals(previous_id) WHERE cancelled_on IS NULL");
            s.execute("CREATE INDEX IF NOT EXISTS lease_previous ON lease_renewals(previous_id)");
            s.execute(
                    """
                    CREATE TABLE IF NOT EXISTS lease_payments (
                        id INTEGER PRIMARY KEY AUTOINCREMENT, lease_id INTEGER NOT NULL REFERENCES leases(id),
                        category TEXT NOT NULL CHECK(category IN ('租金','押金')), delta INTEGER NOT NULL CHECK(delta<>0),
                        paid_on TEXT NOT NULL, note TEXT NOT NULL, operator_id INTEGER NOT NULL REFERENCES users(id),
                        created_at INTEGER NOT NULL, voided_by INTEGER REFERENCES users(id), voided_at INTEGER, reason TEXT
                    )
                    """);
            s.execute("CREATE INDEX IF NOT EXISTS lease_ledger ON lease_payments(lease_id,id)");
        }
    }

    // 有效续约使原约按原到期日自然结束。若到期后才取消续签，不再重开已进入结算的原约。
    private static final String RENEWED =
            """
            EXISTS(SELECT 1 FROM lease_renewals lr WHERE lr.previous_id=l.id
                   AND (lr.cancelled_on IS NULL OR lr.cancelled_on>l.end_date))
            """;
    private static final String OCCUPIES = "l.checked_out IS NULL AND (l.end_date>=? OR NOT " + RENEWED + ")";

    static List<Long> starting(Connection c, LocalDate day) throws SQLException {
        var ids = new ArrayList<Long>();
        try (var q = sql(
                        c,
                        """
                SELECT l.house_id FROM leases l JOIN house_index i ON i.id=l.house_id
                WHERE i.deleted=0 AND
                """
                                + OCCUPIES
                                + """
                 GROUP BY l.house_id,i.status
                HAVING (MIN(l.start_date)<=? AND i.status='待入住') OR (MIN(l.start_date)>? AND i.status='在租')
                """,
                        day.toString(),
                        day.toString(),
                        day.toString());
                var r = q.executeQuery()) {
            while (r.next()) ids.add(r.getLong(1));
        }
        return ids;
    }

    /** 过期但尚未办理退租时保留在租标记，避免误判为空置。 */
    static String status(Connection c, long id) throws SQLException {
        try (var q = sql(
                        c,
                        "SELECT MIN(l.start_date) FROM leases l WHERE l.house_id=? AND " + OCCUPIES,
                        id,
                        today().toString());
                var r = q.executeQuery()) {
            if (!r.next() || r.getString(1) == null) return null;
            return LocalDate.parse(r.getString(1)).isAfter(today()) ? "待入住" : "在租";
        }
    }

    static boolean unsettled(Connection c, long id) throws SQLException {
        try (var q = sql(c, QUERY + " WHERE l.house_id=?", id);
                var r = q.executeQuery()) {
            while (r.next()) {
                var lease = read(r, today(), null);
                if (!"已结束".equals(lease.state())) return true;
            }
        }
        return false;
    }

    static final String QUERY =
            """
            SELECT l.*,u.name AS author,a.name AS closer,src.previous_id,dst.renewal_id,
            """
                    + AddressBook.HOUSE_SHARED_NAME + "," + RENEWED
                    + """
                AS renewed,
                json_extract(h.payload,'$.district') AS district,json_extract(h.payload,'$.community') AS community,
                json_extract(h.payload,'$.building') AS building,json_extract(h.payload,'$.unit') AS unit,
                json_extract(h.payload,'$.room') AS room,
                (SELECT SUM(delta) FROM lease_payments WHERE lease_id=l.id AND category='租金' AND voided_by IS NULL) AS received,
                (SELECT SUM(delta) FROM lease_payments WHERE lease_id=l.id AND category='押金' AND voided_by IS NULL) AS held
            FROM leases l JOIN houses h ON h.id=l.house_id JOIN users u ON u.id=l.creator_id
                LEFT JOIN users a ON a.id=l.closed_by
                LEFT JOIN lease_renewals src ON src.renewal_id=l.id
                LEFT JOIN lease_renewals dst ON dst.previous_id=l.id AND dst.cancelled_on IS NULL
            """;

    record Bill(String start, String end, long due, long paid) {}

    record Balance(long total, long due, long overdue, String nextDate, long nextAmount) {}

    /** 各期收款日为期初，依次冲抵最早未付租金。分月锚定起租日，避免 1 月 31 日后每月都偏到 28 日。 */
    static Balance balance(
            LocalDate start, LocalDate end, int cycle, long rent, long paid, LocalDate today, List<Bill> bills) {
        long total = 0, due = 0, overdue = 0, nextAmount = 0;
        String nextDate = "";
        LocalDate limit = end.plusDays(1);
        for (int i = 0; start.plusMonths(i).isBefore(limit); i += cycle) {
            LocalDate first = start.plusMonths(i), until = start.plusMonths(i + cycle);
            long amount = rent * cycle;
            if (until.isAfter(limit)) {
                until = limit;
                amount = 0;
                for (int m = i; m < i + cycle && start.plusMonths(m).isBefore(limit); m++) {
                    LocalDate from = start.plusMonths(m), to = start.plusMonths(m + 1);
                    long days = ChronoUnit.DAYS.between(from, to);
                    long used = Math.min(days, ChronoUnit.DAYS.between(from, limit));
                    amount += (rent * used + days / 2) / days;
                }
            }
            long covered = Math.min(amount, Math.max(0, paid - total));
            if (bills != null)
                bills.add(new Bill(first.toString(), until.minusDays(1).toString(), amount, covered));
            total += amount;
            if (!first.isAfter(today)) due += amount - covered;
            if (first.isBefore(today)) overdue += amount - covered;
            if (nextDate.isEmpty() && amount > covered) {
                nextDate = first.toString();
                nextAmount = amount - covered;
            }
        }
        return new Balance(total, due, overdue, nextDate, nextAmount);
    }

    record Lease(
            long id,
            long version,
            long houseId,
            String district,
            String community,
            String building,
            String unit,
            String room,
            String tenant,
            String phone,
            String start,
            String end,
            long rent,
            long deposit,
            int cycle,
            String notes,
            String author,
            long createdAt,
            String checkedOut,
            String closer,
            String closingNote,
            long received,
            long held,
            Balance balance,
            long depositDue,
            long refund,
            String state,
            boolean expiring,
            long previousId,
            long renewalId,
            boolean finished,
            boolean sharedName) {}

    static Lease read(ResultSet r, LocalDate today, List<Bill> bills) throws SQLException {
        LocalDate start = LocalDate.parse(r.getString("start_date")), end = LocalDate.parse(r.getString("end_date"));
        int cycle = r.getInt("cycle");
        String ended = r.getString("checked_out");
        long paid = r.getLong("received"), held = r.getLong("held"), deposit = r.getLong("deposit");
        long rent = r.getLong("rent");
        Balance b = balance(start, ended == null ? end : LocalDate.parse(ended), cycle, rent, paid, today, bills);
        long next = r.getLong("renewal_id");
        boolean finished = ended != null || r.getBoolean("renewed") && today.isAfter(end);
        long depositDue = finished ? 0 : Math.max(0, deposit - held);
        long refund = !finished ? 0 : held + Math.max(0, paid - b.total);
        String state = finished
                ? (refund > 0 || b.due > 0 ? "待结算" : "已结束")
                : next != 0 ? "已续租" : today.isBefore(start) ? "待入住" : today.isAfter(end) ? "待退租" : "在租";
        return new Lease(
                r.getLong("id"),
                r.getLong("version"),
                r.getLong("house_id"),
                r.getString("district"),
                r.getString("community"),
                r.getString("building"),
                r.getString("unit"),
                r.getString("room"),
                r.getString("tenant"),
                r.getString("phone"),
                start.toString(),
                end.toString(),
                rent,
                deposit,
                cycle,
                r.getString("notes"),
                r.getString("author"),
                r.getLong("created_at"),
                ended,
                r.getString("closer"),
                r.getString("closing_note"),
                paid,
                held,
                b,
                depositDue,
                refund,
                state,
                !finished && next == 0 && !end.isBefore(today) && !end.isAfter(today.plusDays(30)),
                r.getLong("previous_id"),
                next,
                finished,
                r.getBoolean("shared_name"));
    }
}
