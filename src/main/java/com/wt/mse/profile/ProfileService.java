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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

/**
 * Resolves player names and skins. Names come from, in this order:
 * <ol>
 *     <li>the player's current name, if they are online</li>
 *     <li>this mod's cache ({@code config/stats-explorer/cache/profiles.json}, held in memory)</li>
 *     <li>the server's {@code usercache.json}, read once at server start and only for names that are still unknown
 *     (see {@link #addUnconfirmedNames}): it never replaces a name</li>
 *     <li>the Mojang API, from a background thread, at most one request per {@code apiDelayMs}</li>
 * </ol>
 * Only an online player or the API confirms a name. Names not confirmed for {@code recheckMs}, or never, are queued
 * for the API, so renames are picked up. Offline-mode UUIDs (version 3, used by offline servers and many bots)
 * never go to the API, because Mojang cannot know them. If one is still without a name, {@link OfflineNames} is
 * asked once, and the answer is saved, also when there is none.
 *
 * <p>Skins follow the same rules, except that {@code usercache.json} has none: an online player's profile carries
 * their current skin, otherwise it comes from this mod's cache or the API (the same request returns name and skin).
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
    /** Names and skins can be looked up again, so they are saved rarely. */
    private static final long SAVE_INTERVAL_MS = TimeUnit.MINUTES.toMillis(5);
    /** How often to look whether a save is due. Who is a bot cannot be looked up again, so that is saved this soon. */
    private static final long SAVE_CHECK_MS = TimeUnit.SECONDS.toMillis(5);
    private static final long SAVE_RETRY_MS = TimeUnit.MINUTES.toMillis(1);
    /** Version 1 counted names from usercache.json as confirmed, so its names are all checked once more. */
    private static final int CACHE_VERSION = 2;
    /** A name confirmed by a local source is rewritten to the cache file at most this often, to limit disk writes. */
    private static final long LOCAL_CONFIRM_INTERVAL_MS = TimeUnit.HOURS.toMillis(1);

    public enum Status { FOUND, NOT_FOUND }

    /**
     * @param lastChecked  when the name was last confirmed by an online player or the API; 0 if never. For an
     *                     offline-mode UUID without a name: when {@link OfflineNames} found none
     * @param seenAsBot    this UUID joined as a bot (Carpet fake player), or was marked as one with /mse markbot
     * @param seenAsPlayer this UUID joined as a real player, or was marked as one with /mse markplayer. Wins over
     *                     {@code seenAsBot}: practically every player has been spawned as a bot at some point.
     * @param skin         the skin's texture hash (see {@link SkinTextures}), or null for a default skin or while it
     *                     is not known
     * @param slim         the skin is for the slim model
     * @param skinChecked  when the skin was last confirmed by an online player's profile or the API; 0 if never.
     *                     Separate from {@code lastChecked} because not every online profile has a skin.
     * @param ogName       the name the player was known by on the server, set by hand on the web page; null if none.
     *                     Left out of the cache file when null.
     */
    public record CachedProfile(String name, long lastChecked, Status status, boolean seenAsBot, boolean seenAsPlayer,
                                String skin, boolean slim, long skinChecked, String ogName)
    {
        static final CachedProfile EMPTY = new CachedProfile(null, 0, Status.NOT_FOUND, false, false, null, false, 0, null);

        CachedProfile withName(String newName, long checkedAt, Status newStatus)
        {
            return new CachedProfile(newName, checkedAt, newStatus, seenAsBot, seenAsPlayer, skin, slim, skinChecked, ogName);
        }

        CachedProfile withFlags(boolean bot, boolean player)
        {
            return new CachedProfile(name, lastChecked, status, bot, player, skin, slim, skinChecked, ogName);
        }

        CachedProfile withSkin(SkinTextures.Skin newSkin, long checkedAt)
        {
            return new CachedProfile(name, lastChecked, status, seenAsBot, seenAsPlayer, newSkin.hash(), newSkin.slim(),
                    checkedAt, ogName);
        }

        CachedProfile withSkinChecked(long checkedAt)
        {
            return new CachedProfile(name, lastChecked, status, seenAsBot, seenAsPlayer, skin, slim, checkedAt, ogName);
        }

        CachedProfile withOgName(String newOgName)
        {
            return new CachedProfile(name, lastChecked, status, seenAsBot, seenAsPlayer, skin, slim, skinChecked, newOgName);
        }
    }

    private record CacheFile(int version, Map<String, CachedProfile> profiles) {}

    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Path cacheFile;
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
    private volatile boolean saveSoon;
    private long nextSave; // guarded by this
    /** profiles.json could not be read completely, so it is renamed instead of overwritten. */
    private boolean damaged;
    private volatile boolean running;
    private volatile Consumer<String> skinListener = hash -> {};
    private Thread worker;
    private ScheduledExecutorService saver;

    /**
     * @param offlineUuidsAreBots treat players with an offline-mode (version 3) UUID as bots unless they were seen
     *                            joining as real players. Right for online-mode servers, where real players always
     *                            have Mojang (version 4) UUIDs; wrong for offline-mode servers, where everyone has one.
     */
    public ProfileService(Path cacheFile, NicknameService api,
                          long recheckMs, long apiDelayMs, LongSupplier clock, boolean offlineUuidsAreBots)
    {
        this.offlineUuidsAreBots = offlineUuidsAreBots;
        this.cacheFile = cacheFile;
        this.api = api;
        this.recheckMs = recheckMs;
        this.apiDelayMs = apiDelayMs;
        this.clock = clock;
        this.nextSave = clock.getAsLong() + SAVE_INTERVAL_MS;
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

    /** The player's skin texture hash, or null for a default skin or while it is not known. Never blocks. */
    public String getSkin(UUID uuid)
    {
        CachedProfile profile = cache.get(uuid);
        return profile == null ? null : profile.skin();
    }

    /**
     * True if there is no skin to wait for: Mojang answered without one (e.g. a deleted account), or it is a real
     * player whose UUID Mojang cannot know. False while a lookup is still to come, and for bots with made-up names.
     */
    public boolean hasNoSkin(UUID uuid)
    {
        if(getSkin(uuid) != null)
        {
            return false;
        }
        if(!isMojangUuid(uuid))
        {
            return kind(uuid) == PlayerKind.PLAYER;
        }
        CachedProfile profile = cache.get(uuid);
        return profile != null && profile.skinChecked() > 0;
    }

    /** Every skin texture hash in the cache. */
    public Set<String> knownSkins()
    {
        Set<String> skins = new HashSet<>();
        cache.values().forEach(profile -> { if(profile.skin() != null) skins.add(profile.skin()); });
        return skins;
    }

    /** Called with a skin's texture hash whenever one is learned or confirmed, so it can be downloaded early. */
    public void setSkinListener(Consumer<String> listener)
    {
        this.skinListener = listener;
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
        updateFlags(uuid, profile -> profile.withFlags(true, false));
    }

    /** Marks a bot as a real player (e.g. a false positive on an offline-mode UUID). */
    public void markPlayer(UUID uuid)
    {
        recordSeen(uuid, false);
    }

    /** The name the player was known by on the server, set by hand; null if none. */
    public String getOgName(UUID uuid)
    {
        CachedProfile profile = cache.get(uuid);
        return profile == null ? null : profile.ogName();
    }

    /** Longest OG name accepted, in characters. Minecraft names have at most 16; this leaves room for notes. */
    public static final int MAX_OG_NAME = 32;
    public static final String OG_NAME_RULES = "An OG nick can have at most " + MAX_OG_NAME
            + " letters, digits, symbols or spaces";

    /**
     * At most {@link #MAX_OG_NAME} characters once trimmed, and only visible ones and spaces: no line breaks or other
     * control characters, no invisible formatting ones (zero-width spaces, right-to-left overrides that would flip the
     * text around it), no private-use or unassigned ones and no broken surrogate pairs. Empty is allowed: it removes
     * the name.
     */
    public static boolean isValidOgName(String name)
    {
        if(name == null)
        {
            return false;
        }
        String trimmed = name.strip();
        return trimmed.codePointCount(0, trimmed.length()) <= MAX_OG_NAME && name.codePoints().allMatch(c -> switch(Character.getType(c))
        {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
                 Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false;
            default -> true;
        });
    }

    /**
     * Sets the name the player was known by on the server. Null or blank removes it.
     * <p>
     * If the player has no name and {@code ogName} hashes to their offline-mode UUID, it is proven to be their name:
     * it is saved as that, and no OG nick is kept. Returns true in that case.
     *
     * @throws IllegalArgumentException if it breaks {@link #isValidOgName}'s rules
     */
    public boolean setOgName(UUID uuid, String ogName)
    {
        if(ogName != null && !isValidOgName(ogName))
        {
            throw new IllegalArgumentException(OG_NAME_RULES);
        }
        String value = ogName == null || ogName.isBlank() ? null : ogName.strip();
        // Saved soon either way, like a bot mark: it cannot be looked up again.
        if(value != null && getName(uuid) == null && OfflineNames.isNameOf(value, uuid))
        {
            updateFlags(uuid, profile -> profile.withName(value, profile.lastChecked(), Status.FOUND).withOgName(null));
            return true;
        }
        updateFlags(uuid, profile -> profile.withOgName(value));
        return false;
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

    /**
     * Fills in names for players who have none, without confirming them: the API still checks them. Used for
     * usercache.json at server start. A name that is already known is never replaced.
     */
    public void addUnconfirmedNames(Map<UUID, String> names)
    {
        names.forEach(this::addUnconfirmedName);
    }

    private void addUnconfirmedName(UUID uuid, String name)
    {
        if(getName(uuid) == null)
        {
            update(uuid, profile -> profile.name() != null ? profile
                    : profile.withName(name, profile.lastChecked(), Status.FOUND));
            dirty = true;
        }
    }

    /** Called on the server thread whenever someone joins, with whether it is a bot. Their skin is current. */
    public void recordJoin(UUID uuid, OnlineProfile online, boolean bot)
    {
        recordOnline(uuid, online);
        recordSeen(uuid, bot);
    }

    /** Records a current name and skin without saying anything about bot or player (used for Carpet shadows). */
    public void recordOnline(UUID uuid, OnlineProfile online)
    {
        updateFromOnline(uuid, online, clock.getAsLong());
        notifySkin(getSkin(uuid));
    }

    public int pendingLookups()
    {
        return queued.size();
    }

    /**
     * Called after every stats refresh with every player who has stats. Updates names and skins from online players'
     * profiles, passes known skins to the skin listener (which retries failed downloads), and queues an API lookup for
     * players whose name or skin has not been confirmed recently.
     */
    public void track(Collection<UUID> players, Map<UUID, OnlineProfile> online)
    {
        long now = clock.getAsLong();
        for(UUID uuid : players)
        {
            OnlineProfile onlineProfile = online.get(uuid);
            if(onlineProfile != null)
            {
                updateFromOnline(uuid, onlineProfile, now);
            }

            notifySkin(getSkin(uuid));
            CachedProfile existing = cache.get(uuid);
            if(existing != null && now - existing.lastChecked() < recheckMs && now - existing.skinChecked() < recheckMs)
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
        findOfflineNames(players, now); // last, so only for players who got no name any other way
    }

    private void findOfflineNames(Collection<UUID> players, long now)
    {
        Set<UUID> nameless = new HashSet<>();
        for(UUID uuid : players)
        {
            CachedProfile profile = cache.get(uuid);
            if(uuid.version() == 3 && (profile == null || (profile.name() == null && profile.lastChecked() == 0)))
            {
                nameless.add(uuid);
            }
        }
        if(nameless.isEmpty())
        {
            return;
        }

        Map<UUID, String> found = OfflineNames.find(nameless);
        addUnconfirmedNames(found);
        nameless.removeAll(found.keySet());
        nameless.forEach(uuid -> update(uuid, profile -> profile.name() != null ? profile
                : profile.withName(null, now, Status.NOT_FOUND))); // so it is not searched again
        markDirtySaveSoon();
        LOGGER.info("[stats-explorer] Found {} bot names from their UUIDs, {} are too long to find", found.size(), nameless.size());
    }

    /**
     * Queues every given player for an API lookup, however recently their name and skin were checked. Returns how many
     * were queued (offline-mode UUIDs are skipped).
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

    private CachedProfile update(UUID uuid, UnaryOperator<CachedProfile> change)
    {
        return cache.compute(uuid, (key, old) -> change.apply(old == null ? CachedProfile.EMPTY : old));
    }

    private void recordSeen(UUID uuid, boolean bot)
    {
        updateFlags(uuid, profile -> profile.withFlags(bot || profile.seenAsBot(), !bot || profile.seenAsPlayer()));
    }

    private void updateFlags(UUID uuid, UnaryOperator<CachedProfile> change)
    {
        CachedProfile before = cache.get(uuid);
        if(!update(uuid, change).equals(before))
        {
            markDirtySaveSoon();
        }
    }

    private void updateFromOnline(UUID uuid, OnlineProfile online, long now)
    {
        if(online.nameConfirmed())
        {
            recordLocal(uuid, online.name(), SkinTextures.parse(online.textures()).orElse(null), now);
        }
        else
        {
            addUnconfirmedName(uuid, online.name());
        }
    }

    private void markDirtySaveSoon()
    {
        dirty = true;
        saveSoon = true;
    }

    /** @param skin the skin from an online player's profile, or null if this source says nothing about it */
    private void recordLocal(UUID uuid, String name, SkinTextures.Skin skin, long now)
    {
        CachedProfile existing = cache.get(uuid);
        boolean nameChanged = existing == null || existing.status() != Status.FOUND || !name.equals(existing.name())
                || now - existing.lastChecked() >= LOCAL_CONFIRM_INTERVAL_MS;
        boolean skinChanged = skin != null && (existing == null || !Objects.equals(skin.hash(), existing.skin())
                || skin.slim() != existing.slim() || now - existing.skinChecked() >= LOCAL_CONFIRM_INTERVAL_MS);
        if(!nameChanged && !skinChanged)
        {
            return;
        }

        update(uuid, profile ->
        {
            CachedProfile updated = profile.withName(name, now, Status.FOUND);
            return skin == null ? updated : updated.withSkin(skin, now);
        });
        dirty = true;
    }

    private void notifySkin(String hash)
    {
        if(hash != null)
        {
            try
            {
                skinListener.accept(hash);
            }
            catch(RuntimeException e)
            {
                LOGGER.debug("[stats-explorer] Skin listener failed", e);
            }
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

        // Its own thread, so a slow or hanging API request does not hold up saving.
        saver = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("stats-explorer-save").factory());
        saver.scheduleWithFixedDelay(this::saveIfDue, SAVE_CHECK_MS, SAVE_CHECK_MS, TimeUnit.MILLISECONDS);
    }

    public synchronized void stop()
    {
        running = false;
        if(saver != null)
        {
            saver.shutdown(); // not shutdownNow: interrupting a save would break it
            saver = null;
        }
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

    /** Saves if who is a bot changed, or if anything changed and the last save is long enough ago. */
    synchronized void saveIfDue()
    {
        try
        {
            if(dirty && (saveSoon || clock.getAsLong() >= nextSave))
            {
                save();
            }
        }
        catch(RuntimeException e)
        {
            LOGGER.error("[stats-explorer] Saving player profiles failed", e); // an exception would end the timer
        }
    }

    private void runWorker()
    {
        try
        {
            while(running)
            {
                UUID uuid = queue.take();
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
                    update(uuid, profile ->
                    {
                        CachedProfile updated = profile.withName(found.name(), now, Status.FOUND);
                        // An unreadable textures property still counts as checked, so it is not asked again right away.
                        return found.skin() == null ? updated.withSkinChecked(now) : updated.withSkin(found.skin(), now);
                    });
                    retryAfter.remove(uuid);
                    dirty = true;
                    notifySkin(getSkin(uuid));
                }
                case NicknameService.NotFound _ ->
                {
                    // Not a Mojang account (a bot using a made-up name, or a deleted account). The player and their
                    // stats stay; the last known name, if any, is kept as their label.
                    update(uuid, profile -> profile.withName(profile.name(), now, Status.NOT_FOUND).withSkinChecked(now));
                    retryAfter.remove(uuid);
                    dirty = true;
                }
                case NicknameService.Failed failed ->
                {
                    retryAfter.put(uuid, now + RETRY_AFTER_FAILURE_MS);
                    if(failed.rateLimited())
                    {
                        LOGGER.warn("[stats-explorer] Mojang API rate limit hit; pausing name lookups for {} seconds", RATE_LIMIT_PAUSE_MS / 1000);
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
                throw new JsonParseException("it has no profiles in it");
            }
            boolean recheckNames = file.version() < CACHE_VERSION;

            for(Map.Entry<String, CachedProfile> entry : file.profiles().entrySet())
            {
                try
                {
                    CachedProfile profile = entry.getValue();
                    if(profile == null || profile.status() == null)
                    {
                        throw new IllegalArgumentException("incomplete entry");
                    }
                    cache.put(UUID.fromString(entry.getKey()),
                            recheckNames ? profile.withName(profile.name(), 0, profile.status()) : profile);
                }
                catch(IllegalArgumentException e)
                {
                    damaged = true; // skip the entry: it stays in the renamed file
                }
            }
            LOGGER.info("[stats-explorer] Loaded {} cached player profiles", cache.size());
            if(recheckNames)
            {
                markDirtySaveSoon();
                LOGGER.info("[stats-explorer] The profile cache is from an older version: every name will be checked with the Mojang API once");
            }
        }
        catch(IOException | RuntimeException e)
        {
            damaged = true;
            LOGGER.warn("[stats-explorer] Could not read {}, starting with an empty profile cache: {}", cacheFile, e.toString());
        }
        if(damaged)
        {
            LOGGER.warn("[stats-explorer] {} is damaged. It will be renamed rather than overwritten, as it may hold bot marks", cacheFile);
        }
    }

    public synchronized void save()
    {
        dirty = false;
        saveSoon = false;
        nextSave = clock.getAsLong() + SAVE_INTERVAL_MS;
        Map<String, CachedProfile> profiles = new TreeMap<>();
        cache.forEach((uuid, profile) -> profiles.put(uuid.toString(), profile));

        try
        {
            if(damaged && Files.exists(cacheFile))
            {
                Path copy = cacheFile.resolveSibling(cacheFile.getFileName() + ".damaged-" + clock.getAsLong());
                Files.move(cacheFile, copy); // if this fails, nothing is written and it is tried again later
                LOGGER.warn("[stats-explorer] Kept the damaged profile cache as {}", copy);
            }
            damaged = false;
            AtomicFiles.writeString(cacheFile, gson.toJson(new CacheFile(CACHE_VERSION, profiles)), false);
        }
        catch(IOException e)
        {
            dirty = true;
            nextSave = clock.getAsLong() + SAVE_RETRY_MS;
            LOGGER.warn("[stats-explorer] Could not save {}: {}", cacheFile, e.toString());
        }
    }
}
