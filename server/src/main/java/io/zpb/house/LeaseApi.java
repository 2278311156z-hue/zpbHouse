package io.zpb.house;

import io.zpb.house.LeaseBook.Bill;
import io.zpb.house.LeaseBook.Lease;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.zpb.house.HouseForm.field;
import static io.zpb.house.HouseStore.sql;
import static io.zpb.house.HouseStore.update;
import static io.zpb.house.LeaseBook.cents;
import static io.zpb.house.LeaseBook.date;
import static io.zpb.house.LeaseBook.today;

@RestController
@RequestMapping("/api/leases")
record LeaseApi(HouseStore store) {
    record Sign(long houseId, long houseVersion, String tenant, String phone, String start, String end,
                BigDecimal rent, BigDecimal deposit, int cycle, String notes) {}
    record Edit(long version, String tenant, String phone, String start, String end,
                BigDecimal rent, BigDecimal deposit, int cycle, String notes) {}
    private record Terms(String tenant, String phone, String start, String end,
                         long rent, long deposit, int cycle, String notes) {}
    record Receipt(long version, String kind, BigDecimal amount, String paidOn, String note) {}
    record Checkout(long version, String date, String note) {}
    record VoidInput(long version, String reason) {}
    record Entry(long id, String category, long delta, String paidOn, String note, String operator, long createdAt,
                 String voidedBy, long voidedAt, String reason) {}
    record Detail(Lease lease, List<Bill> bills, List<Entry> payments, String today) {}
    record Settlement(long version, long total, long rentalDifference, long held) {}
    record Page(List<Lease> items, int page, Map<String,Integer> counts, String today) {}

    private static final List<String> TABS = List.of("全部租约", "待收款", "已欠租", "即将到期", "待退租", "待结算", "已结束");

