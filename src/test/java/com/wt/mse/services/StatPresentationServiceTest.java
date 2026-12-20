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
    void playerSummariesCountASharedRecordForEveryHolderAsTheProfileDoes() {
        Player alex = new Player(alexId);
        alex.put("custom", "minecraft:jump", 30);          // shared record
        alex.put("mined", "minecraft:stone", 5);           // record
        alex.put("custom", "minecraft:deaths", 0);         // 0 is never a record
        Player steve = new Player(steveId);
        steve.put("custom", "minecraft:jump", 30);         // shared record
        steve.put("mined", "minecraft:stone", 4);
        steve.put("custom", "minecraft:deaths", 0);
        List<Player> players = List.of(alex, steve);

        List<StatPresentationService.PlayerSummary> rows = service.getPlayerSummaries(players, info);
        assertEquals(2, rows.get(0).records());
        assertEquals(1, rows.get(1).records());
        for (int i = 0; i < players.size(); i++) {
            Player player = players.get(i);
            assertEquals(rows.get(i).records(), service.getPlayerProfile(player, players, uuid -> false,
                    info.apply(player.getUUID()), 15, null).records());
        }
    }

    @Test
    void profileHasPlayTimeRecordsAndNotableStats() {
        List<Player> players = players();
        StatPresentationService.PlayerProfile alex = service.getPlayerProfile(players.get(0), players, steveId::equals, info.apply(alexId), 15, null);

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

        StatPresentationService.PlayerProfile profile = service.getPlayerProfile(target, players, uuid -> false, info.apply(targetId), 10, null);
        assertEquals(List.of("minecraft:a", "minecraft:b", "minecraft:c"),
                profile.notable().stream().map(StatPresentationService.NotableStat::key).toList());
        assertEquals(3, profile.records()); // a, e, and b shared
    }

    @Test
    void botsWithoutAStatDoNotWidenItsTopTenPercent() {
        UUID targetId = UUID.fromString("33333333-3333-4333-8333-333333333333");
        Player target = new Player(targetId);
        target.put("custom", "minecraft:a", 100);
        target.put("custom", "minecraft:b", 100);
        target.put("custom", "minecraft:c", 100);
        target.put("custom", "minecraft:d", 10); // rank 2: in the top 10% only if the 20 bots counted
        List<Player> players = new java.util.ArrayList<>(List.of(target));
        Player rival = new Player(new UUID(1, 0)); // a real player
        rival.put("custom", "minecraft:d", 20);
        players.add(rival);
        java.util.Set<UUID> bots = new java.util.HashSet<>();
        for (int i = 0; i < 20; i++) {
            Player bot = new Player(new UUID(0, i));
            bot.put("custom", "minecraft:jump", 1); // has stats, but not d
            players.add(bot);
            bots.add(bot.getUUID());
        }

        StatPresentationService.PlayerProfile asBots = service.getPlayerProfile(target, players, bots::contains, info.apply(targetId), 15, null);
        assertEquals(3, asBots.notable().size()); // d is rank 2 of 2: not in the top 1
        StatPresentationService.PlayerProfile asPlayers = service.getPlayerProfile(target, players, uuid -> false, info.apply(targetId), 15, null);
        assertEquals(4, asPlayers.notable().size()); // rank 2 of 22 is in the top 3
    }

    @Test
    void notableStatsCanBeOfOneCategory() {
        UUID targetId = UUID.fromString("33333333-3333-4333-8333-333333333333");
        Player target = new Player(targetId);
        target.put("custom", "minecraft:jump", 100);  // 100%, but not mined
        target.put("mined", "minecraft:stone", 50);   // 50%
        target.put("mined", "minecraft:dirt", 10);    // 10%
        target.put("mined", "minecraft:sand", 5);     // 5%, rank 2 of 2: the first three always show
        target.put("mined", "minecraft:gravel", 1);   // 1%, rank 2 of 2: not in the top 10%, so the list ends
        Player other = new Player(new UUID(0, 1));
        other.put("mined", "minecraft:stone", 50);
        other.put("mined", "minecraft:dirt", 90);
        other.put("mined", "minecraft:sand", 95);
        other.put("mined", "minecraft:gravel", 99);
        List<Player> players = List.of(target, other);

        StatPresentationService.PlayerProfile mined = service.getPlayerProfile(target, players, uuid -> false, info.apply(targetId), 15, "mined");
        assertEquals(List.of("minecraft:stone", "minecraft:dirt", "minecraft:sand"),
                mined.notable().stream().map(StatPresentationService.NotableStat::key).toList());
        assertEquals(2, mined.records()); // records and the rest of the profile stay for all categories
        StatPresentationService.PlayerProfile all = service.getPlayerProfile(target, players, uuid -> false, info.apply(targetId), 15, null);
        assertEquals("minecraft:jump", all.notable().get(0).key());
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
                public it.unimi.dsi.fastutil.objects.Object2LongMap<String> getCategory(String category) {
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
