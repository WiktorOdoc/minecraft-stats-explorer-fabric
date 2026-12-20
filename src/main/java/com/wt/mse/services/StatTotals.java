package com.wt.mse.services;

import com.wt.mse.model.Player;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The server total and the server record of every stat, over a group of players. Built in one pass. */
final class StatTotals
{
    /** Per category (in {@link Player#ALL_CATEGORIES} order): stat name to {total, record}. */
    private final List<Map<String, long[]>> byCategory = new ArrayList<>(Player.ALL_CATEGORIES.size());

    StatTotals(Collection<Player> players)
    {
        for(String category : Player.ALL_CATEGORIES)
        {
            Map<String, long[]> byStat = new HashMap<>();
            for(Player player : players)
            {
                for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory(category)))
                {
                    long[] totals = byStat.computeIfAbsent(entry.getKey(), key -> new long[2]);
                    totals[0] += entry.getLongValue();
                    totals[1] = Math.max(totals[1], entry.getLongValue());
                }
            }
            byCategory.add(byStat);
        }
    }

    /** The sum of everyone's values; 0 for a stat nobody in the group has. */
    long total(int categoryIndex, String key)
    {
        long[] totals = byCategory.get(categoryIndex).get(key);
        return totals == null ? 0 : totals[0];
    }

    /** The highest value, never below 0; 0 for a stat nobody in the group has. */
    long record(int categoryIndex, String key)
    {
        long[] totals = byCategory.get(categoryIndex).get(key);
        return totals == null ? 0 : totals[1];
    }
}
