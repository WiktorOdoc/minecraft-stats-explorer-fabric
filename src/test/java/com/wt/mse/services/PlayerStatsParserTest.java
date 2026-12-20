package com.wt.mse.services;

import com.google.gson.JsonParser;
import com.wt.mse.model.Player;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerStatsParserTest {
    @Test
    void parsesAllKnownSectionsAndNormalizesOldPlayTimeKey() throws Exception {
        String json = """
                {
                  "stats": {
                    "minecraft:custom": {
                      "minecraft:play_one_minute": 120,
                      "minecraft:jump": 5
                    },
                    "minecraft:mined": {
                      "minecraft:stone": 3
                    }
                  }
                }
                """;

        Player player = new Player(UUID.randomUUID());
        new PlayerStatsParser().loadFromJson(player, json);

        assertEquals(120, player.getCategory("custom").getLong("minecraft:play_time"));
        assertEquals(5, player.getCategory("custom").getLong("minecraft:jump"));
        assertEquals(3, player.getCategory("mined").getLong("minecraft:stone"));
    }

    @Test
    void parsesFilesWithoutTheStatsWrapper() throws Exception {
        Player player = new Player(UUID.randomUUID());
        new PlayerStatsParser().loadFromJson(player, "{\"minecraft:killed\":{\"minecraft:zombie\":7}}");

        assertEquals(7, player.getCategory("killed").getLong("minecraft:zombie"));
    }

    @Test
    void parsesJsonTreeAndSkipsNonNumbers() {
        Player player = new Player(UUID.randomUUID());
        new PlayerStatsParser().loadFromJson(player, JsonParser.parseString(
                "{\"stats\":{\"minecraft:used\":{\"minecraft:bow\":2,\"minecraft:odd\":\"x\"}},\"DataVersion\":5000}"));

        assertEquals(2, player.getCategory("used").getLong("minecraft:bow"));
        assertTrue(!player.getCategory("used").containsKey("minecraft:odd"));
        // Stat names are shared between players instead of copied.
        Player other = new Player(java.util.UUID.randomUUID());
        other.put("used", new String("minecraft:bow".toCharArray()), 1);
        assertSame(player.getCategory("used").keySet().stream().filter("minecraft:bow"::equals).findFirst().orElseThrow(),
                other.getCategory("used").keySet().iterator().next());
    }

    @Test
    void rejectsInvalidJson() {
        Player player = new Player(UUID.randomUUID());
        assertThrows(IOException.class, () -> new PlayerStatsParser().loadFromJson(player, "{not json"));
    }
}
