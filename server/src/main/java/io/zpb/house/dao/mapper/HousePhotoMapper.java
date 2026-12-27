package io.zpb.house.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.zpb.house.dao.entity.HousePhotoEntity;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Param;

public interface HousePhotoMapper extends BaseMapper<HousePhotoEntity> {
    HousePhotoEntity findVisible(@Param("id") long id);

    int append(
            @Param("houseId") long houseId,
            @Param("storageKey") String storageKey,
            @Param("category") String category,
            @Param("cover") boolean cover,
            @Param("uploaderId") long uploaderId);

    int promoteFirst(@Param("houseId") long houseId);

    default Set<Long> visibleIds(long houseId) {
        return selectList(Wrappers.lambdaQuery(HousePhotoEntity.class)
                        .select(HousePhotoEntity::getId)
                        .eq(HousePhotoEntity::getHouseId, houseId)
                        .isNull(HousePhotoEntity::getRemovedAt))
                .stream()
                .map(HousePhotoEntity::getId)
                .collect(Collectors.toSet());
    }

    default int markRemoved(long id, long removedAt) {
        return update(Wrappers.lambdaUpdate(HousePhotoEntity.class)
                .set(HousePhotoEntity::getRemovedAt, removedAt)
                .set(HousePhotoEntity::getCover, false)
                .eq(HousePhotoEntity::getId, id));
    }

    default int clearCover(long houseId) {
        return update(Wrappers.lambdaUpdate(HousePhotoEntity.class)
                .set(HousePhotoEntity::getCover, false)
                .eq(HousePhotoEntity::getHouseId, houseId)
                .eq(HousePhotoEntity::getCover, true));
    }

    default int setCover(long id) {
        return update(Wrappers.lambdaUpdate(HousePhotoEntity.class)
                .set(HousePhotoEntity::getCover, true)
                .eq(HousePhotoEntity::getId, id));
    }

    default int order(List<Long> ids) {
        int changed = 0;
        for (int i = 0; i < ids.size(); i++) {
            changed += update(Wrappers.lambdaUpdate(HousePhotoEntity.class)
                    .set(HousePhotoEntity::getPosition, i + 1)
                    .eq(HousePhotoEntity::getId, ids.get(i)));
        }
        return changed;
    }
}
