package io.zpb.house.dao.mapper;

import io.zpb.house.model.HouseFilter;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface HousePageMapper {
    record StatusCount(String status, long total) {}

    Long revision();

    Long lastId();

    List<String> choices(@Param("deleted") boolean deleted, @Param("field") String field);

    List<StatusCount> statusCounts(@Param("filter") HouseFilter filter);

    List<Long> ids(@Param("filter") HouseFilter filter, @Param("offset") long offset);

    List<String> exportBatch(
            @Param("filter") HouseFilter filter, @Param("offset") int offset, @Param("limit") int limit);
}
