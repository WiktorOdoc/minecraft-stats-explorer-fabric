package com.wt.mse.stats;

import com.wt.mse.model.Player;
import com.wt.mse.profile.PlayerKind;
import com.wt.mse.services.DerivedStats;
import com.wt.mse.services.PlayerStatsParser;
import com.wt.mse.services.StatFormattingService;
import com.wt.mse.services.StatPresentationService;
import com.wt.mse.services.StatsFileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StatAdjustmentsTest {
    private static final UUID ALEX = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID STEVE = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final String FLY = "custom:aviate_one_cm";

    @TempDir
    Path dir;

    private StatAdjustments load() {
        StatAdjustments adjustments = new StatAdjustments(dir.resolve("stat-adjustments.json"));
        adjustments.load();
        return adjustments;
    }

    @Test
    void amountsAccumulatePastTheIntLimitAndSurviveARestart() throws Exception {
        StatAdjustments adjustments = load();
        assertEquals(2_000_000_000L, adjustments.add(ALEX, FLY, 2_000_000_000L));
        assertEquals(4_000_000_000L, adjustments.add(ALEX, FLY, 2_000_000_000L));
        assertEquals(Map.of(ALEX, Map.of(FLY, 4_000_000_000L)), load().all());

        assertEquals(0, adjustments.add(ALEX, FLY, -4_000_000_000L));
        assertEquals(Map.of(), load().all());
    }

    @Test
    void cannotTakeAwayMoreThanWasAddedOrAddAbsurdAmounts() throws Exception {
        StatAdjustments adjustments = load();
        adjustments.add(ALEX, FLY, 10);
        assertThrows(IllegalArgumentException.class, () -> adjustments.add(ALEX, FLY, -11));
        assertThrows(IllegalArgumentException.class, () -> adjustments.add(ALEX, FLY, Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> adjustments.add(ALEX, FLY, Long.MIN_VALUE));
        assertEquals(Map.of(ALEX, Map.of(FLY, 10L)), adjustments.all());
    }

    @Test
    void applyingChangesACopyAndAlsoAddsStatsTheFileNoLongerHas() throws Exception {
        StatAdjustments adjustments = load();
        adjustments.add(ALEX, FLY, 2_000_000_000L);
        adjustments.add(ALEX, "custom:jump", 1);
        Player alex = new Player(ALEX);
        alex.put("custom", "minecraft:jump", 5);

        Player adjusted = adjustments.apply(alex);
        assertEquals(6, adjusted.getCategory("custom").getLong("minecraft:jump"));
        assertEquals(2_000_000_000L, adjusted.getCategory("custom").getLong("minecraft:aviate_one_cm"));
        assertEquals(5, alex.getCategory("custom").getLong("minecraft:jump"));
        assertEquals(1, alex.getCategory("custom").size());
        Player steve = new Player(STEVE);
        assertSame(steve, adjustments.apply(steve));
    }

    @Test
    void anUnreadableFileIsLeftAlone() throws Exception {
        Path file = dir.resolve("stat-adjustments.json");
        Files.writeString(file, "{ broken");
        StatAdjustments adjustments = load();
        assertEquals(Map.of(), adjustments.all());
        assertThrows(IOException.class, () -> adjustments.add(ALEX, FLY, 1));
        assertEquals("{ broken", Files.readString(file));
    }

    @Test
    void snapshotsAddTheAmountOnceAndRecordsAndTotalsIncludeIt() throws Exception {
        Path statsDir = Files.createDirectories(dir.resolve("stats"));
        Files.writeString(statsDir.resolve(ALEX + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:aviate_one_cm\":100}}}");
        Files.writeString(statsDir.resolve(STEVE + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:aviate_one_cm\":2000000000}}}");
        StatAdjustments adjustments = load();
        try (StatsRepository repository = new StatsRepository(statsDir,
                background -> CompletableFuture.completedFuture(LiveStatsSource.Capture.EMPTY),
                new StatsFileService(), new PlayerStatsParser(), UnaryOperator.identity(), 60_000, () -> 0L,
                (players, online) -> {}, adjustments::apply, new DerivedStats(java.util.Set.of())::apply)) {
            repository.refreshNow().get(5, TimeUnit.SECONDS);
            adjustments.add(ALEX, FLY, 3_000_000_000L);
            repository.invalidate(); // the snapshot is new enough otherwise

            for (int i = 0; i < 2; i++) { // the second time from the cached file
                StatsRepository.Snapshot snapshot = i == 0 ? repository.requestFresh().get(5, TimeUnit.SECONDS)
                        : repository.refreshNow().get(5, TimeUnit.SECONDS);
                var rows = new StatPresentationService(new StatFormattingService()).generateData("custom",
                        snapshot.players(), uuid -> new StatPresentationService.PlayerInfo(null, PlayerKind.PLAYER, null));
                assertEquals(List.of(3_000_000_100L), rows.stream().map(StatPresentationService.CategoryRow::max).toList());
                assertEquals(5_000_000_100L, rows.getFirst().total());
                assertEquals(ALEX.toString(), rows.getFirst().holder().uuid());
                // The combined distance includes the added amount too.
                assertEquals(List.of(3_000_000_100L, 2_000_000_000L), snapshot.players().stream()
                        .map(player -> player.getCategory(Player.TOTALS).getLong("minecraft:distance"))
                        .sorted(java.util.Comparator.reverseOrder()).toList());
            }
        }
    }
}
