package io.zpb.house.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.zpb.house.dao.entity.HouseEntity;
import io.zpb.house.dao.entity.HouseIndexEntry;
import io.zpb.house.dao.entity.NewFollow;
import io.zpb.house.model.vo.FollowTasks;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface HouseMapper extends BaseMapper<HouseEntity> {
    record HouseRow(
            long id,
            long version,
            long creatorId,
            String name,
            long createdAt,
            long updatedAt,
            String payload,
            boolean sharedName) {}

    record PhotoRow(long houseId, long id, String category, boolean cover, long uploaderId) {}

    record FollowRow(
            long houseId,
            long id,
            long authorId,
            String author,
            long createdAt,
            String method,
            String subject,
            String content,
            String nextDate,
            Long assigneeId,
            String assignee,
            boolean done) {}

    record Archive(long id, long version, String payload, Long communityId) {}

    record Task(long houseId, boolean done) {}

    List<HouseRow> findHouses(@Param("ids") List<Long> ids, @Param("deleted") boolean deleted);

    List<PhotoRow> findPhotos(@Param("ids") List<Long> ids, @Param("deleted") boolean deleted);

    List<FollowRow> findFollows(
            @Param("ids") List<Long> ids, @Param("deleted") boolean deleted, @Param("latestOnly") boolean latestOnly);

    Long create(
            @Param("addressKey") String key,
            @Param("payload") String payload,
            @Param("creatorId") long creatorId,
            @Param("now") long now);

    Archive findActive(long id);

    List<Archive> findCommunityBatch(@Param("communityId") long communityId, @Param("afterId") long afterId);

    List<Archive> missingIndex(long afterId);

    int addIndex(HouseIndexEntry entry);

    int addEvent(
            @Param("id") long id, @Param("actor") long actor, @Param("event") String event, @Param("now") long now);

    int snapshot(
            @Param("id") long id, @Param("actor") long actor, @Param("event") String event, @Param("now") long now);

    int replace(
            @Param("id") long id,
            @Param("version") long version,
            @Param("payload") String payload,
            @Param("addressKey") String key,
            @Param("now") long now);

    int toggleDeleted(@Param("id") long id, @Param("restore") boolean restore);

    int reassign(@Param("fromId") long fromId, @Param("toId") long toId);

    int addFollow(NewFollow follow);

    record TaskCount(String state, long total) {}

    long dueTasks(@Param("assignee") long assignee, @Param("today") String today);

    List<TaskCount> taskCounts(@Param("assignee") Long assignee, @Param("today") String today);

    List<FollowTasks.Item> tasks(
            @Param("assignee") Long assignee,
            @Param("today") String today,
            @Param("status") String status,
            @Param("limit") int limit,
            @Param("offset") long offset);

    Task findTask(long followId);

    int finishTask(long followId);
}
