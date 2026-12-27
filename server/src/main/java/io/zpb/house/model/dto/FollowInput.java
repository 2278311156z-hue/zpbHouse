package io.zpb.house.model.dto;

public record FollowInput(String method, String subject, String content, String nextDate, Long assigneeId) {}
