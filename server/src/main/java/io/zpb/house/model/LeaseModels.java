package io.zpb.house.model;

public final class LeaseModels {
    private LeaseModels() {}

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
