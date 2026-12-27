package io.zpb.house.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.zpb.house.dao.entity.DistrictEntity;
import org.apache.ibatis.annotations.Param;

public interface DistrictMapper extends BaseMapper<DistrictEntity> {
    Long createDistrict(@Param("name") String name, @Param("key") String key);

    int seedDistrict(@Param("name") String name, @Param("key") String key);
}
