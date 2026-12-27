package io.zpb.house.dao;

import static io.zpb.house.model.vo.HouseViews.code;

import io.zpb.house.dao.mapper.HouseHistoryMapper;
import io.zpb.house.dao.mapper.HouseMapper;
import io.zpb.house.dao.mapper.HousePageMapper;
import io.zpb.house.model.HouseFilter;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.vo.FollowTasks;
import io.zpb.house.model.vo.HouseViews.Follow;
import io.zpb.house.model.vo.HouseViews.Options;
import io.zpb.house.model.vo.HouseViews.Photo;
import io.zpb.house.model.vo.HouseViews.View;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 在同一个读快照内批量读取房源、照片和跟进，避免为每套房重复查询。 */
@Component
public final class HouseQueryRepository {
    private final JsonMapper json = JsonMapper.builder().build();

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

    public static Long revision(Connection c) throws SQLException {
        return Mappers.call(c, HousePageMapper.class, HousePageMapper::revision);
    }

    public static List<HouseHistoryMapper.Snapshot> history(Connection c, long id, long before, int limit)
            throws SQLException {
        return Mappers.call(c, HouseHistoryMapper.class, mapper -> mapper.page(id, before, limit));
    }

    public Options options(Connection c, boolean deleted) throws SQLException {
        return Mappers.call(
                c,
                HousePageMapper.class,
                m -> new Options(
                        m.choices(deleted, "district"), m.choices(deleted, "community"),
                        m.choices(deleted, "orientation"), m.choices(deleted, "decoration")));
    }

    public List<HousePageMapper.StatusCount> counts(Connection c, HouseFilter filter) throws SQLException {
        return Mappers.call(c, HousePageMapper.class, mapper -> mapper.statusCounts(filter));
    }

    public List<Long> pageIds(Connection c, HouseFilter filter, long offset) throws SQLException {
        return Mappers.call(c, HousePageMapper.class, mapper -> mapper.ids(filter, offset));
    }

    public long dueTasks(Connection c, long assignee, String today) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.dueTasks(assignee, today));
    }

    public List<HouseMapper.TaskCount> taskCounts(Connection c, Long assignee, String today) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.taskCounts(assignee, today));
    }

    public List<FollowTasks.Item> tasks(
            Connection c, Long assignee, String today, String status, int limit, long offset) throws SQLException {
        return Mappers.call(c, HouseMapper.class, mapper -> mapper.tasks(assignee, today, status, limit, offset));
    }

    public Long lastId(Connection c) throws SQLException {
        return Mappers.call(c, HousePageMapper.class, HousePageMapper::lastId);
    }

    public List<String> exportBatch(Connection c, HouseFilter filter, int offset, int limit) throws SQLException {
        return Mappers.call(c, HousePageMapper.class, mapper -> mapper.exportBatch(filter, offset, limit));
    }
}
