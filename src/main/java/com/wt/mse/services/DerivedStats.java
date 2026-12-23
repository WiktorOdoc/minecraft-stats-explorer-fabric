package com.wt.mse.services;

import com.wt.mse.model.Player;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Computes a player's combined statistics from their real ones. {@link Player#TOTALS}: the distance moved by every
 * means and on foot, the sum of each category counted in items or mobs, the blocks placed, and the block interactions;
 * only totals above 0 are stored.
 * {@link Player#AVERAGES}: see {@link Averages}; every player has all of them, 0 included. Records, stat counts and the
 * most dominant stats ignore both categories.
 */
public class DerivedStats
{
    /** Every distance statistic, including those a later game version adds (a new mount, ...). */
    private static final Pattern DISTANCE = Pattern.compile(".+_one_cm");
    /**
     * The distances moved on foot: not falling, gliding, riding, or "fly", which is creative flight and jumps alike.
     * A fixed list, unlike {@link #DISTANCE}: what a later game version adds is more likely a mount than a new way to walk.
     */
    private static final Set<String> ON_FOOT = Set.of("minecraft:walk_one_cm", "minecraft:sprint_one_cm",
            "minecraft:crouch_one_cm", "minecraft:swim_one_cm", "minecraft:walk_on_water_one_cm",
            "minecraft:walk_under_water_one_cm", "minecraft:climb_one_cm");
    /**
     * Using a block's storage or workstation: opening containers (a trapped chest counts only in trigger_trapped_chest),
     * inspecting hoppers, droppers and dispensers, and every interact_with_ stat, including those a later game version
     * adds. The enchanting table has no stat of its own, so enchanting counts instead. One-click uses that farms and
     * idle players repeat endlessly (ringing bells, tuning note blocks, eating cake, cauldrons, ...) are left out.
     */
    private static final Pattern INTERACTION = Pattern.compile(
            ".+:((open|interact_with|inspect)_.+|trigger_trapped_chest|enchant_item)");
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
        long onFoot = 0;
        long interactions = 0;
        for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory("custom")))
        {
            String key = entry.getKey();
            if(DISTANCE.matcher(key).matches())
            {
                distance += entry.getLongValue();
                if(ON_FOOT.contains(key))
                {
                    onFoot += entry.getLongValue();
                }
            }
            else if(INTERACTION.matcher(key).matches())
            {
                interactions += entry.getLongValue();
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
        put(player, "minecraft:distance_on_foot", onFoot);
        put(player, "minecraft:blocks_placed", blocksPlaced);
        put(player, "minecraft:block_interactions", interactions);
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
