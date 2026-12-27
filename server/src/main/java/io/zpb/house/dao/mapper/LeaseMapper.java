package io.zpb.house.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.zpb.house.dao.entity.LeaseEntity;
import io.zpb.house.dao.entity.LeaseRow;
import io.zpb.house.dao.entity.RentSchedule;
import io.zpb.house.dao.entity.RentTerms;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface LeaseMapper extends BaseMapper<LeaseEntity> {
    record Period(String start, String end) {}

    List<Long> starting(@Param("day") String day);

    String earliestStart(@Param("houseId") long houseId, @Param("day") String day);

    List<LeaseRow> forHouse(@Param("houseId") long houseId);

    List<RentSchedule> rentSchedules();

    List<RentTerms> rentTerms(@Param("start") String first, @Param("end") String last);

    LeaseRow detail(@Param("id") long id);

    Period findOverlap(
            @Param("houseId") long houseId,
            @Param("except") long except,
            @Param("start") String start,
            @Param("end") String end);

    boolean matchesHouseVersion(@Param("houseId") long houseId, @Param("expected") long expected);

    Long insertReturningId(LeaseEntity lease);
}
