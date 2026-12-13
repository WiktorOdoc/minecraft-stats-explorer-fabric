package com.wt.mse.services;

import com.google.gson.JsonParser;
import com.wt.mse.model.Player;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

        assertEquals(120, player.getCategory("custom").get("minecraft:play_time"));
        assertEquals(5, player.getCategory("custom").get("minecraft:jump"));
        assertEquals(3, player.getCategory("mined").get("minecraft:stone"));
    }

    @Test
    void parsesFilesWithoutTheStatsWrapper() throws Exception {
        Player player = new Player(UUID.randomUUID());
        new PlayerStatsParser().loadFromJson(player, "{\"minecraft:killed\":{\"minecraft:zombie\":7}}");

        assertEquals(7, player.getCategory("killed").get("minecraft:zombie"));
    }

    @Test
    void parsesInMemoryJsonTreeAndSkipsNonNumbers() {
        Player player = new Player(UUID.randomUUID());
        new PlayerStatsParser().loadFromJson(player, JsonParser.parseString(
                "{\"stats\":{\"minecraft:used\":{\"minecraft:bow\":2,\"minecraft:odd\":\"x\"}},\"DataVersion\":5000}"));

        assertEquals(2, player.getCategory("used").get("minecraft:bow"));
        assertTrue(!player.getCategory("used").containsKey("minecraft:odd"));
    }

    @Test
    void rejectsInvalidJson() {
        Player player = new Player(UUID.randomUUID());
        assertThrows(IOException.class, () -> new PlayerStatsParser().loadFromJson(player, "{not json"));
    }
}
