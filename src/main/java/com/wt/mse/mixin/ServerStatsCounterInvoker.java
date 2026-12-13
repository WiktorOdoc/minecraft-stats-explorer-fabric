package com.wt.mse.mixin;

import com.google.gson.JsonElement;
import net.minecraft.stats.ServerStatsCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes the protected {@code ServerStatsCounter.toJson()}, which produces exactly the JSON the game writes to
 * {@code <world>/players/stats/<uuid>.json}. This lets online players' in-memory stats go through the same parser as
 * the files on disk.
 */
@Mixin(ServerStatsCounter.class)
public interface ServerStatsCounterInvoker
{
    @Invoker("toJson")
    JsonElement mse$toJson();
}
