package com.wt.mse.stats;

import com.google.gson.JsonElement;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Captures the in-memory stats of the players who are online right now. */
public interface LiveStatsSource
{
    /**
     * @param stats       online player UUID to the same JSON the game would write to their stats file
     * @param onlineNames online player UUID to their current name
     */
    record Capture(Map<UUID, JsonElement> stats, Map<UUID, String> onlineNames)
    {
        public static final Capture EMPTY = new Capture(Map.of(), Map.of());
    }

    CompletableFuture<Capture> capture();
}
