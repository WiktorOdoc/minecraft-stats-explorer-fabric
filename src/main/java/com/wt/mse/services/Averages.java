package com.wt.mse.services;

import com.wt.mse.model.Player;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * The statistics of {@link Player#AVERAGES}, each a quotient of two numbers of a player. A player's value is their own
 * quotient; the server average divides the sum of everyone's dividends by the sum of their divisors, so players with
 * little play time barely move it. A divisor of 0 counts as 1 (kills without a death).
 *
 * <p>Durations are in ticks (integer division); ratios are in hundredths.
 */
final class Averages
{
    private record Average(ToLongFunction<Player> dividend, ToLongFunction<Player> divisor, boolean duration)
    {
        long value(long dividend, long divisor)
        {
            long by = Math.max(divisor, 1);
            return duration ? dividend / by : Math.round(100.0 * dividend / by);
        }
    }

    private static final Map<String, Average> ALL = new LinkedHashMap<>();

    static
    {
        ALL.put("minecraft:life_duration", new Average(
                player -> custom(player, "play_time"), player -> custom(player, "deaths") + 1, true));
        ALL.put("minecraft:session_duration", new Average(
                player -> custom(player, "play_time"), player -> custom(player, "leave_game") + 1, true));
        // player_kills, not killed:player: it goes by kill credit like killed_by, so a knock off a cliff counts in both.
        ALL.put("minecraft:player_kill_death_ratio", new Average(
                player -> custom(player, "player_kills"),
                player -> stat(player, "killed_by", "minecraft:player"), false));
        // Deaths of every kind, not only those in killed_by, which leaves out falls, drowning, ...
        ALL.put("minecraft:kill_death_ratio", new Average(
                player -> stat(player, Player.TOTALS, "minecraft:killed"), player -> custom(player, "deaths"), false));
    }

    private Averages()
    {
    }

    /** Sets the player's averages. Their totals must be set already. */
    static void apply(Player player)
    {
        ALL.forEach((key, average) -> player.put(Player.AVERAGES, key,
                average.value(average.dividend().applyAsLong(player), average.divisor().applyAsLong(player))));
    }

    /** The server average of one of the statistics over these players; 0 for a statistic that is not one of them. */
    static long ofServer(String key, Collection<Player> players)
    {
        Average average = ALL.get(key);
        if(average == null)
        {
            return 0;
        }
        long dividend = 0;
        long divisor = 0;
        for(Player player : players)
        {
            dividend += average.dividend().applyAsLong(player);
            divisor += average.divisor().applyAsLong(player);
        }
        return average.value(dividend, divisor);
    }

    private static long custom(Player player, String stat)
    {
        return stat(player, "custom", "minecraft:" + stat);
    }

    private static long stat(Player player, String category, String stat)
    {
        return player.getCategory(category).getOrDefault(stat, 0L);
    }
}
