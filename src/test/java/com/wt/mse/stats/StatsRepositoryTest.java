package com.wt.mse.stats;

import com.wt.mse.model.Player;
import com.wt.mse.services.PlayerStatsParser;
import com.wt.mse.services.StatsFileService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatsRepositoryTest {
    private static final UUID OFFLINE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ONLINE = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @TempDir
    Path statsDir;

    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final AtomicInteger captures = new AtomicInteger();
    private volatile LiveStatsSource.Capture live = LiveStatsSource.Capture.EMPTY;
    private volatile boolean failCapture;
    private volatile CompletableFuture<LiveStatsSource.Capture> lag;
    private final List<Collection<UUID>> refreshed = new ArrayList<>();
    private StatsRepository repository;
    private UnaryOperator<com.google.gson.JsonElement> launchUpgrade = UnaryOperator.identity();

    private StatsRepository createRepository() {
        LiveStatsSource source = background -> {
            captures.incrementAndGet();
            if (lag != null) return lag;
            return failCapture ? CompletableFuture.failedFuture(new IllegalStateException("server stopped"))
                    : CompletableFuture.completedFuture(live);
        };
        repository = new StatsRepository(statsDir, source, new StatsFileService(), new PlayerStatsParser(),
                launchUpgrade, 10_000, clock::get, (players, names) -> refreshed.add(players));
        return repository;
    }

    private static Player livePlayer(UUID uuid, int jumps) {
        Player player = new Player(uuid);
        player.put("custom", "minecraft:jump", jumps);
        return player;
    }

    @AfterEach
    void close() {
        if (repository != null) repository.close();
    }

    private void writeStats(UUID uuid, int jumps, long modifiedAt) throws Exception {
        Path file = statsDir.resolve(uuid + ".json");
        Files.writeString(file, "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":" + jumps + "}}}");
        Files.setLastModifiedTime(file, FileTime.fromMillis(modifiedAt));
    }

    private static long jumps(StatsRepository.Snapshot snapshot, UUID uuid) {
        return snapshot.players().stream().filter(p -> p.getUUID().equals(uuid)).findFirst().orElseThrow()
                .getCategory("custom").getOrDefault("minecraft:jump", 0L);
    }

    @Test
    void onlinePlayersUseLiveStatsAndOthersUseTheirFiles() throws Exception {
        writeStats(OFFLINE, 5, 1000);
        writeStats(ONLINE, 1, 1000); // stale file of a player who is online
        Files.writeString(statsDir.resolve("not-a-uuid.json"), "{}");
        live = new LiveStatsSource.Capture(
                Map.of(ONLINE, livePlayer(ONLINE, 99)),
                Map.of(ONLINE, new com.wt.mse.profile.OnlineProfile("Steve", null)));

        StatsRepository.Snapshot snapshot = createRepository().refreshNow().get(5, TimeUnit.SECONDS);

        assertEquals(2, snapshot.players().size());
        assertEquals(5, jumps(snapshot, OFFLINE));
        assertEquals(99, jumps(snapshot, ONLINE));
        assertEquals(java.util.Set.of(ONLINE), snapshot.online());
        assertEquals(1, refreshed.size());
    }

    @Test
    void reusesTheSnapshotWithinTheRefreshInterval() throws Exception {
        writeStats(OFFLINE, 5, 1000);
        StatsRepository repo = createRepository();
        StatsRepository.Snapshot first = repo.refreshNow().get(5, TimeUnit.SECONDS);

        clock.addAndGet(9_000);
        assertSame(first, repo.requestFresh().get(5, TimeUnit.SECONDS));
        assertEquals(1, captures.get());

        clock.addAndGet(2_000);
        repo.requestFresh().get(5, TimeUnit.SECONDS);
        assertEquals(2, captures.get());
    }

    @Test
    void picksUpChangedFilesAndLoggedOutPlayers() throws Exception {
        writeStats(OFFLINE, 5, 1000);
        writeStats(ONLINE, 1, 1000);
        live = new LiveStatsSource.Capture(
                Map.of(ONLINE, livePlayer(ONLINE, 50)), Map.of());
        StatsRepository repo = createRepository();
        repo.refreshNow().get(5, TimeUnit.SECONDS);

        // The online player logs out (the game saves their file), and the other file changes.
        live = LiveStatsSource.Capture.EMPTY;
        writeStats(ONLINE, 51, 2000);
        writeStats(OFFLINE, 6, 2000);
        StatsRepository.Snapshot snapshot = repo.refreshNow().get(5, TimeUnit.SECONDS);

        assertEquals(51, jumps(snapshot, ONLINE));
        assertEquals(6, jumps(snapshot, OFFLINE));
        assertTrue(snapshot.online().isEmpty());
    }

    @Test
    void fallsBackToFilesWhenTheServerThreadCannotBeReached() throws Exception {
        writeStats(ONLINE, 7, 1000);
        failCapture = true;

        StatsRepository.Snapshot snapshot = createRepository().refreshNow().get(5, TimeUnit.SECONDS);

        assertEquals(7, jumps(snapshot, ONLINE));
    }

    @Test
    void onlyTheFirstLoadConvertsOldFiles() throws Exception {
        AtomicInteger conversions = new AtomicInteger();
        launchUpgrade = json -> {
            conversions.incrementAndGet();
            return com.google.gson.JsonParser.parseString("{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":500}}}");
        };
        writeStats(OFFLINE, 5, 1000);
        StatsRepository repo = createRepository();
        assertEquals(500, jumps(repo.refreshNow().get(5, TimeUnit.SECONDS), OFFLINE));
        assertEquals(500, jumps(repo.refreshNow().get(5, TimeUnit.SECONDS), OFFLINE)); // unchanged: stays converted

        writeStats(OFFLINE, 6, 2000); // changed while running: the game wrote it
        assertEquals(6, jumps(repo.refreshNow().get(5, TimeUnit.SECONDS), OFFLINE));
        assertEquals(1, conversions.get());
        assertTrue(Files.readString(statsDir.resolve(OFFLINE + ".json")).contains(":6"));
    }

    @Test
    void aLagSpikeKeepsThePreviousStats() throws Exception {
        writeStats(ONLINE, 1, 1000); // the last save, far behind the live stats
        live = new LiveStatsSource.Capture(Map.of(ONLINE, livePlayer(ONLINE, 999)), Map.of());
        StatsRepository repo = createRepository();
        repo.refreshNow().get(5, TimeUnit.SECONDS);

        lag = new CompletableFuture<>();
        clock.addAndGet(11_000);
        CompletableFuture<StatsRepository.Snapshot> refresh = repo.requestFresh();
        Thread.sleep(5_500); // longer than the capture timeout that used to publish the file's stats
        assertEquals(999, jumps(repo.awaitFresh(50), ONLINE));
        assertEquals(java.util.Set.of(ONLINE), repo.current().online());
        assertEquals(2, captures.get(), "only one task may wait for the lagging server thread");

        lag.complete(new LiveStatsSource.Capture(Map.of(ONLINE, livePlayer(ONLINE, 1200)), Map.of()));
        assertEquals(1200, jumps(refresh.get(5, TimeUnit.SECONDS), ONLINE));
    }

    @Test
    void aFailedCaptureKeepsThePreviousStats() throws Exception {
        writeStats(ONLINE, 1, 1000);
        live = new LiveStatsSource.Capture(Map.of(ONLINE, livePlayer(ONLINE, 999)), Map.of());
        StatsRepository repo = createRepository();
        repo.refreshNow().get(5, TimeUnit.SECONDS);

        failCapture = true;
        clock.addAndGet(11_000);
        assertEquals(999, jumps(repo.awaitFresh(2_000), ONLINE));

        failCapture = false;
        live = new LiveStatsSource.Capture(Map.of(ONLINE, livePlayer(ONLINE, 1200)), Map.of());
        assertEquals(1200, jumps(repo.awaitFresh(2_000), ONLINE));
    }

    @Test
    void missingStatsFolderMeansNoPlayers() throws Exception {
        Files.delete(statsDir);
        StatsRepository.Snapshot snapshot = createRepository().refreshNow().get(5, TimeUnit.SECONDS);
        assertTrue(snapshot.players().isEmpty());
    }

    @Test
    void unchangedFilesAreNotParsedAgain() throws Exception {
        writeStats(OFFLINE, 5, 1000);
        StatsRepository repo = createRepository();
        Player first = repo.refreshNow().get(5, TimeUnit.SECONDS).players().getFirst();
        Player second = repo.refreshNow().get(5, TimeUnit.SECONDS).players().getFirst();
        assertSame(first, second);
    }
}