    @GetMapping
    Page page(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "全部租约") String tab,
              @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) throws SQLException {
        if (!TABS.contains(tab) || size < 1 || size > 50) throw new ApiError(400, "请检查筛选条件");
        String text = HouseIndex.normalize(field(q, "关键词", 100, false));
        return store.tx(false, c -> {
            LocalDate day = today();
            var counts = new LinkedHashMap<String,Integer>();
            TABS.forEach(name -> counts.put(name, 0));
            var items = new ArrayList<Lease>();
            String query = LeaseBook.QUERY + """
                    JOIN house_index i ON i.id=h.id
                    WHERE ?='' OR instr(i.keywords,?)>0 OR instr(lower(l.tenant),?)>0 OR instr(l.phone,?)>0
                    """ + (text.contains("-") ? " OR " + AddressBook.SEARCH_QUALIFIED : "")
                    + " ORDER BY l.checked_out IS NOT NULL,l.end_date,l.id DESC";
            Object[] args = text.contains("-") ? new Object[]{text,text,text,text,text} : new Object[]{text,text,text,text};
            try (var s = sql(c, query, args); var rows = s.executeQuery()) {
                while (rows.next()) {
                    var lease = LeaseBook.read(rows, day, null);
                    for (String name : TABS) {
                        boolean match = switch (name) {
                            case "全部租约" -> true;
                            case "待收款" -> lease.balance().due() > 0 || lease.depositDue() > 0;
                            case "已欠租" -> lease.balance().overdue() > 0;
                            case "即将到期" -> lease.expiring();
                            default -> name.equals(lease.state());
                        };
                        if (!match) continue;
                        counts.merge(name, 1, Integer::sum);
                        if (name.equals(tab)) items.add(lease);
                    }
                }
            }
            int current = Math.max(1, Math.min(page, (items.size() + size - 1) / size));
            int from = (current - 1) * size;
            return new Page(List.copyOf(items.subList(from, Math.min(items.size(), from + size))), current, counts, day.toString());
        });
    }

    @GetMapping("/{id}")
    Detail detail(@PathVariable long id) throws SQLException {
        return store.tx(false, c -> load(c, id));
    }

    private static Detail load(Connection c, long id) throws SQLException {
        LocalDate day = today();
        var bills = new ArrayList<Bill>();
        var payments = new ArrayList<Entry>();
        Lease lease;
        try (var q = sql(c, LeaseBook.QUERY + " WHERE l.id=?", id); var r = q.executeQuery()) {
            if (!r.next()) throw new ApiError(404, "租约不存在");
            lease = LeaseBook.read(r, day, bills);
        }
        try (var q = sql(c, """
                SELECT p.*,a.name AS operator,v.name AS voider FROM lease_payments p
                JOIN users a ON a.id=p.operator_id LEFT JOIN users v ON v.id=p.voided_by
                WHERE p.lease_id=? ORDER BY p.id DESC
                """, id); var r = q.executeQuery()) {
            while (r.next()) payments.add(new Entry(r.getLong("id"), r.getString("category"), r.getLong("delta"),
                    r.getString("paid_on"), r.getString("note"), r.getString("operator"), r.getLong("created_at"),
                    r.getString("voider"), r.getLong("voided_at"), r.getString("reason")));
        }
        return new Detail(lease, bills, payments, day.toString());
    }

    private static Terms terms(String name, String contact, String from, String to, BigDecimal monthly,
                               BigDecimal security, int cycle, String notes) {
        String tenant = field(name, "租客姓名", 50, true);
        String phone = field(contact, "租客电话", 30, true);
        if (!phone.matches("[0-9+()（） -]+") || phone.replaceAll("[^0-9]", "").length() < 3)
            throw new ApiError(400, "请检查租客电话");
        LocalDate start = date(from, "起租日"), end = date(to, "到期日");
        if (start.isAfter(end) || !end.isBefore(start.plusYears(20))) throw new ApiError(400, "请检查租期，最长支持 20 年");
        if (!Set.of(1, 3, 6, 12).contains(cycle)) throw new ApiError(400, "请选择收租周期");
        return new Terms(tenant, phone, start.toString(), end.toString(), cents(monthly, "月租", false),
                cents(security, "押金", true), cycle, field(notes, "租约备注", 1000, false));
    }

    // 在写事务内排除当前租约。已退租的只占用实际租住日期，取消的预约不再占用日期。
    private static void checkDates(Connection c, long house, long except, Terms t) throws SQLException {
        try (var q = sql(c, """
                SELECT start_date,COALESCE(checked_out,end_date) FROM leases WHERE house_id=? AND id<>?
                AND start_date<=? AND COALESCE(checked_out,end_date)>=?
                AND (checked_out IS NULL OR checked_out>=start_date)
                """, house, except, t.end, t.start); var r = q.executeQuery()) {
            if (r.next()) throw new ApiError(409, "租期与已有租约重叠（" + r.getString(1) + " 至 " + r.getString(2) + "）");
        }
    }

    @PostMapping
    Detail sign(@RequestBody Sign form) throws SQLException {
        var t = terms(form.tenant, form.phone, form.start, form.end, form.rent, form.deposit, form.cycle, form.notes);
        return store.tx(true, c -> {
            HouseStore.activeHouse(c, form.houseId);
            checkDates(c, form.houseId, 0, t);
            try (var q = sql(c, "SELECT version FROM houses WHERE id=?", form.houseId); var r = q.executeQuery()) {
                if (!r.next() || r.getLong(1) != form.houseVersion) throw new ApiError(409, "房源已修改，请重新选择");
            }
            long id = insert(c, form.houseId, t);
            store.syncStatus(c, form.houseId, "签订租约 #" + id);
            return load(c, id);
        });
    }

    private static long insert(Connection c, long houseId, Terms t) throws SQLException {
        try (var s = sql(c, """
                INSERT INTO leases(house_id,tenant,phone,start_date,end_date,rent,deposit,cycle,notes,creator_id,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?) RETURNING id
                """, houseId, t.tenant, t.phone, t.start, t.end, t.rent, t.deposit, t.cycle, t.notes,
                Actor.current().id(), System.currentTimeMillis()); var row = s.executeQuery()) {
            if (!row.next()) throw new SQLException("签约失败");
            return row.getLong(1);
        }
    }

    @PostMapping("/{id}/renew")
    Detail renew(@PathVariable long id, @RequestBody Edit form) throws SQLException {
        var t = terms(form.tenant, form.phone, form.start, form.end, form.rent, form.deposit, form.cycle, form.notes);
        return store.tx(true, c -> {
            var previous = changing(c, id, form.version);
            if (previous.checkedOut() != null) throw new ApiError(409, "已退租或已取消的租约不能续租");
            if (previous.renewalId() != 0) throw new ApiError(409, "已办理续租，请在新租约上操作");
            if (t.start.compareTo(previous.end()) <= 0) throw new ApiError(400, "续租起租日必须晚于原租约到期日");
            checkDates(c, previous.houseId(), 0, t);
            long next = insert(c, previous.houseId(), t);
            update(c, "INSERT INTO lease_renewals(previous_id,renewal_id) VALUES(?,?)", id, next);
            store.syncStatus(c, previous.houseId(), "续租 #" + id + " → #" + next + "（" + t.start + " 至 " + t.end + "）");
            return load(c, next);
        });
    }

    // 只在 BEGIN IMMEDIATE 写事务内调用，直到提交前不会有其他写入。
    private static Detail current(Connection c, long id, long version) throws SQLException {
        Detail detail = load(c, id);
        if (detail.lease.version() != version)
            throw new ApiError(409, "租约或收款记录已更新，请关闭窗口后重新打开核对");
        HouseStore.activeHouse(c, detail.lease.houseId());
        return detail;
    }

    private static Lease changing(Connection c, long id, long version) throws SQLException {
        Lease lease = current(c, id, version).lease;
        update(c, "UPDATE leases SET version=version+1 WHERE id=?", id);
        return lease;
    }

    @PutMapping("/{id}")
    Detail edit(@PathVariable long id, @RequestBody Edit form) throws SQLException {
        var t = terms(form.tenant, form.phone, form.start, form.end, form.rent, form.deposit, form.cycle, form.notes);
        return store.tx(true, c -> {
            var before = current(c, id, form.version);
            var old = before.lease;
            var changes = editChanges(old, t);
            if (changes.isEmpty()) return before;
            boolean datesChanged = !old.start().equals(t.start) || !old.end().equals(t.end);
            if (old.finished()) {
                if (datesChanged || old.rent() != t.rent || old.deposit() != t.deposit || old.cycle() != t.cycle)
                    throw new ApiError(409, "已结束或已退租的租约只能修改租客信息和备注");
            } else if (datesChanged) {
                // 不允许把新旧两份租约的先后顺序调换，或通过提前到期绕过正常的退租结算。
                if (old.previousId() != 0 && t.start.compareTo(load(c, old.previousId()).lease.end()) <= 0)
                    throw new ApiError(409, "续租起租日必须晚于原租约到期日");
                if (old.renewalId() != 0 && (t.end.compareTo(load(c, old.renewalId()).lease.start()) >= 0
                        || t.end.compareTo(today().toString()) < 0))
                    throw new ApiError(409, "到期日不能早于今天，也不能与已签的续租期重叠");
                checkDates(c, old.houseId(), id, t);
            }
            update(c, """
                    UPDATE leases SET tenant=?,phone=?,start_date=?,end_date=?,rent=?,deposit=?,cycle=?,notes=?,
                        version=version+1 WHERE id=?
                    """, t.tenant, t.phone, t.start, t.end, t.rent, t.deposit, t.cycle, t.notes, id);
            // 只按新条款重算账单，保留原始流水。校验不通过时，租约及版本号一并回滚。
            var detail = load(c, id);
            if (!old.finished()) {
                if (detail.lease.balance().total() < old.received())
                    throw new ApiError(400, "修改后的租金总额不能低于已收租金 " + BigDecimal.valueOf(old.received(), 2) + " 元");
                if (t.deposit < old.held())
                    throw new ApiError(400, "约定押金不能低于已收押金 " + BigDecimal.valueOf(old.held(), 2) + " 元");
            }
            String event = "修改租约 #" + id + " " + String.join("、", changes);
            if (datesChanged) store.syncStatus(c, old.houseId(), event);
            else HouseStore.event(c, old.houseId(), event);
            return detail;
        });
    }

    private static List<String> editChanges(Lease old, Terms t) {
        var changes = new ArrayList<String>();
        if (!old.tenant().equals(t.tenant) || !old.phone().equals(t.phone)) changes.add("租客信息");
        if (!old.start().equals(t.start)) changes.add("起租日 " + old.start() + " → " + t.start);
        if (!old.end().equals(t.end)) changes.add("到期日 " + old.end() + " → " + t.end);
        if (old.rent() != t.rent) changes.add("月租 " + BigDecimal.valueOf(old.rent(), 2) + " → " + BigDecimal.valueOf(t.rent, 2) + " 元");
        if (old.deposit() != t.deposit) changes.add("押金 " + BigDecimal.valueOf(old.deposit(), 2) + " → " + BigDecimal.valueOf(t.deposit, 2) + " 元");
        if (old.cycle() != t.cycle) changes.add("收租周期 " + old.cycle() + " → " + t.cycle + " 个月");
        if (!old.notes().equals(t.notes)) changes.add("备注");
        return changes;
    }

    @PostMapping("/{id}/payments")
    Detail receive(@PathVariable long id, @RequestBody Receipt form) throws SQLException {
        String kind = field(form.kind, "款项", 4, true);
        long amount = cents(form.amount, "金额", false);
        LocalDate paid = date(form.paidOn, "收付日期");
        if (paid.isAfter(today())) throw new ApiError(400, "收付日期不能晚于今天");
        String note = field(form.note, "流水备注", 500, false);
        return store.tx(true, c -> {
            var lease = changing(c, id, form.version);
            long limit = switch (kind) {
                case "租金" -> lease.balance().total() - lease.received();
                case "押金" -> lease.depositDue();
                case "退租金" -> lease.received() - lease.balance().total();
                case "退押金" -> lease.finished() ? lease.held() : 0;
                default -> throw new ApiError(400, "请选择款项");
            };
            if (amount > limit) throw new ApiError(400, "金额超过可登记的" + kind + "余额");
            boolean refund = kind.startsWith("退");
            update(c, """
                    INSERT INTO lease_payments(lease_id,category,delta,paid_on,note,operator_id,created_at)
                    VALUES(?,?,?,?,?,?,?)
                    """, id, refund ? kind.substring(1) : kind, refund ? -amount : amount, paid.toString(), note,
                    Actor.current().id(), System.currentTimeMillis());
            HouseStore.event(c, lease.houseId(), "租约 #" + id + " 登记" + kind + " " + BigDecimal.valueOf(amount, 2) + " 元");
            return load(c, id);
        });
    }

    @PostMapping("/{id}/payments/{paymentId}/void")
    Detail cancel(@PathVariable long id, @PathVariable long paymentId, @RequestBody VoidInput form) throws SQLException {
        var actor = Actor.requireAdmin();
        String reason = field(form.reason, "作废原因", 500, true);
        return store.tx(true, c -> {
            var lease = changing(c, id, form.version);
            if (update(c, """
                    UPDATE lease_payments SET voided_by=?,voided_at=?,reason=?
                    WHERE id=? AND lease_id=? AND voided_at IS NULL
                    """, actor.id(), System.currentTimeMillis(), reason, paymentId, id) != 1)
                throw new ApiError(409, "该流水不存在或已作废");
            Detail after = load(c, id);
            if (after.lease.received() < 0 || after.lease.held() < 0)
                throw new ApiError(409, "该笔款项已退款，请先核对并作废对应的退款记录");
            HouseStore.event(c, lease.houseId(), "租约 #" + id + " 作废流水 #" + paymentId);
            return after;
        });
    }

    private static void checkEnd(Lease lease, LocalDate day) {
        if (lease.finished()) throw new ApiError(409, "该租约已结束");
        if (lease.renewalId() != 0) throw new ApiError(409, "请先取消后续租约的预约");
        LocalDate start = LocalDate.parse(lease.start());
        if (day.isAfter(today()) || day.isAfter(LocalDate.parse(lease.end())) || (!start.isAfter(today()) && day.isBefore(start)))
            throw new ApiError(400, "最后租住日必须在租期内且不能晚于今天");
    }

    @GetMapping("/{id}/settlement")
    Settlement preview(@PathVariable long id, @RequestParam String date) throws SQLException {
        LocalDate day = date(date, "最后租住日");
        return store.tx(false, c -> {
            var lease = load(c, id).lease;
            checkEnd(lease, day);
            long total = LeaseBook.balance(LocalDate.parse(lease.start()), day, lease.cycle(), lease.rent(),
                    lease.received(), today(), null).total();
            return new Settlement(lease.version(), total, total - lease.received(), lease.held());
        });
    }

    @PostMapping("/{id}/end")
    Detail checkout(@PathVariable long id, @RequestBody Checkout form) throws SQLException {
        LocalDate day = date(form.date, "最后租住日");
        String note = field(form.note, "退租备注", 500, false);
        return store.tx(true, c -> {
            var lease = changing(c, id, form.version);
            checkEnd(lease, day);
            boolean cancelled = LocalDate.parse(lease.start()).isAfter(today());
            update(c, "UPDATE leases SET checked_out=?,closed_by=?,closed_at=?,closing_note=? WHERE id=?",
                    day.toString(), Actor.current().id(), System.currentTimeMillis(), note, id);
            if (cancelled && lease.previousId() != 0) {
                update(c, "UPDATE lease_renewals SET cancelled_on=? WHERE renewal_id=?", today().toString(), id);
                update(c, "UPDATE leases SET version=version+1 WHERE id=?", lease.previousId());
            }
            store.syncStatus(c, lease.houseId(), (cancelled ? "取消预约 #" : "办理退租 #") + id);
            return load(c, id);
        });
    }
}
