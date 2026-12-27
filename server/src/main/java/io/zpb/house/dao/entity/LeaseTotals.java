package io.zpb.house.dao.entity;

public record LeaseTotals(int all, int due, int overdue, int expiring, int checkout, int settling, int closed) {}
