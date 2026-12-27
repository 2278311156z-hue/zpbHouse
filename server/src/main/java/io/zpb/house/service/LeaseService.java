package io.zpb.house.service;

import io.zpb.house.dao.HouseTransactions;
import io.zpb.house.dao.LeaseRepository;
import io.zpb.house.dao.SchemaScripts;
import io.zpb.house.dao.entity.LeaseRow;
import io.zpb.house.model.LeaseModels.Balance;
import io.zpb.house.model.LeaseModels.Bill;
import io.zpb.house.model.LeaseModels.Lease;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** 租约、账单和线下流水。数据库和返回值的金额均为分，录入时才由元转换。 */
public final class LeaseService {
    private LeaseService() {}

    public static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai"));
    }

    public static void install(Connection c) throws SQLException {
        HouseTransactions.transaction(c, true, connection -> {
            SchemaScripts.run(connection, "leases.sql");
            // 缺失或版本落后时才分批补齐。派生索引和原始流水严格分离。
            LocalDate day = today();
            long cursor = 0;
            while (true) {
                var rows = LeaseRepository.missing(connection, cursor);
                if (rows.isEmpty()) break;
                LeaseRepository.index(
                        connection,
                        rows.stream().map(row -> read(row, day, null)).toList());
                cursor = rows.getLast().id();
            }
            return null;
        });
    }

    public static List<Long> starting(Connection c, LocalDate day) throws SQLException {
        return LeaseRepository.starting(c, day);
    }

    /** 过期但尚未办理退租时保留在租标记，避免误判为空置。 */
    public static String status(Connection c, long id) throws SQLException {
        LocalDate day = today();
        String start = LeaseRepository.earliestStart(c, id, day);
        if (start == null) return null;
        return LocalDate.parse(start).isAfter(day) ? "待入住" : "在租";
    }

    public static boolean unsettled(Connection c, long id) throws SQLException {
        LocalDate day = today();
        var rows = LeaseRepository.forHouse(c, id);
        return rows.stream().map(row -> read(row, day, null)).anyMatch(lease -> !"已结束".equals(lease.state()));
    }

    /** 各期收款日为期初，依次冲抵最早未付租金。分月锚定起租日，避免 1 月 31 日后每月都偏到 28 日。 */
    public static Balance balance(
            LocalDate start, LocalDate end, int cycle, long rent, long paid, LocalDate today, List<Bill> bills) {
        long total = 0;
        long due = 0;
        long overdue = 0;
        long nextAmount = 0;
        String nextDate = "";
        LocalDate limit = end.plusDays(1);
        for (int i = 0; start.plusMonths(i).isBefore(limit); i += cycle) {
            LocalDate first = start.plusMonths(i);
            long amount = charge(start, limit, cycle, rent, i);
            long covered = Math.min(amount, Math.max(0, paid - total));
            if (bills != null) {
                LocalDate until = start.plusMonths(i + cycle);
                LocalDate last = (until.isAfter(limit) ? limit : until).minusDays(1);
                bills.add(new Bill(first.toString(), last.toString(), amount, covered));
            }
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

    /** 逐期账单与统计共用的计费规则，limit 为实际租期结束日的次日。 */
    static long charge(LocalDate start, LocalDate limit, int cycle, long rent, int offset) {
        if (!start.plusMonths(offset + cycle).isAfter(limit)) return rent * cycle;
        long amount = 0;
        for (int m = offset; m < offset + cycle && start.plusMonths(m).isBefore(limit); m++) {
            LocalDate from = start.plusMonths(m);
            LocalDate to = start.plusMonths(m + 1);
            long days = ChronoUnit.DAYS.between(from, to);
            long used = Math.min(days, ChronoUnit.DAYS.between(from, limit));
            amount += (rent * used + days / 2) / days;
        }
        return amount;
    }

    private static String state(
            boolean finished,
            boolean pendingSettlement,
            boolean renewed,
            LocalDate today,
            LocalDate start,
            LocalDate end) {
        if (finished) return pendingSettlement ? "待结算" : "已结束";
        if (renewed) return "已续租";
        if (today.isBefore(start)) return "待入住";
        return today.isAfter(end) ? "待退租" : "在租";
    }

    public static Lease read(LeaseRow row, LocalDate today, List<Bill> bills) {
        LocalDate start = LocalDate.parse(row.startDate());
        LocalDate end = LocalDate.parse(row.endDate());
        int cycle = row.cycle();
        String ended = row.checkedOut();
        long paid = row.received();
        long held = row.held();
        long deposit = row.deposit();
        long rent = row.rent();
        Balance b = balance(start, ended == null ? end : LocalDate.parse(ended), cycle, rent, paid, today, bills);
        long next = row.renewalId();
        boolean finished = ended != null || row.renewed() && today.isAfter(end);
        long depositDue = finished ? 0 : Math.max(0, deposit - held);
        long refund = !finished ? 0 : held + Math.max(0, paid - b.total());
        String state = state(finished, refund > 0 || b.due() > 0, next != 0, today, start, end);
        return new Lease(
                row.id(),
                row.version(),
                row.houseId(),
                row.district(),
                row.community(),
                row.building(),
                row.unit(),
                row.room(),
                row.tenant(),
                row.phone(),
                start.toString(),
                end.toString(),
                rent,
                deposit,
                cycle,
                row.notes(),
                row.author(),
                row.createdAt(),
                ended,
                row.closer(),
                row.closingNote(),
                paid,
                held,
                b,
                depositDue,
                refund,
                state,
                !finished && next == 0 && !end.isBefore(today) && !end.isAfter(today.plusDays(30)),
                row.previousId(),
                next,
                finished,
                row.sharedName());
    }
}
