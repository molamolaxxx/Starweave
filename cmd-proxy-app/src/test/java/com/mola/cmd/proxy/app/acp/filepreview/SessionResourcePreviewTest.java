package com.mola.cmd.proxy.app.acp.filepreview;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class SessionResourcePreviewTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void officeArchivesAndCompressedSvgNeverBecomeText() throws Exception {
        String[] extensions = {"docx", "xlsx", "pptx"};
        String[] types = {"wordprocessingml.document", "spreadsheetml.sheet", "presentationml.presentation"};
        for (int index = 0; index < extensions.length; index++) {
            Path file = temporary.newFile("sample." + extensions[index]).toPath();
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
                zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
                zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            }
            assertDownloadOnly(SessionResourcePreview.read(file,
                    "application/vnd.openxmlformats-officedocument." + types[index]));
        }

        Path svgz = temporary.newFile("sample.svgz").toPath();
        try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(svgz))) {
            gzip.write("<svg/>".getBytes(StandardCharsets.UTF_8));
        }
        assertDownloadOnly(SessionResourcePreview.read(svgz, "image/svg+xml"));

        Path legacyWord = temporary.newFile("sample.doc").toPath();
        Files.write(legacyWord, new byte[] {
                (byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1});
        assertDownloadOnly(SessionResourcePreview.read(legacyWord, "application/msword"));
    }

    @Test
    public void textPreviewIsBoundedAndKeepsCompleteCharacters() throws Exception {
        Path xml = temporary.newFile("sample.xml").toPath();
        Files.write(xml, "<note>你好</note>".getBytes(StandardCharsets.UTF_8));
        assertEquals("<note>你好</note>", SessionResourcePreview.read(xml, "application/xml").get("content"));

        Path markdown = temporary.newFile("sample.md").toPath();
        int max = SessionResourcePreview.MAX_TEXT_BYTES;
        byte[] bytes = new byte[max + 2];
        Arrays.fill(bytes, 0, max - 1, (byte) 'a');
        System.arraycopy("你".getBytes(StandardCharsets.UTF_8), 0, bytes, max - 1, 3);
        Files.write(markdown, bytes);
        Map<String, Object> preview = SessionResourcePreview.read(markdown, "text/markdown");
        assertEquals("text", preview.get("kind"));
        assertEquals(true, preview.get("truncated"));
        assertEquals(max - 1, ((String) preview.get("content")).length());

        Files.write(markdown, new byte[] {'a', (byte) 0xff});
        assertDownloadOnly(SessionResourcePreview.read(markdown, "text/markdown"));
    }

    @Test
    public void rasterPreviewChecksDimensionsBeforeSendingImageBytes() throws Exception {
        Path png = temporary.newFile("sample.png").toPath();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", png.toFile());
        assertEquals("image", SessionResourcePreview.read(png, "image/png").get("kind"));
        ImageIO.write(new BufferedImage(8193, 1, BufferedImage.TYPE_INT_RGB), "png", png.toFile());
        assertDownloadOnly(SessionResourcePreview.read(png, "image/png"));
    }

    private static void assertDownloadOnly(Map<String, Object> preview) {
        assertEquals("binary", preview.get("kind"));
        assertFalse(preview.containsKey("content"));
        assertFalse(preview.containsKey("contentBase64"));
    }
}
