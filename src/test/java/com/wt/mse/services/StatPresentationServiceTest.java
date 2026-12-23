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
    void profileHasPlayTimeRecordsAndProfileStats() {
        List<Player> players = players();
        StatPresentationService.PlayerProfile alex = service.getPlayerProfile(players.get(0), players, steveId::equals, info.apply(alexId), 15, null);

        assertEquals("Alex", alex.name());
        assertEquals(2, alex.stats());
        assertEquals(1, alex.records());                   // play_time; Steve has the jump record
        assertEquals(72000, alex.playTime());
        assertEquals("1 hr, 0 min, 0 sec", alex.playTimeFormatted());
        assertEquals(2, alex.players());
        // jump is rank 2 of 2, outside the top 10%, so only the first stat is listed.
        assertEquals(List.of("minecraft:play_time"),
                alex.rows().stream().map(StatPresentationService.ProfileStat::key).toList());
        assertEquals(StatWindowType.TIME, alex.rows().get(0).type());
        assertEquals(1, alex.rows().get(0).rank());

        // The first stat is listed whatever the rank in it.
        StatPresentationService.PlayerProfile steve = service.getPlayerProfile(players.get(1), players, uuid -> false, info.apply(steveId), 15, null);
        assertEquals(1, steve.rows().size());
    }

    @Test
    void dominantStatsEndAtTheFirstOneOutsideTheTopTenPercentAfterTheFirst() {
        UUID targetId = UUID.fromString("33333333-3333-4333-8333-333333333333");
        Player target = new Player(targetId);
        target.put("custom", "minecraft:a", 100); // 100%, rank 1
        target.put("custom", "minecraft:b", 50);  // 50%, rank 1 shared
        target.put("custom", "minecraft:c", 40);  // 40%, rank 2: not in the top 10% of 10 players, so the list ends
        target.put("custom", "minecraft:d", 30);  // 30%, rank 2: after the end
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
        assertEquals(List.of("minecraft:a", "minecraft:b"),
                profile.rows().stream().map(StatPresentationService.ProfileStat::key).toList());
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
        assertEquals(3, asBots.rows().size()); // d is rank 2 of 2: not in the top 1
        StatPresentationService.PlayerProfile asPlayers = service.getPlayerProfile(target, players, uuid -> false, info.apply(targetId), 15, null);
        assertEquals(4, asPlayers.rows().size()); // rank 2 of 22 is in the top 3
    }

    @Test
    void aCategoryListsEveryStatThePlayerHasInItWhateverTheRankOrMaximum() {
        List<Player> players = players();
        players.get(0).put("mined", "minecraft:stone", 1);
        StatPresentationService.PlayerProfile custom = service.getPlayerProfile(players.get(0), players, uuid -> false, info.apply(alexId), 1, "custom");

        assertEquals(List.of("minecraft:play_time", "minecraft:jump"),
                custom.rows().stream().map(StatPresentationService.ProfileStat::key).toList());
        assertEquals(2, custom.rows().get(1).rank());
        // deaths is 0 for Steve: not one of their stats
        assertEquals(1, service.getPlayerProfile(players.get(1), players, uuid -> false, info.apply(steveId), 1, "custom").rows().size());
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
        List<CategoryRow> rows = service.generateData("mined", countingPlayers(50, false, reads), info);

        assertEquals(10, reads[0]); // no ties: no records or stats are counted
        assertEquals(rows.stream().map(CategoryRow::key).sorted().toList(), rows.stream().map(CategoryRow::key).toList());
        assertEquals(10 * 7 + 45, rows.getFirst().total());
        assertEquals(new UUID(0, 9).toString(), rows.getFirst().holder().uuid());
    }

    @Test
    void tiesCountRecordsAndStatsOnceWhateverTheNumberOfStats() {
        int[] reads = {0};
        List<CategoryRow> rows = service.generateData("mined", countingPlayers(50, true, reads), info);
        int readsFor50 = reads[0];
        reads[0] = 0;
        service.generateData("mined", countingPlayers(100, true, reads), info);

        assertEquals(readsFor50, reads[0]);
        assertEquals(70, rows.getFirst().total());
        // Everyone has the same records and stats, so the tie goes to the first.
        assertEquals(new UUID(0, 0).toString(), rows.getFirst().holder().uuid());
    }

    /** 10 players with {@code stats} stats each, all 7 when {@code tied}, otherwise player i has 7 + i. */
    private static List<Player> countingPlayers(int stats, boolean tied, int[] reads) {
        List<Player> players = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Player player = new Player(new UUID(0, i)) {
                @Override
                public it.unimi.dsi.fastutil.objects.Object2LongMap<String> getCategory(String category) {
                    reads[0]++;
                    return super.getCategory(category);
                }
            };
            for (int stat = 0; stat < stats; stat++) player.put("mined", "minecraft:block" + stat, tied ? 7 : 7 + i);
            players.add(player);
        }
        return players;
    }

    @Test
    void aSharedRecordIsShownAsHeldByThePlayerWithFewerRecordsThenFewerStats() {
        Player alex = new Player(alexId);                   // first in the list, 3 records (the shared ones included)
        alex.put("custom", "minecraft:jump", 30);
        alex.put("mined", "minecraft:stone", 5);
        alex.put("mined", "minecraft:dirt", 2);
        Player steve = new Player(steveId);                 // 2 records
        steve.put("custom", "minecraft:jump", 30);
        steve.put("mined", "minecraft:dirt", 2);
        steve.put("mined", "minecraft:stone", 1);
        List<Player> players = List.of(alex, steve);

        assertEquals(steveId.toString(), holder(players, "custom", "minecraft:jump"));
        assertEquals(steveId.toString(), holder(players, "mined", "minecraft:dirt"));
        assertEquals(alexId.toString(), holder(players, "mined", "minecraft:stone")); // not shared

        // Equal records: fewer non-zero stats wins. kim and max share jump and have one more record each (sneak_time
        // and crouch_one_cm), but kim has 3 non-zero stats and max 2.
        Player kim = new Player(new UUID(0, 3));
        kim.put("custom", "minecraft:jump", 30);
        kim.put("custom", "minecraft:sneak_time", 1);
        kim.put("custom", "minecraft:walk_one_cm", 1);
        Player max = new Player(new UUID(0, 4));
        max.put("custom", "minecraft:jump", 30);
        max.put("custom", "minecraft:crouch_one_cm", 9);
        Player lee = new Player(new UUID(0, 5));
        lee.put("custom", "minecraft:walk_one_cm", 5);
        assertEquals(new UUID(0, 4).toString(), holder(List.of(kim, max, lee), "custom", "minecraft:jump"));
    }

    @Test
    void aRankingListsEqualValuesByFewerRecordsThenFewerStatsAndTheRecordsStillCountForEveryone() {
        Player alex = new Player(alexId);                   // holds stone: 1 record, 2 stats
        alex.put("custom", "minecraft:jump", 30);
        alex.put("mined", "minecraft:stone", 5);
        Player steve = new Player(steveId);                 // 0 records, 1 stat
        steve.put("custom", "minecraft:jump", 30);
        Player sam = new Player(new UUID(0, 3));            // 0 records, 2 stats
        sam.put("custom", "minecraft:jump", 30);
        sam.put("mined", "minecraft:stone", 1);
        Player low = new Player(new UUID(0, 4));
        low.put("custom", "minecraft:jump", 40);
        List<Player> players = List.of(alex, steve, sam, low);

        // low has the (unshared) record now: the three 30s follow it, fewest records and stats first.
        List<String> order = service.getPlayerData("custom", "jump", players, info).rows().stream()
                .map(StatPresentationService.StatRow::uuid).toList();
        assertEquals(List.of(new UUID(0, 4).toString(), steveId.toString(), new UUID(0, 3).toString(), alexId.toString()),
                order);

        // With low gone, the 30s share the record: the holder is the first of the ranking, and every one of them
        // still counts it.
        List<Player> shared = List.of(alex, steve, sam);
        assertEquals(steveId.toString(), holder(shared, "custom", "minecraft:jump"));
        assertEquals(steveId.toString(), service.getPlayerData("custom", "jump", shared, info).rows().getFirst().uuid());
        List<StatPresentationService.PlayerSummary> summaries = service.getPlayerSummaries(shared, info);
        assertEquals(List.of(2, 1, 1), summaries.stream().map(StatPresentationService.PlayerSummary::records).toList());
    }

    @Test
    void playersWithoutTheStatKeepTheirOrderAndCostNoRecordCounting() {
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
            // Everyone has other stats (and so records to count), but only players 2 and 5 have stone.
            player.put("mined", "minecraft:dirt", i + 1);
            if (i == 2) player.put("mined", "minecraft:stone", 5);
            if (i == 5) player.put("mined", "minecraft:stone", 9);
            players.add(player);
        }

        List<String> order = service.getPlayerData("mined", "stone", players, info).rows().stream()
                .map(StatPresentationService.StatRow::uuid).toList();

        assertEquals(10, reads[0]); // each value read once, and the eight 0s never counted anyone's records
        assertEquals(java.util.stream.IntStream.of(5, 2, 0, 1, 3, 4, 6, 7, 8, 9).mapToObj(i -> new UUID(0, i).toString())
                .toList(), order);
    }

    private String holder(List<Player> players, String category, String key) {
        return service.generateData(category, players, info).stream().filter(row -> row.key().equals(key))
                .findFirst().orElseThrow().holder().uuid();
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
