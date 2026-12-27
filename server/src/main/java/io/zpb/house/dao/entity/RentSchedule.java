package io.zpb.house.dao.entity;

/** 用原起租日、实际截止日和收租周期确定有应收账单的年份。 */
public record RentSchedule(String start, String end, int cycle) {}
