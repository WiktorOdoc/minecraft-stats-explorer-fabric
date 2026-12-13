package com.wt.mse.stats;

import com.wt.mse.model.Player;
import com.wt.mse.profile.OnlineProfile;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Captures the in-memory stats of the players who are online right now. */
public interface LiveStatsSource
{
    /**
     * @param stats  online player UUID to their current stats
     * @param online online player UUID to their current name and skin
     */
    record Capture(Map<UUID, Player> stats, Map<UUID, OnlineProfile> online)
    {
        public static final Capture EMPTY = new Capture(Map.of(), Map.of());
    }

    /** @param background where to do any work that does not have to happen on the server thread */
    CompletableFuture<Capture> capture(Executor background);
}
