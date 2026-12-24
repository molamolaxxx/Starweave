package com.mola.cmd.proxy.app.acp.filepreview;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SessionResourcePreview {
    static final int MAX_TEXT_BYTES = 128 * 1024;
    private static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;
    private static final int MAX_IMAGE_SIDE = 8192;
    private static final long MAX_IMAGE_PIXELS = 16_000_000;

    private SessionResourcePreview() { }

    public static Map<String, Object> read(Path path, String contentType) throws IOException {
        String imageType = RasterImagePreview.contentType(path);
        Map<String, Object> preview = new LinkedHashMap<>();
        preview.put("fileName", path.getFileName().toString());
        preview.put("contentType", imageType == null ? contentType : imageType);
        preview.put("kind", "binary");
        preview.put("truncated", false);

        try (InputStream input = Files.newInputStream(path)) {
            if (imageType != null) {
                long size = Files.size(path);
                if (size > MAX_IMAGE_BYTES || !canPreviewImage(path, imageType)) return preview;
                byte[] bytes = readPrefix(input, (int) size + 1);
                if (bytes.length != size) return preview;
                preview.put("kind", "image");
                preview.put("contentBase64", Base64.getEncoder().encodeToString(bytes));
                return preview;
            }

            byte[] header = readPrefix(input, 8);
            if (isBinaryContainer(header)) return preview;
            byte[] rest = readPrefix(input, MAX_TEXT_BYTES - header.length + 1);
            int length = Math.min(header.length + rest.length, MAX_TEXT_BYTES);
            byte[] text = Arrays.copyOf(header, length);
            System.arraycopy(rest, 0, text, header.length, length - header.length);
            boolean truncated = header.length + rest.length > length;
            try {
                preview.put("content", TextFilePreviewReader.decodeSessionText(text, truncated));
                preview.put("kind", "text");
                preview.put("truncated", truncated);
            } catch (CharacterCodingException ignored) {
                // Keep the original file available for download.
            }
        }
        return preview;
    }

    private static byte[] readPrefix(InputStream input, int limit) throws IOException {
        byte[] bytes = new byte[limit];
        int length = 0;
        while (length < limit) {
            int count = input.read(bytes, length, limit - length);
            if (count < 0) break;
            length += count;
        }
        return length == limit ? bytes : Arrays.copyOf(bytes, length);
    }

    private static boolean isBinaryContainer(byte[] header) {
        return (header.length >= 4 && header[0] == 'P' && header[1] == 'K'
                && ((header[2] == 3 && header[3] == 4)
                || (header[2] == 5 && header[3] == 6) || (header[2] == 7 && header[3] == 8)))
                || (header.length >= 2 && header[0] == 0x1f && header[1] == (byte) 0x8b)
                || Arrays.equals(header, new byte[] {
                    (byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1});
    }

    private static boolean canPreviewImage(Path path, String imageType) {
        try (FileImageInputStream image = new FileImageInputStream(path.toFile())) {
            if ("image/webp".equals(imageType)) return canPreviewWebp(image);
            if ("image/gif".equals(imageType)) {
                image.seek(6);
                image.setByteOrder(ByteOrder.LITTLE_ENDIAN);
                if (!fits(image.readUnsignedShort(), image.readUnsignedShort())) return false;
                image.seek(0);
                image.setByteOrder(ByteOrder.BIG_ENDIAN);
            }
            Iterator<ImageReader> readers = ImageIO.getImageReadersByMIMEType(imageType);
            if (!readers.hasNext()) return false;
            ImageReader reader = readers.next();
            try {
                reader.setInput(image, true, true);
                return fits(reader.getWidth(0), reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException invalidImage) {
            return false;
        }
    }

    private static boolean canPreviewWebp(FileImageInputStream image) throws IOException {
        image.seek(12);
        // WebP variants place canvas or frame dimensions in the first RIFF chunk.
        int format = image.readInt();
        image.skipBytes(4);
        switch (format) {
            case 0x56503858: // VP8X
                image.skipBytes(4);
                return fits(1 + read24(image), 1 + read24(image));
            case 0x5650384c: // VP8L
                if (image.readUnsignedByte() != 0x2f) return false;
                int packed = read24(image) | (image.readUnsignedByte() << 24);
                return fits(1 + (packed & 0x3fff), 1 + ((packed >>> 14) & 0x3fff));
            case 0x56503820: // VP8
                image.skipBytes(3);
                if (read24(image) != 0x2a019d) return false;
                image.setByteOrder(ByteOrder.LITTLE_ENDIAN);
                return fits(image.readUnsignedShort() & 0x3fff, image.readUnsignedShort() & 0x3fff);
            default:
                return false;
        }
    }

    private static int read24(FileImageInputStream image) throws IOException {
        return image.readUnsignedByte() | (image.readUnsignedByte() << 8) | (image.readUnsignedByte() << 16);
    }

    private static boolean fits(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_IMAGE_SIDE && height <= MAX_IMAGE_SIDE
                && (long) width * height <= MAX_IMAGE_PIXELS;
    }
}
