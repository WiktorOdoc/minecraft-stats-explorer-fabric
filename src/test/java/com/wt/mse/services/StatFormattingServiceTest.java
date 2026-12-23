package com.wt.mse.services;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatFormattingServiceTest {
    private final StatFormattingService formattingService = new StatFormattingService();

    @Test
    void formatsTimeUsingHoursMinutesAndSeconds() {
        assertEquals("1 hr, 1 min, 1 sec", formattingService.formatTime(20L * 3661L));
    }

    @Test
    void formatsDistanceUsingKilometersMetersAndCentimeters() {
        assertEquals("1 km, 234 m, 56 cm", formattingService.formatDistance(123456L));
    }

    @Test
    void recognisesTimeAndDistanceStatsOnlyInCustomCategory() {
        assertTrue(formattingService.isTimeStat("custom", "minecraft:play_time"));
        assertTrue(formattingService.isTimeStat("custom", "minecraft:time_since_death"));
        assertTrue(formattingService.isDistanceStat("custom", "minecraft:walk_one_cm"));
        assertFalse(formattingService.isTimeStat("mined", "minecraft:play_time"));
        assertFalse(formattingService.isDistanceStat("custom", "minecraft:jump"));
        assertTrue(formattingService.isDistanceStat("totals", "minecraft:distance"));
        assertTrue(formattingService.isDistanceStat("totals", "minecraft:distance_on_foot"));
        assertFalse(formattingService.isDistanceStat("totals", "minecraft:block_interactions"));
    }
}
