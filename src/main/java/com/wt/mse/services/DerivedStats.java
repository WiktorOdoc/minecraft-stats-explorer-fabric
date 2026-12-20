package com.wt.mse.services;

import com.wt.mse.model.Player;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Computes a player's combined statistics from their real ones. {@link Player#TOTALS}: the distance moved by every
 * means, the sum of each category counted in items or mobs, and the blocks placed; only totals above 0 are stored.
 * {@link Player#AVERAGES}: see {@link Averages}; every player has all of them, 0 included. Records, stat counts and the
 * most dominant stats ignore both categories.
 */
public class DerivedStats
{
    /** Every distance statistic, including those a later game version adds (a new mount, ...). */
    private static final Pattern DISTANCE = Pattern.compile(".+_one_cm");
    /** Categories whose statistics add up to something meaningful; each total is named after its category. */
    private static final List<String> SUMMED = List.of(
            "mined", "broken", "dropped", "used", "crafted", "picked_up", "killed");

    private final Set<String> blockItems;

    /** @param blockItems the ids of the items that place a block, e.g. "minecraft:stone" */
    public DerivedStats(Set<String> blockItems)
    {
        this.blockItems = blockItems;
    }

    /** Sets the player's totals and averages from their other stats. Calling it again after those change replaces them. */
    public void apply(Player player)
    {
        long distance = 0;
        for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory("custom")))
        {
            if(DISTANCE.matcher(entry.getKey()).matches())
            {
                distance += entry.getLongValue();
            }
        }

        long blocksPlaced = 0;
        for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory("used")))
        {
            if(blockItems.contains(entry.getKey()))
            {
                blocksPlaced += entry.getLongValue();
            }
        }

        put(player, "minecraft:distance", distance);
        put(player, "minecraft:blocks_placed", blocksPlaced);
        for(String category : SUMMED)
        {
            long sum = 0;
            for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory(category)))
            {
                sum += entry.getLongValue();
            }
            put(player, "minecraft:" + category, sum);
        }
        Averages.apply(player);
        player.trim();
    }

    private static void put(Player player, String stat, long value)
    {
        // A total can only go from absent to present or change, never back to 0: stats are not removed.
        if(value > 0)
        {
            player.put(Player.TOTALS, stat, value);
        }
    }
}
