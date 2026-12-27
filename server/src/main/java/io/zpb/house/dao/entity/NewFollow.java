package io.zpb.house.dao.entity;

public record NewFollow(
        long houseId,
        long authorId,
        long createdAt,
        String method,
        String subject,
        String content,
        String nextDate,
        Long assigneeId) {}
