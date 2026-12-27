package io.zpb.house.dao.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface HouseHistoryMapper {
    record Snapshot(long id, String actor, String event, long happenedAt, String before, String after) {}

    List<Snapshot> page(@Param("houseId") long houseId, @Param("before") long before, @Param("limit") int limit);
}
