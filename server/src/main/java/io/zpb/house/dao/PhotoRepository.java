package io.zpb.house.dao;

import io.zpb.house.dao.entity.HousePhotoEntity;
import io.zpb.house.dao.mapper.HousePhotoMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public final class PhotoRepository {
    public HousePhotoEntity find(Connection c, long id) throws SQLException {
        return Mappers.call(c, HousePhotoMapper.class, m -> m.findVisible(id));
    }

    public Set<Long> visibleIds(Connection c, long house) throws SQLException {
        return Mappers.call(c, HousePhotoMapper.class, m -> m.visibleIds(house));
    }

    public void append(Connection c, long house, String key, String category, boolean first, long actor)
            throws SQLException {
        Mappers.call(c, HousePhotoMapper.class, mapper -> mapper.append(house, key, category, first, actor));
    }

    public void remove(Connection c, HousePhotoEntity photo) throws SQLException {
        Mappers.call(c, HousePhotoMapper.class, mapper -> {
            int changed = mapper.markRemoved(photo.getId(), System.currentTimeMillis());
            if (photo.getCover()) mapper.promoteFirst(photo.getHouseId());
            return changed;
        });
    }

    public void cover(Connection c, HousePhotoEntity photo) throws SQLException {
        Mappers.call(c, HousePhotoMapper.class, mapper -> {
            // 同一房源只有一个有效封面，须先释放旧封面的唯一索引。
            mapper.clearCover(photo.getHouseId());
            return mapper.setCover(photo.getId());
        });
    }

    public void order(Connection c, List<Long> ids) throws SQLException {
        Mappers.call(c, HousePhotoMapper.class, m -> m.order(ids));
    }
}
