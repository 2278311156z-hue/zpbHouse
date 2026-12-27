package io.zpb.house;

import static io.zpb.house.HouseStore.activeHouse;
import static io.zpb.house.HouseStore.event;
import static io.zpb.house.HouseStore.sql;
import static io.zpb.house.HouseStore.update;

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
final class HouseAlbum {
    private record Photo(long house, String key, boolean cover, long uploader) {}

    private final HouseStore store;
    private final Path directory;

    HouseAlbum(HouseStore store, Db db) throws IOException {
        this.store = store;
        directory = Files.createDirectories(db.dir().resolve("photos"));
    }

    private static Photo find(Connection c, long id) throws SQLException {
        try (var query = sql(
                        c,
                        """
                SELECT p.house_id,p.storage_key,p.cover,p.uploader_id
                FROM house_photos p JOIN houses h ON h.id=p.house_id
                WHERE p.id=? AND p.removed_at IS NULL AND h.deleted=0
                """,
                        id);
                var r = query.executeQuery()) {
            if (!r.next()) throw new ApiError(404, "图片不存在或已移除");
            return new Photo(r.getLong(1), r.getString(2), r.getBoolean(3), r.getLong(4));
        }
    }

    private Path file(String key, boolean thumb) {
        // 只接受由服务端生成的文件名，上传原文件名永不进入路径。
        if (!key.matches("[a-f0-9-]{36}")) throw new ApiError(500, "图片索引异常");
        return directory.resolve(key + (thumb ? "-thumb.jpg" : ".jpg"));
    }

    byte[] read(long id, boolean thumb) throws SQLException {
        var photo = store.tx(false, c -> find(c, id));
        try {
            return Files.readAllBytes(file(photo.key, thumb));
        } catch (IOException ex) {
            throw new ApiError(404, "图片文件不可用，请联系管理员检查存储目录");
        }
    }

    private static Set<Long> existing(Connection c, long house) throws SQLException {
        activeHouse(c, house);
        var ids = new HashSet<Long>();
        try (var query = sql(c, "SELECT id FROM house_photos WHERE house_id=? AND removed_at IS NULL", house);
                var r = query.executeQuery()) {
            while (r.next()) ids.add(r.getLong(1));
        }
        return ids;
    }

    private static boolean isFirst(Connection c, long house) throws SQLException {
        int count = existing(c, house).size();
        if (count >= 30) throw new ApiError(409, "每套房最多保留 30 张照片");
        return count == 0;
    }

    void add(long house, MultipartFile upload, String category) throws SQLException {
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
                update(
                        c,
                        """
                        INSERT INTO house_photos(house_id,storage_key,category,position,cover,uploader_id)
                        SELECT ?,?,?,COALESCE(max(position),0)+1,?,? FROM house_photos
                        WHERE house_id=? AND removed_at IS NULL
                        """,
                        house,
                        key,
                        category,
                        first ? 1 : 0,
                        Actor.current().id(),
                        house);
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

    void remove(long id) throws SQLException {
        var actor = Actor.current();
        store.tx(true, c -> {
            Photo photo = find(c, id);
            if (!actor.admin() && actor.id() != photo.uploader) throw new ApiError(403, "只能移除自己上传的照片");
            update(c, "UPDATE house_photos SET removed_at=?,cover=0 WHERE id=?", System.currentTimeMillis(), id);
            if (photo.cover) {
                update(
                        c,
                        """
                        UPDATE house_photos SET cover=1 WHERE id=(
                            SELECT id FROM house_photos WHERE house_id=? AND removed_at IS NULL
                            ORDER BY position,id LIMIT 1)
                        """,
                        photo.house);
            }
            event(c, photo.house, "移除照片 #" + id);
            return null;
        });
    }

    void cover(long id) throws SQLException {
        store.tx(true, c -> {
            Photo photo = find(c, id);
            if (photo.cover) return null;
            update(c, "UPDATE house_photos SET cover=0 WHERE house_id=? AND cover=1", photo.house);
            update(c, "UPDATE house_photos SET cover=1 WHERE id=?", id);
            event(c, photo.house, "设置封面 #" + id);
            return null;
        });
    }

    void order(long house, List<Long> ids) throws SQLException {
        if (ids == null || ids.size() > 30) throw new ApiError(400, "照片排序无效");
        store.tx(true, c -> {
            var current = existing(c, house);
            if (current.size() != ids.size() || !current.equals(new HashSet<>(ids)))
                throw new ApiError(409, "照片列表已变化，请刷新后再排序");
            int i = 0;
            for (Long id : ids) update(c, "UPDATE house_photos SET position=? WHERE id=?", ++i, id);
            event(c, house, "调整照片顺序");
            return null;
        });
    }
}
