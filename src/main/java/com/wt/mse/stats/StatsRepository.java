package com.wt.mse.stats;

import com.google.gson.JsonElement;
import com.wt.mse.model.Player;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/**
 * Holds the latest snapshot of every player's stats.
 *
 * <p>A new snapshot is taken only when someone asks for data and the current one is older than the refresh interval,
 * so the mod does no work while nobody has the page open. A refresh copies online players' stats on the server thread
 * (see {@link LiveStatsSource}), then, on this class's own thread, re-reads only the stats files whose size or
 * modification time changed and puts the online players' live stats on top. A player who logs out is saved to disk by
 * the game, so the next refresh picks up their file.
 */
public class StatsRepository implements AutoCloseable
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");
    private static final long CAPTURE_TIMEOUT_MS = 5_000;

    public record Snapshot(List<Player> players, Set<UUID> online, long createdAt) {}

    @FunctionalInterface
    public interface RefreshListener
    {
        void onRefreshed(Collection<UUID> players, Map<UUID, String> onlineNames);
    }

    private record CachedFile(long size, long lastModified, Player player) {}

    private final Path statsDirectory;
    private final LiveStatsSource liveSource;
    private final StatsFileService fileService;
    private final PlayerStatsParser parser;
    private final long refreshIntervalMs;
    private final LongSupplier clock;
    private final RefreshListener listener;
    private final ExecutorService executor;

    private final Object lock = new Object();
    private volatile Snapshot snapshot;
    private CompletableFuture<Snapshot> inFlight; // guarded by lock
    private Map<UUID, CachedFile> diskCache = new HashMap<>(); // only touched on the executor thread

    public StatsRepository(Path statsDirectory, LiveStatsSource liveSource, StatsFileService fileService,
                           PlayerStatsParser parser, long refreshIntervalMs, LongSupplier clock, RefreshListener listener)
    {
        this.statsDirectory = statsDirectory;
        this.liveSource = liveSource;
        this.fileService = fileService;
        this.parser = parser;
        this.refreshIntervalMs = refreshIntervalMs;
        this.clock = clock;
        this.listener = listener;
        this.executor = Executors.newSingleThreadExecutor(runnable ->
        {
            Thread thread = new Thread(runnable, "stats-explorer-stats");
            thread.setDaemon(true);
            return thread;
        });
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
            if(current != null && clock.getAsLong() - current.createdAt() < refreshIntervalMs)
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
            capture = liveSource.capture();
        }
        catch(RuntimeException e)
        {
            capture = CompletableFuture.failedFuture(e);
        }

        CompletableFuture<Snapshot> refresh = capture
                .orTimeout(CAPTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .exceptionally(error ->
                {
                    // Online players then show the stats from their last save instead of live ones.
                    LOGGER.warn("Could not copy online players' stats from the server thread: {}", error.toString());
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
                LOGGER.error("Refreshing player stats failed", error);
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
        List<StatFile> files;
        try
        {
            files = fileService.listStatFiles(statsDirectory);
        }
        catch(IOException e)
        {
            throw new UncheckedIOException("Could not list " + statsDirectory, e); // keeps the previous snapshot
        }

        Map<UUID, CachedFile> newCache = new HashMap<>();
        Map<UUID, Player> players = new LinkedHashMap<>();

        for(StatFile file : files)
        {
            CachedFile cached = diskCache.get(file.uuid());
            boolean changed = cached == null || cached.size() != file.size() || cached.lastModified() != file.lastModified();

            // Online players' files are skipped: their live stats replace them below anyway.
            if(changed && !capture.stats().containsKey(file.uuid()))
            {
                Player player = readFile(file);
                if(player != null)
                {
                    cached = new CachedFile(file.size(), file.lastModified(), player);
                }
            }

            if(cached != null)
            {
                newCache.put(file.uuid(), cached);
                players.put(file.uuid(), cached.player());
            }
        }

        for(Map.Entry<UUID, JsonElement> live : capture.stats().entrySet())
        {
            Player player = new Player(live.getKey());
            parser.loadFromJson(player, live.getValue());
            players.put(live.getKey(), player);
        }

        diskCache = newCache;

        try
        {
            listener.onRefreshed(List.copyOf(players.keySet()), capture.onlineNames());
        }
        catch(RuntimeException e)
        {
            LOGGER.warn("Stats refresh listener failed", e);
        }

        return new Snapshot(List.copyOf(players.values()), Set.copyOf(capture.stats().keySet()), clock.getAsLong());
    }

    private Player readFile(StatFile file)
    {
        try
        {
            Player player = new Player(file.uuid());
            parser.loadFromJson(player, fileService.getJsonString(file.path()));
            return player;
        }
        catch(IOException | RuntimeException e)
        {
            // Can happen if the game is writing the file right now; the next refresh tries again.
            LOGGER.warn("Could not read stats file {}: {}", file.path().getFileName(), e.toString());
            return null;
        }
    }

    @Override
    public void close()
    {
        executor.shutdownNow();
    }
}
