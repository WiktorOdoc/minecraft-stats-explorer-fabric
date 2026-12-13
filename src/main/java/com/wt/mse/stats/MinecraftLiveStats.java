package com.wt.mse.stats;

import com.google.gson.JsonElement;
import com.wt.mse.mixin.ServerStatsCounterInvoker;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

/**
 * Copies online players' stats on the server thread, the only thread allowed to read them. The copy is just a JSON
 * tree (a few hundred to a couple of thousand numbers per player). Everything else happens on other threads.
 */
public class MinecraftLiveStats implements LiveStatsSource
{
    private final MinecraftServer server;

    public MinecraftLiveStats(MinecraftServer server)
    {
        this.server = server;
    }

    @Override
    public CompletableFuture<Capture> capture()
    {
        CompletableFuture<Capture> result = new CompletableFuture<>();
        try
        {
            server.execute(() ->
            {
                try
                {
                    Map<UUID, JsonElement> stats = new HashMap<>();
                    Map<UUID, String> names = new HashMap<>();
                    for(ServerPlayer player : server.getPlayerList().getPlayers())
                    {
                        stats.put(player.getUUID(), ((ServerStatsCounterInvoker) player.getStats()).mse$toJson());
                        names.put(player.getUUID(), player.nameAndId().name());
                    }
                    result.complete(new Capture(stats, names));
                }
                catch(Throwable t)
                {
                    result.completeExceptionally(t);
                }
            });
        }
        catch(RejectedExecutionException e)
        {
            result.completeExceptionally(e);
        }
        return result;
    }
}
