package io.zpb.house.dao;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/** 返回与数据目录不在同一物理盘的本地卷。无法确认物理归属时不得将盘符当作设备标识。 */
@FunctionalInterface
public interface BackupDisks {
    record Volume(Path root, String id, long freeBytes, boolean usb) {
        public static final Comparator<Volume> PREFERENCE = Comparator.comparing(Volume::usb)
                .thenComparing(Comparator.comparingLong(Volume::freeBytes).reversed())
                .thenComparing(Volume::id);
    }

    List<Volume> candidates(Path dataDirectory) throws IOException;

    /** 长时间复制前复核已选卷，盘符重新分配时立即停止写入。 */
    default boolean matches(Volume volume) throws IOException {
        return Files.isDirectory(volume.root());
    }
}
