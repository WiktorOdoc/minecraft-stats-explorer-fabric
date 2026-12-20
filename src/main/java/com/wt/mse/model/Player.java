package com.wt.mse.model;

import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

import java.util.List;
import java.util.UUID;

/**
 * The statistics of one player. Nicknames are no longer stored here: they are resolved separately (and can change
 * while the server runs) by {@link com.wt.mse.profile.ProfileService}.
 *
 * <p>Every player's stats stay in memory, so they are kept compact: primitive long maps (no boxed Longs or map
 * entry objects), and stat names shared between all players instead of one copy per player (see {@link #put}).
 */
public class Player
{
    public static final List<String> CATEGORIES = List.of(
            "custom", "mined", "broken", "dropped", "used", "crafted", "picked_up", "killed", "killed_by");

    private final UUID uuid;
    private final Object2LongOpenHashMap<String>[] categories;

    @SuppressWarnings("unchecked")
    public Player(UUID uuid)
    {
        this.uuid = uuid;
        this.categories = new Object2LongOpenHashMap[CATEGORIES.size()];
        for(int i = 0; i < categories.length; i++)
        {
            categories[i] = new Object2LongOpenHashMap<>();
        }
    }

    public UUID getUUID()
    {
        return uuid;
    }

    /** The stats of one category, by stat name (e.g. "minecraft:jump"). Missing stats are 0. Read-only by convention. */
    public Object2LongMap<String> getCategory(String category)
    {
        return categories[index(category)];
    }

    /** Sets a stat. The name is interned, so the same name in every player's stats is one shared string. */
    public void put(String category, String stat, long value)
    {
        categories[index(category)].put(stat.intern(), value);
    }

    /** A separate player with the same stats, which can be changed without changing this one. */
    public Player copy()
    {
        Player copy = new Player(uuid);
        for(int i = 0; i < categories.length; i++)
        {
            copy.categories[i].putAll(categories[i]);
        }
        return copy;
    }

    /** Shrinks the maps to their contents once loading is done; they are not changed afterwards. */
    public void trim()
    {
        for(Object2LongOpenHashMap<String> map : categories)
        {
            map.trim();
        }
    }

    public static boolean isCategory(String category)
    {
        return CATEGORIES.contains(category);
    }

    private static int index(String category)
    {
        int index = CATEGORIES.indexOf(category);
        if(index < 0)
        {
            throw new IllegalArgumentException("Invalid category: " + category);
        }
        return index;
    }
}
