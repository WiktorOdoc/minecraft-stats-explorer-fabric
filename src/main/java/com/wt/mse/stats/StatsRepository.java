package com.wt.mse.stats;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.wt.mse.model.Player;
import com.wt.mse.services.DerivedStats;
import com.wt.mse.profile.OnlineProfile;
import com.wt.mse.services.PlayerStatsParser;
import com.wt.mse.services.StatsFileService;
import com.wt.mse.services.StatsFileService.StatFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

/**
 * Holds the latest snapshot of every player's stats.
 *
 * <p>A new snapshot is taken only when someone asks for data and the current one is older than the refresh interval,
 * so the mod does no work while nobody has the page open. A refresh copies online players' stats on the server thread
 * (see {@link LiveStatsSource}), then, on this class's own thread, re-reads only the stats files whose size or
 * modification time changed and puts the online players' live stats on top. A player who logs out is saved to disk by
 * the game, so the next refresh picks up their file.
 *
 * <p>Only the first load converts stats files from older game versions. A file that changes later was just written
 * by the running game, so it is current already.
 */
public class StatsRepository implements AutoCloseable
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    public record Snapshot(List<Player> players, Set<UUID> online, long createdAt) {}

    @FunctionalInterface
    public interface RefreshListener
    {
        void onRefreshed(Collection<UUID> players, Map<UUID, OnlineProfile> online);
    }

    private record CachedFile(long size, long lastModified, Player player) {}

    private final Path statsDirectory;
    private final LiveStatsSource liveSource;
    private final StatsFileService fileService;
    private final PlayerStatsParser parser;
    private final long refreshIntervalMs;
    private final LongSupplier clock;
    private final RefreshListener listener;
    private final UnaryOperator<Player> adjustment;
    private final Consumer<Player> derivation;
    private final ExecutorService executor;

    private final Object lock = new Object();
    private volatile Snapshot snapshot;
    /** Something a snapshot is built from changed, so the next request refreshes however new the snapshot is. */
    private volatile boolean outdated;
    private CompletableFuture<Snapshot> inFlight; // guarded by lock
    private Map<UUID, CachedFile> diskCache = new HashMap<>(); // only touched on the executor thread
    private UnaryOperator<JsonElement> launchUpgrade; // only touched on the executor thread; null after the first load

    /**
     * @param launchUpgrade converts old stats files, for the first load only
     * @param adjustment    applied to every player in each new snapshot (see {@link StatAdjustments#apply}); it must
     *                      not change the player it is given
     * @param derivation   sets a player's combined stats (see {@link DerivedStats#apply}); run when their stats are
     *                     read or changed, so offline players are not computed again on every refresh
     */
    public StatsRepository(Path statsDirectory, LiveStatsSource liveSource, StatsFileService fileService,
                           PlayerStatsParser parser, UnaryOperator<JsonElement> launchUpgrade,
                           long refreshIntervalMs, LongSupplier clock, RefreshListener listener)
    {
        this(statsDirectory, liveSource, fileService, parser, launchUpgrade, refreshIntervalMs, clock, listener,
                UnaryOperator.identity(), new DerivedStats(Set.of())::apply);
    }

    public StatsRepository(Path statsDirectory, LiveStatsSource liveSource, StatsFileService fileService,
                           PlayerStatsParser parser, UnaryOperator<JsonElement> launchUpgrade,
                           long refreshIntervalMs, LongSupplier clock, RefreshListener listener,
                           UnaryOperator<Player> adjustment, Consumer<Player> derivation)
    {
        this.adjustment = adjustment;
        this.derivation = derivation;
        this.statsDirectory = statsDirectory;
        this.liveSource = liveSource;
        this.fileService = fileService;
        this.parser = parser;
        this.launchUpgrade = launchUpgrade;
        this.refreshIntervalMs = refreshIntervalMs;
        this.clock = clock;
        this.listener = listener;
        this.executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("stats-explorer-stats").factory());
    }

    /** Makes the next {@link #requestFresh} take a new snapshot. */
    public void invalidate()
    {
        outdated = true;
    }

    /** The latest snapshot, or null before the first load finished. Never blocks. */
    public Snapshot current()
    {
        return snapshot;
    }

    /** The current snapshot if it is recent enough, otherwise a refresh (shared with any refresh already running). */
    public CompletableFuture<Snapshot> requestFresh()
    {
        synchronized(lock)
        {
            Snapshot current = snapshot;
            if(current != null && !outdated && clock.getAsLong() - current.createdAt() < refreshIntervalMs)
            {
                return CompletableFuture.completedFuture(current);
            }
            return refreshLocked();
        }
    }

    /** Refreshes regardless of how old the current snapshot is. */
    public CompletableFuture<Snapshot> refreshNow()
    {
        synchronized(lock)
        {
            return refreshLocked();
        }
    }

    /**
     * Requests fresh data and waits for it up to {@code maxWaitMs}. If the refresh takes longer (for example because
     * the server thread is lagging) it returns the previous snapshot instead, which is null before the first load.
     */
    public Snapshot awaitFresh(long maxWaitMs)
    {
        try
        {
            return requestFresh().get(maxWaitMs, TimeUnit.MILLISECONDS);
        }
        catch(TimeoutException | ExecutionException e)
        {
            return snapshot;
        }
        catch(InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return snapshot;
        }
    }

    private CompletableFuture<Snapshot> refreshLocked()
    {
        if(inFlight != null)
        {
            return inFlight;
        }

        CompletableFuture<LiveStatsSource.Capture> capture;
        try
        {
            capture = liveSource.capture(executor);
        }
        catch(RuntimeException e)
        {
            capture = CompletableFuture.failedFuture(e);
        }

        // No timeout: during a lag spike the one refresh waits, and visitors get the previous snapshot.
        CompletableFuture<Snapshot> refresh = capture
                .exceptionally(error ->
                {
                    if(snapshot != null)
                    {
                        throw new CompletionException(error); // keeps the previous snapshot: the files are older
                    }
                    LOGGER.warn("[stats-explorer] Could not copy online players' stats from the server thread: {}", error.toString());
                    return LiveStatsSource.Capture.EMPTY;
                })
                .thenApplyAsync(this::build, executor);

        // Callers get the future that completes only after the new snapshot is published.
        CompletableFuture<Snapshot> published = refresh.whenComplete((result, error) ->
        {
            synchronized(lock)
            {
                if(result != null)
                {
                    snapshot = result;
                }
                inFlight = null;
            }
            if(error != null)
            {
                LOGGER.error("[stats-explorer] Refreshing player stats failed", error);
            }
        });
        if(!published.isDone())
        {
            inFlight = published;
        }
        return published;
    }

    private Snapshot build(LiveStatsSource.Capture capture)
    {
        outdated = false; // before anything is read: a change from now on needs another refresh
        List<StatFile> files;
        try
        {
            files = fileService.listStatFiles(statsDirectory);
        }
        catch(IOException e)
        {
            throw new UncheckedIOException("Could not list " + statsDirectory, e); // keeps the previous snapshot
        }

        UnaryOperator<JsonElement> upgrade = launchUpgrade != null ? launchUpgrade : UnaryOperator.identity();
        Map<UUID, CachedFile> newCache = new HashMap<>();
        Map<UUID, Player> players = new LinkedHashMap<>();

        for(StatFile file : files)
        {
            CachedFile cached = diskCache.get(file.uuid());
            boolean changed = cached == null || cached.size() != file.size() || cached.lastModified() != file.lastModified();

            // Online players' files are skipped: their live stats replace them below anyway.
            if(changed && !capture.stats().containsKey(file.uuid()))
            {
                Player player = readFile(file, upgrade);
                if(player != null)
                {
                    derivation.accept(player);
                    cached = new CachedFile(file.size(), file.lastModified(), player);
                }
            }

            if(cached != null)
            {
                newCache.put(file.uuid(), cached);
                players.put(file.uuid(), cached.player());
            }
        }

        capture.stats().values().forEach(derivation);
        players.putAll(capture.stats());
        players.replaceAll((uuid, player) ->
        {
            Player adjusted = adjustment.apply(player); // after caching, so nothing is added twice
            if(adjusted != player)
            {
                derivation.accept(adjusted); // so the totals include what was added
            }
            return adjusted;
        });

        diskCache = newCache;
        launchUpgrade = null;

        try
        {
            listener.onRefreshed(List.copyOf(players.keySet()), capture.online());
        }
        catch(RuntimeException e)
        {
            LOGGER.warn("[stats-explorer] Stats refresh listener failed", e);
        }

        return new Snapshot(List.copyOf(players.values()), Set.copyOf(capture.stats().keySet()), clock.getAsLong());
    }

    private Player readFile(StatFile file, UnaryOperator<JsonElement> upgrade)
    {
        try
        {
            Player player = new Player(file.uuid());
            parser.loadFromJson(player, upgrade.apply(JsonParser.parseString(fileService.getJsonString(file.path()))));
            return player;
        }
        catch(IOException | RuntimeException e)
        {
            // Can happen if the game is writing the file right now; the next refresh tries again.
            LOGGER.warn("[stats-explorer] Could not read stats file {}: {}", file.path().getFileName(), e.toString());
            return null;
        }
    }

    @Override
    public void close()
    {
        executor.shutdownNow();
    }
}
