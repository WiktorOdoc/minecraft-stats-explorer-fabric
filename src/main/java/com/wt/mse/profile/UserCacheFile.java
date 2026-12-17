package com.wt.mse.profile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Reads the names in the server's {@code usercache.json}. Only used once, at server start. */
public final class UserCacheFile
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    private UserCacheFile()
    {
    }

    /** The names by UUID, or an empty map if the file is missing or unreadable. */
    public static Map<UUID, String> read(Path file)
    {
        if(!Files.isRegularFile(file))
        {
            return Map.of();
        }

        Map<UUID, String> names = new HashMap<>();
        try
        {
            if(!(JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)) instanceof JsonArray entries))
            {
                return Map.of();
            }
            for(JsonElement element : entries)
            {
                if(element instanceof JsonObject entry
                        && entry.get("uuid") instanceof JsonPrimitive uuid
                        && entry.get("name") instanceof JsonPrimitive name && !name.getAsString().isBlank())
                {
                    try
                    {
                        names.putIfAbsent(UUID.fromString(uuid.getAsString()), name.getAsString()); // newest comes first
                    }
                    catch(IllegalArgumentException e)
                    {
                        // skip an entry with a broken UUID
                    }
                }
            }
        }
        catch(IOException | JsonParseException e)
        {
            LOGGER.warn("[stats-explorer] Could not read {}; names it has will come from the Mojang API instead: {}", file, e.toString());
        }
        return names;
    }
}
