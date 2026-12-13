package com.wt.mse.mixin;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatsCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes a player's in-memory stats, so they can be copied on the server thread (a plain map copy) and turned into
 * data for the page on another thread.
 */
@Mixin(StatsCounter.class)
public interface StatsCounterAccessor
{
    @Accessor("stats")
    Object2IntMap<Stat<?>> mse$getStats();
}
