package com.wt.mse.services;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.util.datafix.DataFixers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Uses the real DataFixer of the Minecraft version the mod is built against. */
class StatsUpgraderTest {
    private static final int V1_14_4 = 1976;
    private static final int V1_15_2 = 2230;
    private static final int V1_16_3 = 2580;
    private static final int V1_20_1 = 3465;

    @BeforeAll
    static void detectVersion() {
        SharedConstants.tryDetectVersion();
    }

    private static JsonElement file(int version, String stats) {
        return JsonParser.parseString("{\"stats\":{" + stats + "},\"DataVersion\":" + version + "}");
    }

    private static JsonObject upgrade(JsonElement file) {
        return new StatsUpgrader(DataFixers.getDataFixer()).upgrade(file).getAsJsonObject().getAsJsonObject("stats");
    }

    private static int value(JsonObject stats, String section, String key) {
        JsonObject values = stats.getAsJsonObject("minecraft:" + section);
        return values != null && values.has(key) ? values.get(key).getAsInt() : 0;
    }

    @Test
    void converts115Files() {
        JsonObject stats = upgrade(file(V1_15_2, """
                "minecraft:custom":{"minecraft:play_one_minute":12000,"minecraft:jump":7},
                "minecraft:mined":{"minecraft:grass":9,"minecraft:grass_path":2,"minecraft:stone":4},
                "minecraft:used":{"minecraft:chain":0,"minecraft:scute":3},
                "minecraft:killed":{"minecraft:zombie_pigman":5}"""));

        assertEquals(12000, value(stats, "custom", "minecraft:play_time"));
        assertEquals(7, value(stats, "custom", "minecraft:jump"));
        assertEquals(9, value(stats, "mined", "minecraft:short_grass"));
        assertEquals(2, value(stats, "mined", "minecraft:dirt_path"));
        assertEquals(4, value(stats, "mined", "minecraft:stone"));
        assertEquals(3, value(stats, "used", "minecraft:turtle_scute"));
        assertEquals(5, value(stats, "killed", "minecraft:zombified_piglin"));
        assertEquals(2, stats.getAsJsonObject("minecraft:custom").size()); // the old names are gone
    }

    @Test
    void convertsOtherVersionsSince113() {
        assertEquals(3, value(upgrade(file(V1_14_4, "\"minecraft:mined\":{\"minecraft:grass\":3}")), "mined", "minecraft:short_grass"));
        assertEquals(6, value(upgrade(file(V1_16_3, "\"minecraft:crafted\":{\"minecraft:chain\":6}")), "crafted", "minecraft:iron_chain"));
    }

    @Test
    void addsUpNamesThatMerge() {
        JsonObject stats = upgrade(file(V1_20_1, "\"minecraft:mined\":{\"minecraft:grass\":4,\"minecraft:short_grass\":6}"));
        assertEquals(10, value(stats, "mined", "minecraft:short_grass"));
    }

    @Test
    void keepsModdedStats() {
        JsonObject stats = upgrade(file(V1_15_2, """
                "minecraft:mined":{"somemod:ore":8},
                "somemod:own_type":{"somemod:thing":2}"""));
        assertEquals(8, value(stats, "mined", "somemod:ore"));
        assertEquals(2, stats.getAsJsonObject("somemod:own_type").get("somemod:thing").getAsInt());
    }

    @Test
    void sameNameIsConvertedPerVersionAndForEveryFile() {
        StatsUpgrader upgrader = new StatsUpgrader(DataFixers.getDataFixer());
        for (int amount = 1; amount <= 3; amount++) {
            JsonObject stats = upgrader.upgrade(file(V1_15_2, "\"minecraft:mined\":{\"minecraft:grass\":" + amount + "}"))
                    .getAsJsonObject().getAsJsonObject("stats");
            assertEquals(amount, value(stats, "mined", "minecraft:short_grass")); // the cache keeps names, not values
        }
    }

    @Test
    void doesNotModifyWhatItWasGiven() {
        JsonElement original = file(V1_15_2, "\"minecraft:mined\":{\"minecraft:grass\":9}");
        String before = original.toString();
        upgrade(original);
        assertEquals(before, original.toString());
    }

    @Test
    void leavesWhatItCannotSafelyConvertAlone() {
        StatsUpgrader upgrader = new StatsUpgrader(DataFixers.getDataFixer());
        int current = SharedConstants.getCurrentVersion().dataVersion().version();
        for (String json : new String[]{
                "{\"stats\":{\"minecraft:mined\":{\"minecraft:grass\":9}}}",                      // no version
                "{\"stats\":{\"minecraft:mined\":{\"minecraft:stone\":9}},\"DataVersion\":" + current + "}",
                "{\"stats\":{\"minecraft:mined\":{\"minecraft:stone\":9}},\"DataVersion\":999999}", // newer than the server
                "{\"stat.mineBlock.minecraft.stone\":5,\"DataVersion\":1343}",                      // before 1.13
                "[]"}) {
            JsonElement file = JsonParser.parseString(json);
            assertSame(file, upgrader.upgrade(file), json);
        }
    }
}
