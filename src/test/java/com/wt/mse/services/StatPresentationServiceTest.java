package com.wt.mse.services;

import com.wt.mse.model.Player;
import com.wt.mse.profile.PlayerKind;
import com.wt.mse.services.StatPresentationService.CategoryRow;
import com.wt.mse.services.StatPresentationService.StatView;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class StatPresentationServiceTest {
    private final StatPresentationService service = new StatPresentationService(new StatFormattingService());

    private final UUID alexId = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private final UUID steveId = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private final Map<UUID, String> names = Map.of(alexId, "Alex");
    private final Function<UUID, StatPresentationService.PlayerInfo> info = uuid ->
            new StatPresentationService.PlayerInfo(names.get(uuid), uuid.equals(steveId) ? PlayerKind.BOT : PlayerKind.PLAYER,
                    uuid.equals(alexId) ? "abcdef0123456789" : null);

    @Test
    void playerSummariesCountNonZeroStatsAndPickTheLargestShare() {
        List<StatPresentationService.PlayerSummary> rows = service.getPlayerSummaries(players(), info);
        StatPresentationService.PlayerSummary alex = rows.get(0);
        StatPresentationService.PlayerSummary steve = rows.get(1);

        // Alex: jump 10 of 40 (25%) and play_time, which only Alex has (100%).
        assertEquals(2, alex.stats());
        assertEquals("minecraft:play_time", alex.dominant().key());
        assertEquals("play_time", alex.dominant().stat());
        assertEquals("custom", alex.dominant().category());
        // Steve: deaths is 0, so it neither counts nor can be dominant.
        assertEquals(1, steve.stats());
        assertEquals("minecraft:jump", steve.dominant().key());
        assertEquals(30, steve.dominant().value());
        assertEquals(40, steve.dominant().total());
    }

    @Test
    void anEqualShareGoesToTheHigherValueAndNoStatsMeansNoDominantStat() {
        Player solo = new Player(alexId);
        solo.put("custom", "minecraft:jump", 5);           // 100%
        solo.put("mined", "minecraft:stone", 500);         // 100%, higher value
        Player empty = new Player(steveId);
        empty.put("custom", "minecraft:deaths", 0);

        List<StatPresentationService.PlayerSummary> rows = service.getPlayerSummaries(List.of(solo, empty), info);
        assertEquals("mined", rows.get(0).dominant().category());
        assertEquals("minecraft:stone", rows.get(0).dominant().key());
        assertEquals(0, rows.get(1).stats());
        assertNull(rows.get(1).dominant());
    }

    @Test
    void profileHasPlayTimeRecordsAndNotableStats() {
        List<Player> players = players();
        StatPresentationService.PlayerProfile alex = service.getPlayerProfile(players.get(0), players, info.apply(alexId), 15);

        assertEquals("Alex", alex.name());
        assertEquals(2, alex.stats());
        assertEquals(1, alex.records());                   // play_time; Steve has the jump record
        assertEquals(72000, alex.playTime());
        assertEquals("1 hr, 0 min, 0 sec", alex.playTimeFormatted());
        assertEquals(2, alex.players());
        assertEquals(List.of("minecraft:play_time", "minecraft:jump"),
                alex.notable().stream().map(StatPresentationService.NotableStat::key).toList());
        assertEquals(StatWindowType.TIME, alex.notable().get(0).type());
        assertEquals(1, alex.notable().get(0).rank());
        assertEquals(2, alex.notable().get(1).rank());
    }

    @Test
    void notableStatsEndAtTheFirstOneOutsideTheTopTenPercentAfterTheFirstThree() {
        UUID targetId = UUID.fromString("33333333-3333-4333-8333-333333333333");
        Player target = new Player(targetId);
        target.put("custom", "minecraft:a", 100); // 100%, rank 1
        target.put("custom", "minecraft:b", 50);  // 50%, rank 1 shared
        target.put("custom", "minecraft:c", 40);  // 40%, rank 2: among the first three, so shown anyway
        target.put("custom", "minecraft:d", 30);  // 30%, rank 2: not in the top 10% of 10 players, so the list ends
        target.put("custom", "minecraft:e", 20);  // 18%, rank 1: after the end, so not shown
        List<Player> players = new java.util.ArrayList<>(List.of(target));
        for (int i = 0; i < 9; i++) {
            Player other = new Player(new UUID(0, i));
            other.put("custom", "minecraft:e", 10);
            if (i == 0) {
                other.put("custom", "minecraft:b", 50);
                other.put("custom", "minecraft:c", 60);
                other.put("custom", "minecraft:d", 70);
            }
            players.add(other);
        }

        StatPresentationService.PlayerProfile profile = service.getPlayerProfile(target, players, info.apply(targetId), 10);
        assertEquals(List.of("minecraft:a", "minecraft:b", "minecraft:c"),
                profile.notable().stream().map(StatPresentationService.NotableStat::key).toList());
        assertEquals(3, profile.records()); // a, e, and b shared
    }

    private List<Player> players() {
        Player alex = new Player(alexId);
        alex.put("custom", "minecraft:jump", 10);
        alex.put("custom", "minecraft:play_time", 20 * 3600);
        Player steve = new Player(steveId);
        steve.put("custom", "minecraft:jump", 30);
        steve.put("custom", "minecraft:deaths", 0);
        return List.of(alex, steve);
    }

    @Test
    void categoryRowsHaveRecordHolderAndTotal() {
        List<CategoryRow> rows = service.generateData("custom", players(), info);

        CategoryRow jump = rows.stream().filter(row -> row.key().equals("minecraft:jump")).findFirst().orElseThrow();
        assertEquals("jump", jump.stat());
        assertEquals(30, jump.max());
        assertEquals(40, jump.total());
        assertEquals(steveId.toString(), jump.holder().uuid());
        assertNull(jump.holder().name()); // Steve's name is not known yet
        assertEquals(PlayerKind.BOT, jump.holder().kind());
        assertNull(jump.holder().skin());

        CategoryRow deaths = rows.stream().filter(row -> row.key().equals("minecraft:deaths")).findFirst().orElseThrow();
        assertNull(deaths.holder()); // nobody has more than 0
    }

    @Test
    void aTableNeedsOnlyOnePassOverThePlayers() {
        int[] reads = {0};
        List<Player> players = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Player player = new Player(new UUID(0, i)) {
                @Override
                public it.unimi.dsi.fastutil.objects.Object2IntMap<String> getCategory(String category) {
                    reads[0]++;
                    return super.getCategory(category);
                }
            };
            for (int stat = 0; stat < 50; stat++) player.put("mined", "minecraft:block" + stat, 7);
            players.add(player);
        }

        List<CategoryRow> rows = service.generateData("mined", players, info);

        assertEquals(10, reads[0]);
        assertEquals(rows.stream().map(CategoryRow::key).sorted().toList(), rows.stream().map(CategoryRow::key).toList());
        assertEquals(70, rows.getFirst().total());
        assertEquals(new UUID(0, 0).toString(), rows.getFirst().holder().uuid()); // a tie goes to the first
    }

    @Test
    void timeStatsAreFormattedAndPlayersWithoutTheStatCountAsZero() {
        StatView view = service.getPlayerData("custom", "play_time", players(), info);

        assertEquals(StatWindowType.TIME, view.type());
        assertEquals("minecraft:play_time", view.key());
        assertEquals(20 * 3600, view.total());
        assertEquals("1 hr, 0 min, 0 sec", view.totalFormatted());
        assertEquals(2, view.rows().size());
        assertEquals("Alex", view.rows().get(0).name());
        assertEquals("abcdef0123456789", view.rows().get(0).skin());
        assertNull(view.rows().get(1).skin());
        assertEquals(0, view.rows().get(1).value());
    }
}
