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
