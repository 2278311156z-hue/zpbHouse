package io.zpb.house.model;

public final class AccountModels {
    private AccountModels() {}

    public record Ticket(long id, long revision) {}

    public record User(long id, String name, String phone, boolean admin, boolean mustChange, boolean enabled) {}

    public record Person(long id, String name) {}

    public record Form(String name, String phone, Boolean admin, Boolean enabled, String password, Long transferTo) {}
}
