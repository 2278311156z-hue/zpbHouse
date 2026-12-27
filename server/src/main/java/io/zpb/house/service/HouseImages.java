package io.zpb.house.service;

import io.zpb.house.exception.ApiError;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.web.multipart.MultipartFile;

/** 对实际图片内容解码、纠正方向再重编码。只存处理后的静态图，不保留 GPS 和原始元数据。 */
public final class HouseImages {
    private static final Semaphore SLOT = new Semaphore(1, true);
    private static final Set<String> FORMATS = Set.of("jpeg", "jpg", "png", "webp");

    private HouseImages() {}

    public static void process(MultipartFile upload, Path full, Path thumb) {
        if (upload.isEmpty()) throw new ApiError(400, "请选择图片");
        if (upload.getSize() > 15L * 1024 * 1024) throw new ApiError(413, "单张照片不能超过 15 MB");
        try {
            if (!SLOT.tryAcquire(20, TimeUnit.SECONDS)) throw new ApiError(429, "正在处理其他图片，请稍后重试");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiError(503, "图片处理被中断，请重试");
        }
        try {
            byte[] data = upload.getBytes();
            BufferedImage source = decode(data);
            int orientation = orientation(data);
            BufferedImage visible = render(source, 3200, orientation);
            jpeg(visible, full, 0.90f);
            jpeg(render(visible, 480, 1), thumb, 0.80f);
        } catch (IOException ex) {
            throw new ApiError(503, "无法保存照片，请检查服务器存储空间和权限");
        } finally {
            SLOT.release();
        }
    }

    private static BufferedImage decode(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new ApiError(400, "仅接受 JPEG、PNG 和 WebP 照片");
            var reader = readers.next();
            try {
                if (!FORMATS.contains(reader.getFormatName().toLowerCase(Locale.ROOT)))
                    throw new ApiError(400, "仅接受 JPEG、PNG 和 WebP 照片");
                reader.setInput(input, false, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > 16_000 || h > 16_000 || (long) w * h > 40_000_000)
                    throw new ApiError(400, "照片尺寸超限，请压缩至 4000 万像素内");
                BufferedImage image = reader.read(0);
                if (image == null) throw new ApiError(400, "照片内容损坏，请换一张照片");
                return image;
            } finally {
                reader.dispose();
            }
        } catch (ApiError err) {
            throw err;
        } catch (IOException | RuntimeException problem) {
            throw new ApiError(400, "无法识别照片，请检查图片是否损坏或格式是否支持");
        }
    }

    private static void jpeg(BufferedImage image, Path path, float quality) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        try (var file = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW);
                var output = new MemoryCacheImageOutputStream(file)) {
            var settings = writer.getDefaultWriteParam();
            settings.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            settings.setCompressionQuality(quality);
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), settings);
        } finally {
            writer.dispose();
        }
    }

    private static BufferedImage render(BufferedImage source, int side, int direction) {
        int w = source.getWidth(), h = source.getHeight();
        double ratio = Math.min(1.0, (double) side / Math.max(w, h));
        int width = Math.max(1, (int) Math.round((direction >= 5 ? h : w) * ratio));
        int height = Math.max(1, (int) Math.round((direction >= 5 ? w : h) * ratio));
        var canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = canvas.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.scale((double) width / (direction >= 5 ? h : w), (double) height / (direction >= 5 ? w : h));
            g.drawImage(
                    source,
                    switch (direction) {
                        case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
                        case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
                        case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
                        case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
                        case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
                        case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
                        case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
                        default -> new AffineTransform();
                    },
                    null);
        } finally {
            g.dispose();
        }
        return canvas;
    }

    /** 仅访问第一个 TIFF 目录中的方向字段，忽略缩略图、嵌套目录及未知元数据。 */
    private static int exif(ByteBuffer bytes, int offset, int length) {
        if (offset < 0 || length < 8 || offset > bytes.capacity() - length) return 1;
        ByteBuffer tiff = bytes.slice(offset, length);
        if (tiff.getInt(0) == 0x45786966 && length >= 14) tiff = tiff.slice(6, length - 6);
        if (tiff.getShort(0) == 0x4949) tiff.order(ByteOrder.LITTLE_ENDIAN);
        else if (tiff.getShort(0) != 0x4d4d) return 1;
        if (tiff.getShort(2) != 42) return 1;
        int start = tiff.getInt(4);
        if (start < 8 || start > tiff.capacity() - 2) return 1;
        int count = Short.toUnsignedInt(tiff.getShort(start));
        for (int i = 0; i < count; i++) {
            int entry = start + 2 + 12 * i;
            if (entry > tiff.capacity() - 12) break;
            if (tiff.getShort(entry) == 0x112 && tiff.getShort(entry + 2) == 3 && tiff.getInt(entry + 4) == 1) {
                int result = tiff.getShort(entry + 8);
                if (result >= 1 && result <= 8) return result;
            }
        }
        return 1;
    }

    private static int orientation(byte[] bytes) {
        var data = ByteBuffer.wrap(bytes);
        if (bytes.length < 12) return 1;
        if (data.getShort(0) == (short) 0xffd8) {
            for (int p = 2; p <= bytes.length - 4; ) {
                int marker = Short.toUnsignedInt(data.getShort(p));
                if (marker == 0xffda || marker == 0xffd9) break;
                int length = Short.toUnsignedInt(data.getShort(p + 2)) - 2;
                if (length < 0 || length > bytes.length - p - 4) break;
                if (marker == 0xffe1 && length >= 14 && data.getInt(p + 4) == 0x45786966)
                    return exif(data, p + 4, length);
                p += 4 + length;
            }
        } else if (data.getInt(0) == 0x89504e47) {
            for (int p = 8; p <= bytes.length - 12; ) {
                int length = data.getInt(p);
                if (length < 0 || length > bytes.length - p - 12) break;
                if (data.getInt(p + 4) == 0x65584966) return exif(data, p + 8, length);
                p += 12 + length;
            }
        } else if (data.getInt(0) == 0x52494646) {
            for (int p = 12; p <= bytes.length - 8; ) {
                int length = Integer.reverseBytes(data.getInt(p + 4));
                if (length < 0 || length > bytes.length - p - 8) break;
                if (data.getInt(p) == 0x45584946) return exif(data, p + 8, length);
                p += 8 + length + (length & 1);
            }
        }
        return 1;
    }
}
