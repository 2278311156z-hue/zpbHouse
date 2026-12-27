package io.zpb.house.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class LeaseModels {
    private LeaseModels() {}

    public record Sign(
            long houseId,
            long houseVersion,
            String tenant,
            String phone,
            String start,
            String end,
            BigDecimal rent,
            BigDecimal deposit,
            int cycle,
            String notes) {}

    public record Edit(
            long version,
            String tenant,
            String phone,
            String start,
            String end,
            BigDecimal rent,
            BigDecimal deposit,
            int cycle,
            String notes) {}

    public record Receipt(long version, String kind, BigDecimal amount, String paidOn, String note) {}

    public record Checkout(long version, String date, String note) {}

    public record VoidInput(long version, String reason) {}

    public record Entry(
            long id,
            String category,
            long delta,
            String paidOn,
            String note,
            String operator,
            long createdAt,
            String voidedBy,
            long voidedAt,
            String reason) {}

    public record Detail(Lease lease, List<Bill> bills, List<Entry> payments, String today) {}

    public record Settlement(long version, long total, long rentalDifference, long held) {}

    public record Page(List<Lease> items, int page, Map<String, Integer> counts, String today) {}

    public record Bill(String start, String end, long due, long paid) {}

    public record Balance(long total, long due, long overdue, String nextDate, long nextAmount) {}

    public record Lease(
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
}
