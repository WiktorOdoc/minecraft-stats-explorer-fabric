package com.wt.mse.profile;

import com.wt.mse.util.AtomicFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Downloads skins from Mojang's texture server, keeps them in {@code cache/skins/<hash>.png}, and cuts out the head
 * (face plus hat layer) that the page shows next to each name.
 *
 * <p>Skins are addressed by their texture hash, so a file never changes: once on disk, it is never downloaded again.
 * Everything runs on one background thread. {@link #head} only reads memory, as web requests call it: downloads are
 * started by {@link #request} alone, for skins learned from joins, the profile cache or the Mojang API, and for
 * {@link #CLASSIC_STEVE}.
 */
public class SkinService
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    /**
     * The beardless Steve of 1.0 to 1.19.2, shown for players who have no skin. Downloaded like any other skin,
     * because Mojang's textures must not be shipped with the mod.
     */
    public static final String CLASSIC_STEVE = "1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b";

    private static final int MAX_SKIN_BYTES = 256 * 1024;
    private static final long RETRY_AFTER_FAILURE_MS = TimeUnit.MINUTES.toMillis(10);

    /** Gets a skin's PNG bytes by its texture hash. Blocking. */
    @FunctionalInterface
    public interface SkinDownloader
    {
        byte[] download(String hash) throws IOException, InterruptedException;
    }

    private final Path skinDirectory;
    private final SkinDownloader downloader;
    private final long downloadDelayMs;
    private final LongSupplier clock;

    private final Map<String, byte[]> heads = new ConcurrentHashMap<>();
    private final Map<String, Long> retryAfter = new ConcurrentHashMap<>();
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
    private final Set<String> queued = ConcurrentHashMap.newKeySet();

    private volatile boolean running;
    private volatile boolean broken;
    private Thread worker;

    public SkinService(Path skinDirectory, SkinDownloader downloader, long downloadDelayMs, LongSupplier clock)
    {
        this.skinDirectory = skinDirectory;
        this.downloader = downloader;
        this.downloadDelayMs = downloadDelayMs;
        this.clock = clock;
    }

    /** Downloads from {@code https://textures.minecraft.net/texture/<hash>}. */
    public static SkinDownloader mojangDownloader()
    {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return hash ->
        {
            HttpRequest request = HttpRequest.newBuilder(URI.create(SkinTextures.TEXTURE_URL + hash))
                    .GET()
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try(InputStream body = response.body())
            {
                if(response.statusCode() != 200)
                {
                    throw new IOException("HTTP " + response.statusCode());
                }
                byte[] bytes = body.readNBytes(MAX_SKIN_BYTES + 1);
                if(bytes.length > MAX_SKIN_BYTES)
                {
                    throw new IOException("Skin file too large");
                }
                return bytes;
            }
        };
    }

    /**
     * The head image (8×8 PNG) for a skin, or null if it is not loaded. Never starts a download: the hash can be
     * anything a visitor typed into the URL.
     */
    public byte[] head(String hash)
    {
        return hash == null ? null : heads.get(hash);
    }

    /** Fetches a skin's head in the background if it is not ready yet. */
    public void request(String hash)
    {
        if(broken || !SkinTextures.isValidHash(hash) || heads.containsKey(hash))
        {
            return;
        }
        Long retryAt = retryAfter.get(hash);
        if(retryAt != null && retryAt > clock.getAsLong())
        {
            return;
        }
        if(queued.add(hash))
        {
            queue.add(hash);
        }
    }

    // ---- background worker ----

    public synchronized void start()
    {
        if(running)
        {
            return;
        }
        running = true;
        worker = new Thread(this::runWorker, "stats-explorer-skins");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop()
    {
        running = false;
        if(worker != null)
        {
            worker.interrupt();
            try
            {
                worker.join(3_000);
            }
            catch(InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            worker = null;
        }
    }

    private void runWorker()
    {
        try
        {
            while(running)
            {
                String hash = queue.take();
                boolean downloaded = process(hash);
                if(downloaded)
                {
                    Thread.sleep(downloadDelayMs); // be gentle with the texture server; disk reads need no pause
                }
            }
        }
        catch(InterruptedException e)
        {
            // stopping
        }
    }

    /** Loads or downloads one skin and stores its head. Returns true if it went to the network. */
    boolean process(String hash) throws InterruptedException
    {
        Path file = skinDirectory.resolve(hash + ".png");
        boolean downloaded = false;
        try
        {
            byte[] skin = Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
            if(skin == null || !isSkinImage(skin)) // missing, or damaged: download it (again)
            {
                downloaded = true;
                skin = downloader.download(hash);
                if(!isSkinImage(skin))
                {
                    throw new IOException("not a 64x64 or 64x32 PNG");
                }
                AtomicFiles.writeBytes(file, skin);
            }
            heads.put(hash, renderHead(skin));
            retryAfter.remove(hash);
        }
        catch(IOException | RuntimeException e)
        {
            retryAfter.put(hash, clock.getAsLong() + RETRY_AFTER_FAILURE_MS);
            LOGGER.debug("[stats-explorer] Could not get skin {}: {}", hash, e.toString());
        }
        catch(LinkageError e)
        {
            // A Java runtime without the java.desktop module (image support): the page shows no heads.
            broken = true;
            queue.clear();
            LOGGER.warn("[stats-explorer] Player heads are off: this Java runtime cannot process images ({})", e.toString());
        }
        finally
        {
            queued.remove(hash);
        }
        return downloaded;
    }

    /** Checks the size from the PNG header before decoding, so a huge image cannot use up memory. */
    static boolean isSkinImage(byte[] png) throws IOException
    {
        try(ImageInputStream input = memoryStream(png))
        {
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("png");
            if(!readers.hasNext())
            {
                return false;
            }
            ImageReader reader = readers.next();
            try
            {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                return width == 64 && (height == 64 || height == 32);
            }
            catch(IOException e)
            {
                return false;
            }
            finally
            {
                reader.dispose();
            }
        }
    }

    /**
     * Cuts out the head as the game draws it from the front: the face (8×8 at 8,8), always opaque, with the hat
     * layer (8×8 at 40,8) on top. Old 64×32 skins often fill the hat area with a solid colour, which the game ignores
     * when it is fully opaque; so does this.
     */
    static byte[] renderHead(byte[] skinPng) throws IOException
    {
        BufferedImage skin = ImageIO.read(memoryStream(skinPng));
        if(skin == null)
        {
            throw new IOException("unreadable PNG");
        }
        boolean legacy = skin.getHeight() == 32;
        boolean drawHat = !legacy || !isFullyOpaque(skin, 32, 0, 32, 16);

        BufferedImage head = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for(int y = 0; y < 8; y++)
        {
            for(int x = 0; x < 8; x++)
            {
                int face = skin.getRGB(8 + x, 8 + y) | 0xFF000000;
                int pixel = drawHat ? blend(face, skin.getRGB(40 + x, 8 + y)) : face;
                head.setRGB(x, y, pixel);
            }
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        try(ImageOutputStream output = new MemoryCacheImageOutputStream(out))
        {
            ImageIO.write(head, "png", output);
        }
        return out.toByteArray();
    }

    /**
     * The whole skin seen from the front (16×32 PNG), for skins whose head is loaded; null otherwise. Drawn from the
     * skin file on every call and not kept, to save memory: browsers keep the image themselves. Like {@link #head},
     * it never starts a download.
     *
     * @param slim draw 3-pixel arms (the slim model) instead of 4-pixel ones
     */
    public byte[] body(String hash, boolean slim)
    {
        if(hash == null || !heads.containsKey(hash)) // also rejects anything that is not a valid, downloaded hash
        {
            return null;
        }
        try
        {
            return renderBody(Files.readAllBytes(skinDirectory.resolve(hash + ".png")), slim);
        }
        catch(IOException | RuntimeException | LinkageError e)
        {
            LOGGER.debug("[stats-explorer] Could not draw the body of skin {}: {}", hash, e.toString());
            return null;
        }
    }

    /**
     * Draws the front of the head, body, arms and legs as the game shows them, each with its outer layer on top.
     * Old 64×32 skins have no separate left limbs or outer layers (besides the hat): their left arm and leg are the
     * right ones mirrored. The player's right side is on the viewer's left.
     */
    static byte[] renderBody(byte[] skinPng, boolean slim) throws IOException
    {
        BufferedImage skin = ImageIO.read(memoryStream(skinPng));
        if(skin == null)
        {
            throw new IOException("unreadable PNG");
        }
        boolean legacy = skin.getHeight() == 32;
        int arm = slim ? 3 : 4;

        BufferedImage body = new BufferedImage(16, 32, BufferedImage.TYPE_INT_ARGB);
        // Each part: front face x, y, width, height; outer layer x, y; where it goes x, y; mirrored; outer layer drawn
        drawPart(skin, body, 8, 8, 8, 8, 40, 8, 4, 0, false, !legacy || !isFullyOpaque(skin, 32, 0, 32, 16)); // head, hat
        drawPart(skin, body, 20, 20, 8, 12, 20, 36, 4, 8, false, !legacy);                                       // body
        drawPart(skin, body, 44, 20, arm, 12, 44, 36, 4 - arm, 8, false, !legacy);                               // right arm
        drawPart(skin, body, 4, 20, 4, 12, 4, 36, 4, 20, false, !legacy);                                        // right leg
        if(legacy)
        {
            drawPart(skin, body, 44, 20, arm, 12, -1, -1, 12, 8, true, false);                                   // left arm
            drawPart(skin, body, 4, 20, 4, 12, -1, -1, 8, 20, true, false);                                      // left leg
        }
        else
        {
            drawPart(skin, body, 36, 52, arm, 12, 52, 52, 12, 8, false, true);                                   // left arm
            drawPart(skin, body, 20, 52, 4, 12, 4, 52, 8, 20, false, true);                                      // left leg
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        try(ImageOutputStream output = new MemoryCacheImageOutputStream(out))
        {
            ImageIO.write(body, "png", output);
        }
        return out.toByteArray();
    }

    /** Copies one part's front face, always opaque like the game draws it, with its outer layer blended on top. */
    private static void drawPart(BufferedImage skin, BufferedImage target, int x, int y, int width, int height,
                                 int overlayX, int overlayY, int targetX, int targetY, boolean mirrored, boolean overlay)
    {
        for(int dy = 0; dy < height; dy++)
        {
            for(int dx = 0; dx < width; dx++)
            {
                int sx = mirrored ? width - 1 - dx : dx;
                int pixel = skin.getRGB(x + sx, y + dy) | 0xFF000000;
                if(overlay)
                {
                    pixel = blend(pixel, skin.getRGB(overlayX + sx, overlayY + dy));
                }
                target.setRGB(targetX + dx, targetY + dy, pixel);
            }
        }
    }

    /** ImageIO would otherwise buffer streams in temporary files on disk. */
    private static ImageInputStream memoryStream(byte[] data)
    {
        return new MemoryCacheImageInputStream(new ByteArrayInputStream(data));
    }

    private static boolean isFullyOpaque(BufferedImage image, int x0, int y0, int width, int height)
    {
        for(int y = y0; y < y0 + height; y++)
        {
            for(int x = x0; x < x0 + width; x++)
            {
                if((image.getRGB(x, y) >>> 24) < 128)
                {
                    return false;
                }
            }
        }
        return true;
    }

    /** {@code top} drawn over the opaque {@code bottom} with its alpha. */
    private static int blend(int bottom, int top)
    {
        int alpha = top >>> 24;
        if(alpha == 0)
        {
            return bottom;
        }
        if(alpha == 255)
        {
            return top;
        }
        int r = mix((bottom >> 16) & 0xFF, (top >> 16) & 0xFF, alpha);
        int g = mix((bottom >> 8) & 0xFF, (top >> 8) & 0xFF, alpha);
        int b = mix(bottom & 0xFF, top & 0xFF, alpha);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int mix(int bottom, int top, int alpha)
    {
        return (top * alpha + bottom * (255 - alpha)) / 255;
    }
}
