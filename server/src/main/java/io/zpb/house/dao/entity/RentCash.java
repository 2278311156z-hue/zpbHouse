package io.zpb.house.dao.entity;

/** 按收付日汇总，收取与退款均使用正数金额（分）。 */
public record RentCash(long collected, long refunded) {}
