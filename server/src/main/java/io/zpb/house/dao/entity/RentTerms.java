package io.zpb.house.dao.entity;

/** 收租统计只取实际租期、计费条款和有效租金累计。金额单位为分。 */
public record RentTerms(String start, String end, int cycle, long rent, long received) {}
