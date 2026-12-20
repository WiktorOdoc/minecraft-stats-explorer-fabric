package com.wt.mse.services;

import com.wt.mse.model.Player;
import com.wt.mse.profile.PlayerKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DerivedStatsTest {
    private final DerivedStats derived = new DerivedStats(Set.of("minecraft:stone", "minecraft:carrot"));
    private final StatPresentationService service = new StatPresentationService(new StatFormattingService());

    private Player player(int number) {
        Player player = new Player(new UUID(0, number));
        player.put("custom", "minecraft:walk_one_cm", 100 * number);
        player.put("custom", "minecraft:some_new_mount_one_cm", 5);
        player.put("custom", "minecraft:play_time", 1000);
        player.put("used", "minecraft:stone", 7);
        player.put("used", "minecraft:bow", 2);
        player.put("killed", "minecraft:zombie", 3);
        player.put("killed", "minecraft:player", 1);
        derived.apply(player);
        return player;
    }

    @Test
    void sumsDistancesCategoriesAndPlacedBlocks() {
        Player player = player(1);
        derived.apply(player); // again: replaced, not added

        assertEquals(Map.of("minecraft:distance", 105L, "minecraft:used", 9L, "minecraft:blocks_placed", 7L,
                "minecraft:killed", 4L), Map.copyOf(player.getCategory(Player.TOTALS)));
    }

    @Test
    void everyPlayerHasAveragesAndTheServerAveragePoolsThem() {
        Player veteran = new Player(new UUID(1, 1));
        veteran.put("custom", "minecraft:play_time", 144_030);
        veteran.put("custom", "minecraft:deaths", 4);
        veteran.put("custom", "minecraft:leave_game", 1);
        veteran.put("killed", "minecraft:zombie", 9);
        veteran.put("killed", "minecraft:player", 5);
        veteran.put("custom", "minecraft:player_kills", 5);
        veteran.put("killed_by", "minecraft:player", 2);
        derived.apply(veteran);
        Player deathless = new Player(new UUID(1, 2));
        deathless.put("killed", "minecraft:player", 3);
        derived.apply(deathless);

        // 144030 / 5 = 28806 ticks.
        assertEquals(Map.of("minecraft:life_duration", 28_806L, "minecraft:session_duration", 72_015L,
                "minecraft:player_kill_death_ratio", 250L, "minecraft:kill_death_ratio", 350L),
                Map.copyOf(veteran.getCategory(Player.AVERAGES)));
        // No deaths counts as 1.
        assertEquals(300L, deathless.getCategory(Player.AVERAGES).getLong("minecraft:kill_death_ratio"));
        assertEquals(0L, deathless.getCategory(Player.AVERAGES).getOrDefault("minecraft:life_duration", -1L));

        StatPresentationService.PlayerInfo info = new StatPresentationService.PlayerInfo(null, PlayerKind.PLAYER, null);
        List<Player> players = List.of(veteran, deathless);
        var ranking = service.getPlayerData(Player.AVERAGES, "kill_death_ratio", players, uuid -> info);
        assertEquals(StatWindowType.RATIO, ranking.type());
        assertEquals("4.25", ranking.totalFormatted()); // (14 + 3) kills / 4 deaths
        // Always two decimals, so that the column lines up.
        assertEquals(List.of("3.50", "3.00"), ranking.rows().stream().map(r -> r.formatted()).toList());
        var row = service.generateData(Player.AVERAGES, players, uuid -> info).stream()
                .filter(r -> r.key().equals("minecraft:kill_death_ratio")).findFirst().orElseThrow();
        assertEquals(350, row.max());
        assertEquals(425, row.total());
        assertEquals(4, service.getPlayerProfile(deathless, players, uuid -> false, info, 10, Player.AVERAGES).rows().size());
    }

    @Test
    void totalsHaveRecordsOfTheirOwnButDoNotCountAsStats() {
        List<Player> players = List.of(player(1), player(2));
        StatPresentationService.PlayerInfo info = new StatPresentationService.PlayerInfo(null, PlayerKind.PLAYER, null);

        var summary = service.getPlayerSummaries(players, uuid -> info).get(1);
        assertEquals(7, summary.stats());
        assertEquals(7, summary.records()); // the shared ones and walking, not the totals
        var profile = service.getPlayerProfile(players.get(1), players, uuid -> false, info, 100, null);
        assertEquals(7, profile.records());
        assertEquals(0, profile.rows().stream().filter(row -> row.category().equals(Player.TOTALS)).count());

        var totals = service.getPlayerProfile(players.get(1), players, uuid -> false, info, 1, Player.TOTALS).rows();
        assertEquals(4, totals.size());
        var distance = totals.stream().filter(row -> row.key().equals("minecraft:distance")).findFirst().orElseThrow();
        assertEquals(1, distance.rank()); // the page shows the trophy for this
        assertEquals(StatWindowType.DISTANCE, distance.type());
        assertEquals(310, distance.total());
    }
}
