package com.wt.mse.stats;

import com.mojang.authlib.properties.Property;
import com.wt.mse.mixin.StatsCounterAccessor;
import com.wt.mse.model.Player;
import com.wt.mse.profile.OnlineProfile;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatType;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Captures online players' stats with as little work on the server thread as possible: there it only copies each
 * player's stat map (a plain copy of a primitive map) and their name and skin property. Turning the copies into
 * {@link Player}s, which looks up every stat's name, happens on the given background thread.
 *
 * <p>Reading {@link Stat}s and the built-in registries from another thread is safe: both are immutable once the game
 * has started.
 */
public class MinecraftLiveStats implements LiveStatsSource
{
    private record Copy(Object2IntMap<Stat<?>> stats, OnlineProfile profile) {}

    private final MinecraftServer server;

    public MinecraftLiveStats(MinecraftServer server)
    {
        this.server = server;
    }

    @Override
    public CompletableFuture<Capture> capture(Executor background)
    {
        CompletableFuture<Map<UUID, Copy>> copies = new CompletableFuture<>();
        try
        {
            server.execute(() ->
            {
                try
                {
                    Map<UUID, Copy> result = new HashMap<>();
                    for(ServerPlayer player : server.getPlayerList().getPlayers())
                    {
                        Object2IntMap<Stat<?>> stats = ((StatsCounterAccessor) player.getStats()).mse$getStats();
                        result.put(player.getUUID(), new Copy(new Object2IntOpenHashMap<>(stats), onlineProfile(player)));
                    }
                    copies.complete(result);
                }
                catch(Throwable t)
                {
                    copies.completeExceptionally(t);
                }
            });
        }
        catch(RejectedExecutionException e)
        {
            copies.completeExceptionally(e);
        }
        return copies.thenApplyAsync(MinecraftLiveStats::convert, background);
    }

    private static Capture convert(Map<UUID, Copy> copies)
    {
        Map<UUID, Player> players = new HashMap<>();
        Map<UUID, OnlineProfile> profiles = new HashMap<>();
        Map<StatType<?>, String> categories = new IdentityHashMap<>();
        copies.forEach((uuid, copy) ->
        {
            players.put(uuid, toPlayer(uuid, copy.stats(), categories));
            profiles.put(uuid, copy.profile());
        });
        return new Capture(players, profiles);
    }

    /** The same stats the game would write to the player's stats file, e.g. "mined" / "minecraft:stone" = 12. */
    private static Player toPlayer(UUID uuid, Object2IntMap<Stat<?>> stats, Map<StatType<?>, String> categories)
    {
        Player player = new Player(uuid);
        for(Object2IntMap.Entry<Stat<?>> entry : stats.object2IntEntrySet())
        {
            Stat<?> stat = entry.getKey();
            String category = categories.computeIfAbsent(stat.getType(), MinecraftLiveStats::category);
            Identifier key = key(stat);
            if(!category.isEmpty() && key != null)
            {
                player.put(category, key.toString(), entry.getIntValue());
            }
        }
        player.trim();
        return player;
    }

    /** "minecraft:mined" is the category "mined"; an empty string for stat types added by mods. */
    private static String category(StatType<?> type)
    {
        Identifier id = BuiltInRegistries.STAT_TYPE.getKey(type);
        return id != null && "minecraft".equals(id.getNamespace()) && Player.isCategory(id.getPath()) ? id.getPath() : "";
    }

    private static <T> Identifier key(Stat<T> stat)
    {
        return stat.getType().getRegistry().getKey(stat.getValue());
    }

    /** The player's name and the raw textures property of their game profile. Call on the server thread. */
    public static OnlineProfile onlineProfile(ServerPlayer player)
    {
        String textures = null;
        for(Property property : player.getGameProfile().properties().get("textures"))
        {
            textures = property.value();
            break;
        }
        return new OnlineProfile(player.nameAndId().name(), textures);
    }
}
