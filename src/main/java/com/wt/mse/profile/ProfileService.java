package com.wt.mse.profile;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.wt.mse.util.AtomicFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Resolves player names, in this order:
 * <ol>
 *     <li>the player's current name, if they are online</li>
 *     <li>the server's own name cache ({@code usercache.json})</li>
 *     <li>this mod's cache ({@code config/stats-explorer/cache/profiles.json}), which also remembers players the
 *     server's cache has dropped (it keeps at most 1000 entries, for one month)</li>
 *     <li>the Mojang API, from a background thread, at most one request per {@code apiDelayMs}</li>
 * </ol>
 * A name counts as checked when it came from any of these. Names not checked for {@code recheckMs} are queued for
 * the API again, so renames are picked up. Offline-mode UUIDs (version 3, used by offline servers and many bots)
 * never go to the API, because Mojang cannot know them.
 *
 * <p>{@link #getName} never blocks: a player whose name is not known yet has a null name until the lookup finishes.
 *
 * <p>It also remembers whether each UUID has joined as a bot (e.g. a Carpet fake player) or as a real player, see
 * {@link #kind}. Bots keep their name and stats even when Mojang does not know them.
 */
public class ProfileService
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    private static final long RETRY_AFTER_FAILURE_MS = TimeUnit.MINUTES.toMillis(10);
    private static final long RATE_LIMIT_PAUSE_MS = TimeUnit.SECONDS.toMillis(60);
    private static final long SAVE_INTERVAL_MS = TimeUnit.SECONDS.toMillis(60);
    /** A name confirmed by a local source is rewritten to the cache file at most this often, to limit disk writes. */
    private static final long LOCAL_CONFIRM_INTERVAL_MS = TimeUnit.HOURS.toMillis(1);

    public enum Status { FOUND, NOT_FOUND }

    /**
     * @param seenAsBot    this UUID joined as a bot (Carpet fake player), or was marked as one with /mse markbot
     * @param seenAsPlayer this UUID joined as a real player, or was marked as one with /mse markplayer. Wins over
     *                     {@code seenAsBot}: practically every player has been spawned as a bot at some point.
     */
    public record CachedProfile(String name, long lastChecked, Status status, boolean seenAsBot, boolean seenAsPlayer)
    {
        CachedProfile withName(String newName, long checkedAt, Status newStatus)
        {
            return new CachedProfile(newName, checkedAt, newStatus, seenAsBot, seenAsPlayer);
        }
    }

    private record CacheFile(int version, Map<String, CachedProfile> profiles) {}

    /** A source of names that needs no network request, such as the server's {@code usercache.json}. */
    @FunctionalInterface
    public interface LocalNameSource
    {
        Optional<String> lookup(UUID uuid);
    }

    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Path cacheFile;
    private final LocalNameSource localNames;
    private final NicknameService api;
    private final long recheckMs;
    private final long apiDelayMs;
    private final LongSupplier clock;
    private final boolean offlineUuidsAreBots;

    private final Map<UUID, CachedProfile> cache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> retryAfter = new ConcurrentHashMap<>();
    private final LinkedBlockingQueue<UUID> queue = new LinkedBlockingQueue<>();
    private final Set<UUID> queued = ConcurrentHashMap.newKeySet();

    private volatile boolean dirty;
    private volatile boolean running;
    private Thread worker;

    /**
     * @param offlineUuidsAreBots treat players with an offline-mode (version 3) UUID as bots unless they were seen
     *                            joining as real players. Right for online-mode servers, where real players always
     *                            have Mojang (version 4) UUIDs; wrong for offline-mode servers, where everyone has one.
     */
    public ProfileService(Path cacheFile, LocalNameSource localNames, NicknameService api,
                          long recheckMs, long apiDelayMs, LongSupplier clock, boolean offlineUuidsAreBots)
    {
        this.offlineUuidsAreBots = offlineUuidsAreBots;
        this.cacheFile = cacheFile;
        this.localNames = localNames;
        this.api = api;
        this.recheckMs = recheckMs;
        this.apiDelayMs = apiDelayMs;
        this.clock = clock;
    }

    /** The player's name, or null if it is not known (yet). Never blocks. */
    public String getName(UUID uuid)
    {
        CachedProfile profile = cache.get(uuid);
        return profile == null ? null : profile.name();
    }

    public CachedProfile getCached(UUID uuid)
    {
        return cache.get(uuid);
    }

    /**
     * Whether this UUID is a real player or a bot:
     * <ol>
     *     <li>joined as a real player (or marked as one): a player, even if it was also spawned as a bot</li>
     *     <li>joined only as a bot (or marked as one): a bot</li>
     *     <li>never seen joining (stats from before the mod was installed): a bot only if it has an offline-mode UUID
     *     and {@code offlineUuidsAreBots} is on, otherwise a player</li>
     * </ol>
     */
    public PlayerKind kind(UUID uuid)
    {
        CachedProfile profile = cache.get(uuid);
        if(profile != null && profile.seenAsPlayer())
        {
            return PlayerKind.PLAYER;
        }
        if(profile != null && profile.seenAsBot())
        {
            return PlayerKind.BOT;
        }
        return offlineUuidsAreBots && uuid.version() == 3 ? PlayerKind.BOT : PlayerKind.PLAYER;
    }

    /**
     * Marks a player as a bot, for bots from before the mod was installed. Clears an earlier "player" mark or join;
     * if they join as a real player later, they become a player again.
     */
    public void markBot(UUID uuid)
    {
        cache.compute(uuid, (key, old) -> old == null
                ? new CachedProfile(null, 0, Status.NOT_FOUND, true, false)
                : new CachedProfile(old.name(), old.lastChecked(), old.status(), true, false));
        dirty = true;
    }

    /** Marks a bot as a real player (e.g. a false positive on an offline-mode UUID). */
    public void markPlayer(UUID uuid)
    {
        cache.compute(uuid, (key, old) -> old == null
                ? new CachedProfile(null, 0, Status.NOT_FOUND, false, true)
                : new CachedProfile(old.name(), old.lastChecked(), old.status(), old.seenAsBot(), true));
        dirty = true;
    }

    /** The UUIDs among {@code candidates} whose known name is {@code name}, ignoring case. */
    public List<UUID> findByName(String name, Collection<UUID> candidates)
    {
        List<UUID> matches = new ArrayList<>();
        for(UUID uuid : candidates)
        {
            if(name.equalsIgnoreCase(getName(uuid)))
            {
                matches.add(uuid);
            }
        }
        return matches;
    }

    /** Called on the server thread whenever someone joins, with whether it is a bot. Their name is current. */
    public void recordJoin(UUID uuid, String name, boolean bot)
    {
        long now = clock.getAsLong();
        cache.compute(uuid, (key, old) -> new CachedProfile(name, now, Status.FOUND,
                bot || (old != null && old.seenAsBot()),
                !bot || (old != null && old.seenAsPlayer())));
        dirty = true;
    }

    /** Records a current name without saying anything about bot or player (used for Carpet shadows). */
    public void recordName(UUID uuid, String name)
    {
        recordLocalName(uuid, name, clock.getAsLong());
    }

    public int pendingLookups()
    {
        return queued.size();
    }

    /**
     * Called after every stats refresh with every player who has stats. Updates names from the local sources and
     * queues an API lookup for players whose name has not been checked by anything recently.
     */
    public void track(Collection<UUID> players, Map<UUID, String> onlineNames)
    {
        long now = clock.getAsLong();
        for(UUID uuid : players)
        {
            String localName = onlineNames.get(uuid);
            if(localName == null)
            {
                localName = lookupLocal(uuid);
            }
            if(localName != null)
            {
                recordLocalName(uuid, localName, now);
                continue;
            }

            CachedProfile existing = cache.get(uuid);
            if(existing != null && now - existing.lastChecked() < recheckMs)
            {
                continue;
            }
            if(!isMojangUuid(uuid))
            {
                continue;
            }
            Long retryAt = retryAfter.get(uuid);
            if(retryAt != null && retryAt > now)
            {
                continue;
            }
            enqueue(uuid);
        }
    }

    /**
     * Queues every given player for an API lookup, however recently their name was checked. Returns how many were
     * queued (offline-mode UUIDs are skipped).
     */
    public int forceRefresh(Collection<UUID> players)
    {
        int count = 0;
        for(UUID uuid : players)
        {
            if(isMojangUuid(uuid))
            {
                retryAfter.remove(uuid);
                enqueue(uuid);
                count++;
            }
        }
        return count;
    }

    public static boolean isMojangUuid(UUID uuid)
    {
        return uuid.version() == 4;
    }

    private String lookupLocal(UUID uuid)
    {
        try
        {
            return localNames.lookup(uuid).orElse(null);
        }
        catch(RuntimeException e)
        {
            LOGGER.debug("Local name lookup for {} failed", uuid, e);
            return null;
        }
    }

    private void recordLocalName(UUID uuid, String name, long now)
    {
        CachedProfile existing = cache.get(uuid);
        if(existing == null || existing.status() != Status.FOUND || !name.equals(existing.name())
                || now - existing.lastChecked() >= LOCAL_CONFIRM_INTERVAL_MS)
        {
            cache.compute(uuid, (key, old) -> old == null
                    ? new CachedProfile(name, now, Status.FOUND, false, false)
                    : old.withName(name, now, Status.FOUND));
            dirty = true;
        }
    }

    private void enqueue(UUID uuid)
    {
        if(queued.add(uuid))
        {
            queue.add(uuid);
        }
    }

    // ---- background API worker ----

    public synchronized void start()
    {
        if(running)
        {
            return;
        }
        running = true;
        worker = new Thread(this::runWorker, "stats-explorer-profiles");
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
        if(dirty)
        {
            save();
        }
    }

    private void runWorker()
    {
        long nextSave = clock.getAsLong() + SAVE_INTERVAL_MS;
        try
        {
            while(running)
            {
                UUID uuid = queue.poll(5, TimeUnit.SECONDS);

                if(dirty && clock.getAsLong() >= nextSave)
                {
                    save();
                    nextSave = clock.getAsLong() + SAVE_INTERVAL_MS;
                }
                if(uuid == null)
                {
                    continue;
                }

                boolean rateLimited = processLookup(uuid);
                Thread.sleep(rateLimited ? RATE_LIMIT_PAUSE_MS : apiDelayMs);
            }
        }
        catch(InterruptedException e)
        {
            // stopping
        }
    }

    /** Runs one API lookup and stores the result. Returns true if the API said to slow down. */
    boolean processLookup(UUID uuid)
    {
        try
        {
            NicknameService.Result result = api.lookup(uuid);
            long now = clock.getAsLong();

            switch(result)
            {
                case NicknameService.Found found ->
                {
                    cache.compute(uuid, (key, old) -> old == null
                            ? new CachedProfile(found.name(), now, Status.FOUND, false, false)
                            : old.withName(found.name(), now, Status.FOUND));
                    retryAfter.remove(uuid);
                    dirty = true;
                }
                case NicknameService.NotFound _ ->
                {
                    // Not a Mojang account (a bot using a made-up name, or a deleted account). The player and their
                    // stats stay; the last known name, if any, is kept as their label.
                    cache.compute(uuid, (key, old) -> old == null
                            ? new CachedProfile(null, now, Status.NOT_FOUND, false, false)
                            : old.withName(old.name(), now, Status.NOT_FOUND));
                    retryAfter.remove(uuid);
                    dirty = true;
                }
                case NicknameService.Failed failed ->
                {
                    retryAfter.put(uuid, now + RETRY_AFTER_FAILURE_MS);
                    if(failed.rateLimited())
                    {
                        LOGGER.warn("Mojang API rate limit hit; pausing name lookups for {} seconds", RATE_LIMIT_PAUSE_MS / 1000);
                        return true;
                    }
                }
            }
            return false;
        }
        finally
        {
            queued.remove(uuid); // only now, so the player is not queued twice while the request runs
        }
    }

    // ---- cache file ----

    public void load()
    {
        if(!Files.isRegularFile(cacheFile))
        {
            return;
        }

        try
        {
            CacheFile file = gson.fromJson(Files.readString(cacheFile, StandardCharsets.UTF_8), CacheFile.class);
            if(file == null || file.profiles() == null)
            {
                return;
            }

            for(Map.Entry<String, CachedProfile> entry : file.profiles().entrySet())
            {
                try
                {
                    CachedProfile profile = entry.getValue();
                    if(profile != null && profile.status() != null)
                    {
                        cache.put(UUID.fromString(entry.getKey()), profile);
                    }
                }
                catch(IllegalArgumentException e)
                {
                    // skip an entry with a broken UUID
                }
            }
            LOGGER.info("Loaded {} cached player names", cache.size());
        }
        catch(IOException | JsonParseException e)
        {
            LOGGER.warn("Could not read {}, starting with an empty name cache: {}", cacheFile, e.toString());
        }
    }

    public synchronized void save()
    {
        dirty = false;
        Map<String, CachedProfile> profiles = new TreeMap<>();
        cache.forEach((uuid, profile) -> profiles.put(uuid.toString(), profile));

        try
        {
            AtomicFiles.writeString(cacheFile, gson.toJson(new CacheFile(1, profiles)), false);
        }
        catch(IOException e)
        {
            dirty = true;
            LOGGER.warn("Could not save {}: {}", cacheFile, e.toString());
        }
    }
}
