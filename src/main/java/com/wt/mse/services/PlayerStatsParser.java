package com.wt.mse.services;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.wt.mse.model.Player;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public class PlayerStatsParser
{
    private static final Map<String, String> SECTIONS = new LinkedHashMap<>();

    static
    {
        SECTIONS.put("minecraft:custom", "custom");
        SECTIONS.put("minecraft:mined", "mined");
        SECTIONS.put("minecraft:broken", "broken");
        SECTIONS.put("minecraft:dropped", "dropped");
        SECTIONS.put("minecraft:used", "used");
        SECTIONS.put("minecraft:crafted", "crafted");
        SECTIONS.put("minecraft:picked_up", "picked_up");
        SECTIONS.put("minecraft:killed", "killed");
        SECTIONS.put("minecraft:killed_by", "killed_by");
    }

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

    /** Used both for files on disk and for the JSON an online player's in-memory stats produce. */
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

        for(Map.Entry<String, String> section : SECTIONS.entrySet()) // Loop through each section and populate the corresponding stat map
        {
            if(root.get(section.getKey()) instanceof JsonObject sectionJson)
            {
                populateMap(sectionJson, player.getCategory(section.getValue()));
            }
        }
    }

    private void populateMap(JsonObject section, Map<String, Integer> map)
    {
        for(Map.Entry<String, JsonElement> entry : section.entrySet())
        {
            if(!(entry.getValue() instanceof JsonPrimitive primitive) || !primitive.isNumber())
            {
                continue;
            }

            map.put(normalizeKey(entry.getKey()), primitive.getAsInt()); //add field to map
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
