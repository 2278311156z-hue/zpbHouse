package io.zpb.house.service;

import static io.zpb.house.service.HouseService.code;

import io.zpb.house.dao.Mappers;
import io.zpb.house.dao.mapper.HouseMapper;
import io.zpb.house.model.HouseForm;
import io.zpb.house.service.HouseService.Follow;
import io.zpb.house.service.HouseService.Photo;
import io.zpb.house.service.HouseService.View;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** 在同一个读快照内批量读取房源、照片和跟进，避免为每套房重复查询。 */
public final class HouseQueries {
    private final JsonMapper json;

    public HouseQueries(JsonMapper json) {
        this.json = json;
    }

    public List<View> load(Connection c, Long id, boolean deleted) throws SQLException {
        return load(c, id == null ? null : List.of(id), deleted, false);
    }

    public List<View> pageItems(Connection c, List<Long> ids, boolean deleted) throws SQLException {
        return load(c, ids, deleted, true);
    }

    private List<View> load(Connection c, List<Long> ids, boolean deleted, boolean latestOnly) throws SQLException {
        if (ids != null && ids.isEmpty()) return List.of();
        return Mappers.call(c, HouseMapper.class, mapper -> {
            var index = new LinkedHashMap<Long, View>();
            for (var row : mapper.findHouses(ids, deleted)) {
                var view = new View(
                        row.id(),
                        code(row.id()),
                        row.version(),
                        row.creatorId(),
                        row.name(),
                        row.createdAt(),
                        row.updatedAt(),
                        json.readValue(row.payload(), HouseForm.class),
                        row.sharedName(),
                        new ArrayList<>(),
                        new ArrayList<>());
                index.put(row.id(), view);
            }
            if (index.isEmpty()) return List.of();
            for (var row : mapper.findPhotos(ids, deleted)) {
                index.get(row.houseId())
                        .photos()
                        .add(new Photo(row.id(), row.category(), row.cover(), row.uploaderId()));
            }
            for (var row : mapper.findFollows(ids, deleted, latestOnly)) {
                var follow = new Follow(
                        row.id(),
                        row.authorId(),
                        row.author(),
                        row.createdAt(),
                        row.method(),
                        row.subject(),
                        row.content(),
                        row.nextDate(),
                        row.assigneeId(),
                        row.assigneeId() == null ? "" : row.assignee(),
                        row.done());
                index.get(row.houseId()).follows().add(follow);
            }
            // 检索页保留上游排序，详情和旧客户端全量列表按更新时间返回。
            return ids == null
                    ? List.copyOf(index.values())
                    : ids.stream().map(index::get).toList();
        });
    }
}
