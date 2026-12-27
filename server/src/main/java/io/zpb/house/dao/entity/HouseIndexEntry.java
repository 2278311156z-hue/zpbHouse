package io.zpb.house.dao.entity;

public record HouseIndexEntry(
        long id,
        String status,
        String district,
        String community,
        String orientation,
        String decoration,
        int bedrooms,
        double area,
        double rent,
        String keywords,
        Long communityId) {}
