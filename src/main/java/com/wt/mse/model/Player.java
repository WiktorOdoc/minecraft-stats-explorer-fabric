package com.wt.mse.model;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The statistics of one player. Nicknames are no longer stored here: they are resolved separately (and can change
 * while the server runs) by {@link com.wt.mse.profile.ProfileService}.
 */
public class Player
{
    public static final List<String> CATEGORIES = List.of(
            "custom", "mined", "broken", "dropped", "used", "crafted", "picked_up", "killed", "killed_by");

    private final UUID uuid;

    private final Map<String, Integer> custom = new HashMap<>();
    private final Map<String, Integer> mined = new HashMap<>();
    private final Map<String, Integer> broken = new HashMap<>();
    private final Map<String, Integer> dropped = new HashMap<>();
    private final Map<String, Integer> used = new HashMap<>();
    private final Map<String, Integer> crafted = new HashMap<>();
    private final Map<String, Integer> picked_up = new HashMap<>();
    private final Map<String, Integer> killed = new HashMap<>();
    private final Map<String, Integer> killed_by = new HashMap<>();

    public Player(UUID uuid)
    {
        this.uuid = uuid;
    }

    public UUID getUUID()
    {
        return uuid;
    }

    public Map<String, Integer> getCategory(String category) //returns category from string id
    {
        switch (category) // Determine which map to use based on category
        {
            case "custom" -> {return custom;}
            case "mined" -> {return mined;}
            case "broken" -> {return broken;}
            case "dropped" -> {return dropped;}
            case "used" -> {return used;}
            case "crafted" -> {return crafted;}
            case "picked_up" -> {return picked_up;}
            case "killed" -> {return killed;}
            case "killed_by" -> {return killed_by;}
            default -> throw new IllegalArgumentException("Invalid category: " + category);
        }
    }

    public static boolean isCategory(String category)
    {
        return CATEGORIES.contains(category);
    }
}
