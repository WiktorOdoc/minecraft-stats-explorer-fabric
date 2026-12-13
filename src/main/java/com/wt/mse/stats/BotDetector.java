package com.wt.mse.stats;

import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Field;

/**
 * Tells bots from real players when they join. Needs no dependency on Carpet: Carpet's bots are its own subclass of
 * {@code ServerPlayer}, recognised by class name. A Carpet "shadow" ({@code /player <name> shadow}) is a real player's
 * body kept in the game by Carpet after they disconnect, so it says nothing about the account being a bot.
 */
public final class BotDetector
{
    public enum Result { PLAYER, BOT, SHADOW }

    private static final String CARPET_FAKE_PLAYER = "carpet.patches.EntityPlayerMPFake";

    private BotDetector()
    {
    }

    public static Result classify(ServerPlayer player)
    {
        Class<?> type = player.getClass();
        if(type == ServerPlayer.class)
        {
            return Result.PLAYER; // every real player who logs in is exactly a ServerPlayer
        }
        if(type.getName().equals(CARPET_FAKE_PLAYER))
        {
            return isCarpetShadow(player) ? Result.SHADOW : Result.BOT;
        }
        // Other fake-player mods (and Fabric API's FakePlayer) follow the same naming.
        return type.getSimpleName().toLowerCase().contains("fake") ? Result.BOT : Result.PLAYER;
    }

    private static boolean isCarpetShadow(ServerPlayer player)
    {
        try
        {
            Field field = player.getClass().getField("isAShadow");
            return field.getBoolean(player);
        }
        catch(ReflectiveOperationException | RuntimeException e)
        {
            return false;
        }
    }
}
