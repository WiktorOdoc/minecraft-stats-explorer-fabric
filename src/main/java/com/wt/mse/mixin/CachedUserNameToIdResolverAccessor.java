package com.wt.mse.mixin;

import net.minecraft.server.players.CachedUserNameToIdResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.io.File;

/**
 * Exposes where {@code usercache.json} is, so the mod can read the file itself. The cache's own {@code get(uuid)}
 * must not be used from the mod: it changes the order the game sorts by when a player joins, which makes that sort
 * throw (failing the login) when it runs at the same time, and it makes the game forget the most recent players.
 */
@Mixin(CachedUserNameToIdResolver.class)
public interface CachedUserNameToIdResolverAccessor
{
    @Accessor("file")
    File mse$getFile();
}
