package io.zpb.house.model.dto;

import java.math.BigDecimal;

public final class LeaseRequests {
    private LeaseRequests() {}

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
}
