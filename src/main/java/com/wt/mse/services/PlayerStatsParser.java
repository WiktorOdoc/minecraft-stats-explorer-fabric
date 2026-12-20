package com.wt.mse.services;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.wt.mse.model.Player;

import java.io.IOException;
import java.util.Map;

public class PlayerStatsParser
{
    public void loadFromJson(Player player, String json) throws IOException
    {
        JsonElement root;
        try
        {
            root = JsonParser.parseString(json);
        }
        catch(JsonParseException e)
        {
            throw new IOException("Invalid stats JSON", e);
        }
        loadFromJson(player, root);
    }

    /** Reads the JSON of a stats file ({@code <world>/players/stats/<uuid>.json}). */
    public void loadFromJson(Player player, JsonElement json)
    {
        if(json == null || !json.isJsonObject())
        {
            return;
        }

        JsonObject root = json.getAsJsonObject();
        if(root.get("stats") instanceof JsonObject statsRoot)
        {
            root = statsRoot;
        }

        for(String category : Player.CATEGORIES) // Loop through each section and populate the corresponding stat map
        {
            if(root.get("minecraft:" + category) instanceof JsonObject sectionJson)
            {
                populate(player, category, sectionJson);
            }
        }
        player.trim();
    }

    private void populate(Player player, String category, JsonObject section)
    {
        for(Map.Entry<String, JsonElement> entry : section.entrySet())
        {
            if(!(entry.getValue() instanceof JsonPrimitive primitive) || !primitive.isNumber())
            {
                continue;
            }

            player.put(category, normalizeKey(entry.getKey()), primitive.getAsLong());
        }
    }

    private String normalizeKey(String key)
    {
        if("minecraft:play_one_minute".equals(key)) //for mc version 1.15 and earlier the stat was stored like this. This is to handle old players.
        {
            key = "minecraft:play_time";
        }

        return key;
    }
}
