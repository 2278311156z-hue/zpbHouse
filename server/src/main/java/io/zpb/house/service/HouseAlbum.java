package io.zpb.house.service;

import static io.zpb.house.service.HouseService.activeHouse;
import static io.zpb.house.service.HouseService.event;

import io.zpb.house.dao.Db;
import io.zpb.house.dao.Mappers;
import io.zpb.house.dao.entity.HousePhotoEntity;
import io.zpb.house.dao.mapper.HousePhotoMapper;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
public final class HouseAlbum {
    private final HouseService store;
    private final Path directory;

    public HouseAlbum(HouseService store, Db db) throws IOException {
        this.store = store;
        directory = Files.createDirectories(db.dir().resolve("photos"));
    }

    private static HousePhotoEntity find(Connection c, long id) throws SQLException {
        var photo = Mappers.call(c, HousePhotoMapper.class, mapper -> mapper.findVisible(id));
        if (photo == null) throw new ApiError(404, "图片不存在或已移除");
        return photo;
    }

    private Path file(String key, boolean thumb) {
        // 只接受由服务端生成的文件名，上传原文件名永不进入路径。
        if (!key.matches("[a-f0-9-]{36}")) throw new ApiError(500, "图片索引异常");
        return directory.resolve(key + (thumb ? "-thumb.jpg" : ".jpg"));
    }

    public byte[] read(long id, boolean thumb) throws SQLException {
        var photo = store.tx(false, c -> find(c, id));
        try {
            return Files.readAllBytes(file(photo.getStorageKey(), thumb));
        } catch (IOException ex) {
            throw new ApiError(404, "图片文件不可用，请联系管理员检查存储目录");
        }
    }

    private static Set<Long> existing(Connection c, long house) throws SQLException {
        activeHouse(c, house);
        return Mappers.call(c, HousePhotoMapper.class, mapper -> mapper.visibleIds(house));
    }

    private static boolean isFirst(Connection c, long house) throws SQLException {
        int count = existing(c, house).size();
        if (count >= 30) throw new ApiError(409, "每套房最多保留 30 张照片");
        return count == 0;
    }

    public void add(long house, MultipartFile upload, String category) throws SQLException {
        if (!Set.of("室内图", "户型图", "其他").contains(category)) throw new ApiError(400, "照片分类无效");
        store.tx(false, c -> isFirst(c, house));
        String key = UUID.randomUUID().toString();
        Path full = file(key, false);
        Path thumb = file(key, true);
        // 转码与文件写入均在写事务之外，文件成功后重新检查房屋和数量。
        try {
            HouseImages.process(upload, full, thumb);
            store.tx(true, c -> {
                boolean first = isFirst(c, house);
                Mappers.call(
                        c,
                        HousePhotoMapper.class,
                        mapper -> mapper.append(
                                house, key, category, first, Actor.current().id()));
                event(c, house, "上传照片");
                return null;
            });
        } catch (SQLException | RuntimeException failure) {
            try {
                Files.deleteIfExists(full);
                Files.deleteIfExists(thumb);
            } catch (IOException secondary) {
                failure.addSuppressed(secondary);
            }
            throw failure;
        }
    }

    public void remove(long id) throws SQLException {
        var actor = Actor.current();
        store.tx(true, c -> {
            var photo = find(c, id);
            if (!actor.admin() && actor.id() != photo.getUploaderId()) throw new ApiError(403, "只能移除自己上传的照片");
            Mappers.call(c, HousePhotoMapper.class, mapper -> {
                int changed = mapper.markRemoved(id, System.currentTimeMillis());
                if (photo.getCover()) mapper.promoteFirst(photo.getHouseId());
                return changed;
            });
            event(c, photo.getHouseId(), "移除照片 #" + id);
            return null;
        });
    }

    public void cover(long id) throws SQLException {
        store.tx(true, c -> {
            var photo = find(c, id);
            if (photo.getCover()) return null;
            Mappers.call(c, HousePhotoMapper.class, mapper -> {
                // 同一房源只有一个有效封面，须先释放旧封面的唯一索引。
                mapper.clearCover(photo.getHouseId());
                return mapper.setCover(id);
            });
            event(c, photo.getHouseId(), "设置封面 #" + id);
            return null;
        });
    }

    public void order(long house, List<Long> ids) throws SQLException {
        if (ids == null || ids.size() > 30) throw new ApiError(400, "照片排序无效");
        store.tx(true, c -> {
            var current = existing(c, house);
            if (current.size() != ids.size() || !current.equals(new HashSet<>(ids)))
                throw new ApiError(409, "照片列表已变化，请刷新后再排序");
            Mappers.call(c, HousePhotoMapper.class, mapper -> mapper.order(ids));
            event(c, house, "调整照片顺序");
            return null;
        });
    }
}
