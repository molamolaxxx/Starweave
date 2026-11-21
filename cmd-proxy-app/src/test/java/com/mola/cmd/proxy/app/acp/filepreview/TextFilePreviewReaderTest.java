package com.mola.cmd.proxy.app.acp.filepreview;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;

public class TextFilePreviewReaderTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test public void visualPreviewReadsCompleteLargeImagesAndLeavesTextToolContractUnchanged() throws Exception {
        Path workspace = temporaryFolder.newFolder("image-preview").toPath();
        java.awt.image.BufferedImage pixels = new java.awt.image.BufferedImage(1024, 1024, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(7);
        for (int y = 0; y < 1024; y++) for (int x = 0; x < 1024; x++) pixels.setRGB(x, y, random.nextInt());
        Path image = workspace.resolve("image-disguised.bin");
        assertTrue(javax.imageio.ImageIO.write(pixels, "png", image.toFile()));
        byte[] original = Files.readAllBytes(image);
        assertTrue(original.length > 2 * 1024 * 1024);
        TextFilePreviewResult result = TextFilePreviewReader.readVisual("image", workspace.toString(), image.toString(), 1024 * 1024, null);
        assertTrue(result.getMessage(), result.isAccepted());
        assertEquals("image", result.getData().get("kind"));
        assertEquals("image/png", result.getData().get("mediaType"));
        assertEquals(false, result.getData().get("truncated"));
        assertArrayEquals(original, java.util.Base64.getDecoder().decode((String) result.getData().get("contentBase64")));
        assertEquals("FILE_TOO_LARGE", TextFilePreviewReader.read("text-tool", workspace.toString(), image.toString(), null, null).getCode());
        Path fake = workspace.resolve("fake.png"); Files.write(fake, new byte[] {80, 75, 0, (byte)255});
        assertEquals("BINARY_FILE", TextFilePreviewReader.readVisual("fake", workspace.toString(), fake.toString(), null, null).getCode());
        try (java.io.RandomAccessFile out = new java.io.RandomAccessFile(image.toFile(), "rw")) { out.setLength(20 * 1024 * 1024 + 1); }
        assertEquals("FILE_TOO_LARGE", TextFilePreviewReader.readVisual("huge", workspace.toString(), image.toString(), null, null).getCode());
    }

    @Test public void downloadPreservesBinaryAndTextEncodingAndHasIndependentLimit() throws Exception {
        Path workspace = temporaryFolder.newFolder("downloads").toPath();
        for (byte[] bytes : new byte[][] {new byte[] {80, 75, 0, (byte)255},
                new byte[] {(byte)255, (byte)254, 65, 0, 13, 0, 10, 0}, new byte[2 * 1024 * 1024]}) {
            Path file = workspace.resolve("原始.jar"); Files.write(file, bytes);
            TextFilePreviewResult result = TextFilePreviewReader.download("raw", workspace.toString(), file.toString());
            assertTrue(result.getMessage(), result.isAccepted());
            assertArrayEquals(bytes, (byte[]) result.getData().get("bytes"));
        }
        Path huge = workspace.resolve("large.jar");
        try (java.io.RandomAccessFile out = new java.io.RandomAccessFile(huge.toFile(), "rw")) { out.setLength(20 * 1024 * 1024 + 1); }
        assertEquals("FILE_TOO_LARGE", TextFilePreviewReader.download("huge", workspace.toString(), huge.toString()).getCode());
        assertEquals("FILE_NOT_FOUND", TextFilePreviewReader.download("missing", workspace.toString(), "missing.jar").getCode());
        assertEquals("NOT_REGULAR_FILE", TextFilePreviewReader.download("dir", workspace.toString(), workspace.toString()).getCode());
        if (java.io.File.separatorChar == '/') {
            assertEquals("PATH_NOT_ALLOWED", TextFilePreviewReader.download("special", workspace.toString(), "/proc/self/cmdline").getCode());
            Path link = workspace.resolve("link.jar"); Files.createSymbolicLink(link, workspace.resolve("原始.jar"));
            assertEquals("PATH_NOT_ALLOWED", TextFilePreviewReader.download("link", workspace.toString(), link.toString()).getCode());
        }
    }

    @Test
    public void readsUtf8TextInsideWorkspace() throws Exception {
        Path workspace = temporaryFolder.newFolder("workspace").toPath();
        Path file = workspace.resolve("示例.java");
        Files.write(file, "class 示例 {\n}\n".getBytes(StandardCharsets.UTF_8));
        TextFilePreviewResult result = TextFilePreviewReader.read(
                "request", workspace.toString(), file.toString(), 1024, null);
        assertTrue(result.isAccepted());
        assertEquals("OK", result.getCode());
        assertTrue(result.toResultMap().get("data").contains("class 示例"));
    }

    @Test
    public void normalizesSlashPrefixedWindowsDrivePath() {
        assertEquals("C:/Users/mola/Test.java",
                TextFilePreviewReader.normalizeRequestedPath(
                        "/C:/Users/mola/Test.java", true));
        assertEquals("C:/Users/mola/Test.java",
                TextFilePreviewReader.normalizeRequestedPath(
                        "file:///C:/Users/mola/Test.java", true));
        assertEquals("/C:/Users/mola/Test.java",
                TextFilePreviewReader.normalizeRequestedPath(
                        "/C:/Users/mola/Test.java", false));
    }

    @Test
    public void readsFileOutsideWorkspace() throws Exception {
        Path workspace = temporaryFolder.newFolder("workspace").toPath();
        Path outside = Files.createTempFile("outside-preview", ".txt");
        try {
            Files.write(outside, "outside workspace".getBytes(StandardCharsets.UTF_8));
            TextFilePreviewResult result = TextFilePreviewReader.read(
                    "request", workspace.toString(), outside.toString(), 1024, null);
            assertTrue(result.isAccepted());
            assertEquals("OK", result.getCode());
            assertTrue(result.toResultMap().get("data").contains("outside workspace"));
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    public void rejectsBinaryAndOversizedFiles() throws Exception {
        Path workspace = temporaryFolder.newFolder("workspace").toPath();
        Path binary = workspace.resolve("image.bin");
        Files.write(binary, new byte[]{1, 0, 2, 3});
        TextFilePreviewResult binaryResult = TextFilePreviewReader.read(
                "binary", workspace.toString(), binary.toString(), 1024, null);
        assertFalse(binaryResult.isAccepted());
        assertEquals("BINARY_FILE", binaryResult.getCode());

        Path large = workspace.resolve("large.txt");
        Files.write(large, new byte[32]);
        TextFilePreviewResult largeResult = TextFilePreviewReader.read(
                "large", workspace.toString(), large.toString(), 8, null);
        assertFalse(largeResult.isAccepted());
        assertEquals("FILE_TOO_LARGE", largeResult.getCode());
    }
}
