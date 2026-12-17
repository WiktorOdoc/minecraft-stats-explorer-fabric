package com.wt.mse.profile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SkinServiceTest {
    private static final String HASH = "0123456789abcdef0123456789abcdef";

    @TempDir
    Path dir;

    private final AtomicLong clock = new AtomicLong(1_000_000L);

    /** A skin whose whole face is {@code faceColor} and whose whole hat area is {@code hatColor} (ARGB). */
    public static byte[] skinPng(int height, int faceColor, int hatColor) {
        BufferedImage image = new BufferedImage(64, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                image.setRGB(8 + x, 8 + y, faceColor);
            }
        }
        for (int y = 0; y < 16; y++) {
            for (int x = 32; x < 64; x++) {
                image.setRGB(x, y, hatColor);
            }
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int pixel(byte[] png, int x, int y) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(8, image.getWidth());
        assertEquals(8, image.getHeight());
        return image.getRGB(x, y);
    }

    @Test
    void headIsTheFaceWithTheHatOnTop() throws Exception {
        assertEquals(0xFFFF0000, pixel(SkinService.renderHead(skinPng(64, 0xFFFF0000, 0)), 3, 3));       // no hat
        assertEquals(0xFF0000FF, pixel(SkinService.renderHead(skinPng(64, 0xFFFF0000, 0xFF0000FF)), 3, 3)); // opaque hat
        int half = pixel(SkinService.renderHead(skinPng(64, 0xFFFF0000, 0x800000FF)), 3, 3);         // see-through hat
        assertEquals(0xFF, half >>> 24);
        assertTrue(((half >> 16) & 0xFF) > 100 && (half & 0xFF) > 100);
        assertEquals(0xFF00FF00, pixel(SkinService.renderHead(skinPng(64, 0x0000FF00, 0)), 3, 3));       // face always opaque
    }

    @Test
    void oldSkinsWithASolidHatAreaShowTheFace() throws Exception {
        // 64x32 skins often fill the hat area with one colour; the game ignores it then.
        assertEquals(0xFFFF0000, pixel(SkinService.renderHead(skinPng(32, 0xFFFF0000, 0xFF000000)), 3, 3));
    }

    @Test
    void bodyIsTheWholeFrontWithSlimArmsAndMirroredOldLimbs() throws Exception {
        BufferedImage skin = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        fill(skin, 8, 8, 8, 8, 0xFFFF0000);    // face: red
        fill(skin, 20, 20, 8, 12, 0xFF00FF00); // body: green
        fill(skin, 44, 20, 4, 12, 0xFF0000FF); // right arm: blue
        fill(skin, 36, 52, 4, 12, 0xFFFFFF00); // left arm: yellow
        fill(skin, 20, 36, 8, 1, 0xFF000000);  // jacket: a black line over the top of the body
        BufferedImage body = image(SkinService.renderBody(png(skin), false));

        assertEquals(16, body.getWidth());
        assertEquals(32, body.getHeight());
        assertEquals(0xFFFF0000, body.getRGB(7, 3));   // head
        assertEquals(0xFF000000, body.getRGB(7, 8));   // body, under the jacket line
        assertEquals(0xFF00FF00, body.getRGB(7, 9));   // body
        assertEquals(0xFF0000FF, body.getRGB(0, 12));  // the right arm, on the viewer's left
        assertEquals(0xFFFFFF00, body.getRGB(15, 12)); // the left arm

        BufferedImage slim = image(SkinService.renderBody(png(skin), true));
        assertEquals(0, slim.getRGB(0, 12) >>> 24);   // 3-pixel arms leave the outer column empty
        assertEquals(0xFF0000FF, slim.getRGB(1, 12));

        BufferedImage legacySkin = new BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB);
        fill(legacySkin, 44, 20, 1, 12, 0xFF0000FF); // the right arm's outer column
        BufferedImage legacy = image(SkinService.renderBody(png(legacySkin), false));
        assertEquals(0xFF0000FF, legacy.getRGB(0, 12));  // right arm, outer column on the left
        assertEquals(0xFF0000FF, legacy.getRGB(15, 12)); // left arm mirrored: outer column on the right
    }

    @Test
    void bodyIsOnlyDrawnForLoadedSkins() throws Exception {
        SkinService skins = new SkinService(dir, hash -> skinPng(64, 0xFFFF0000, 0), 0, clock::get);
        assertNull(skins.body(HASH, false)); // not downloaded
        skins.process(HASH);
        assertNotNull(skins.body(HASH, false));
        assertNotNull(skins.body(HASH, true));
        assertNull(skins.body("../" + HASH, false));
    }

    private static void fill(BufferedImage image, int x, int y, int width, int height, int color) {
        for (int dy = 0; dy < height; dy++) {
            for (int dx = 0; dx < width; dx++) {
                image.setRGB(x + dx, y + dy, color);
            }
        }
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static BufferedImage image(byte[] png) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(png));
    }

    @Test
    void acceptsOnlySkinSizedPngs() throws Exception {
        assertTrue(SkinService.isSkinImage(skinPng(64, 0xFFFF0000, 0)));
        assertTrue(SkinService.isSkinImage(skinPng(32, 0xFFFF0000, 0)));
        assertFalse(SkinService.isSkinImage("<html>".getBytes()));

        ByteArrayOutputStream big = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB), "png", big);
        assertFalse(SkinService.isSkinImage(big.toByteArray()));
    }

    @Test
    void downloadsOnceAndThenUsesTheDiskCache() throws Exception {
        AtomicInteger downloads = new AtomicInteger();
        byte[] skin = skinPng(64, 0xFFFF0000, 0);
        SkinService skins = new SkinService(dir, hash -> { downloads.incrementAndGet(); return skin; }, 0, clock::get);

        assertNull(skins.head(HASH)); // not ready
        assertTrue(skins.process(HASH));
        assertNotNull(skins.head(HASH));
        assertArrayEquals(skin, Files.readAllBytes(dir.resolve(HASH + ".png")));

        // After a restart the file on disk is used.
        SkinService restarted = new SkinService(dir, hash -> { downloads.incrementAndGet(); return skin; }, 0, clock::get);
        assertFalse(restarted.process(HASH));
        assertNotNull(restarted.head(HASH));
        assertEquals(1, downloads.get());
    }

    @Test
    void failedDownloadIsRetriedOnlyAfterABackoff() throws Exception {
        AtomicInteger downloads = new AtomicInteger();
        SkinService skins = new SkinService(dir, hash -> { downloads.incrementAndGet(); throw new IOException("offline"); },
                0, clock::get);

        skins.process(HASH);
        assertNull(skins.head(HASH));
        assertFalse(Files.exists(dir.resolve(HASH + ".png")));

        // Within the backoff, asking again queues nothing (the worker is not running, so process is called by hand).
        skins.request(HASH);
        clock.addAndGet(TimeUnit.MINUTES.toMillis(11));
        skins.process(HASH);
        assertEquals(2, downloads.get());
    }

    @Test
    void ignoresInvalidHashes() {
        SkinService skins = new SkinService(dir, hash -> { throw new AssertionError("must not download " + hash); }, 0, clock::get);
        assertNull(skins.head("../../etc/passwd"));
        assertNull(skins.head("ABCDEF0123456789"));
        assertNull(skins.head(null));
    }

    @Test
    void texturesPropertyIsParsed() {
        String slim = encode("{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + HASH
                + "\",\"metadata\":{\"model\":\"slim\"}}}}");
        assertEquals(new SkinTextures.Skin(HASH, true), SkinTextures.parse(slim).orElseThrow());

        String noSkin = encode("{\"textures\":{}}");
        assertEquals(SkinTextures.Skin.DEFAULT, SkinTextures.parse(noSkin).orElseThrow());

        String foreignHost = encode("{\"textures\":{\"SKIN\":{\"url\":\"http://evil.example/texture/" + HASH + "\"}}}");
        assertTrue(SkinTextures.parse(foreignHost).isEmpty());
        assertTrue(SkinTextures.parse("not base64!").isEmpty());
        assertTrue(SkinTextures.parse(null).isEmpty());
    }

    private static String encode(String json) {
        return Base64.getEncoder().encodeToString(json.getBytes());
    }
}
