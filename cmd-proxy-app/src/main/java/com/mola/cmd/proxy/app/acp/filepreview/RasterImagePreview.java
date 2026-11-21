package com.mola.cmd.proxy.app.acp.filepreview;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Sniffs passive raster formats; SVG/HTML must never enter the image data URL path. */
public final class RasterImagePreview {
    private RasterImagePreview() { }
    public static String contentType(Path path) throws IOException {
        byte[] header = new byte[12];
        int count = 0;
        try (InputStream input = Files.newInputStream(path)) {
            while (count < header.length) {
                int read = input.read(header, count, header.length - count);
                if (read < 0) break;
                count += read;
            }
        }
        if (count >= 8 && header[0] == (byte)137 && header[1] == 80 && header[2] == 78
                && header[3] == 71 && header[4] == 13 && header[5] == 10 && header[6] == 26 && header[7] == 10) return "image/png";
        if (count >= 3 && header[0] == (byte)255 && header[1] == (byte)216 && header[2] == (byte)255) return "image/jpeg";
        if (count >= 6 && header[0] == 'G' && header[1] == 'I' && header[2] == 'F' && header[3] == '8'
                && (header[4] == '7' || header[4] == '9') && header[5] == 'a') return "image/gif";
        if (count >= 12 && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P') return "image/webp";
        return null;
    }
}
