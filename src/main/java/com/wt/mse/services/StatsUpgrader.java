package com.wt.mse.services;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.datafixers.DataFixer;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.util.datafix.DataFixTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

/**
 * Converts the stats of players who have not joined for years to today's stat names (grass to short_grass, ...) with
 * Minecraft's own DataFixer. Only the parsed JSON in memory is converted: the files are never written. The game
 * converts a player's file itself when they join, so this is needed only for the files found at server start.
 *
 * <p>The DataFixer gets one stat name at a time, not whole files. That is faster (a name is converted once for all
 * players), and it loses nothing: values whose names merge are added up, where the DataFixer would keep only one,
 * and a name it would drop stays as it is.
 *
 * <p>Not thread-safe. Throw it away after use, it remembers every name it converted.
 */
public class StatsUpgrader
{
    /** 1.13, the first version with the file format the parser reads. Older files are left as they are. */
    static final int OLDEST_SUPPORTED_VERSION = 1519;

    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    private record Name(int version, String section, String key) {}

    private final DataFixer fixer;
    private final int currentVersion;
    private final Map<Name, Name> converted = new HashMap<>();

    public StatsUpgrader(DataFixer fixer)
    {
        this.fixer = fixer;
        this.currentVersion = SharedConstants.getCurrentVersion().dataVersion().version();
    }

    /** Returns a converted copy, or {@code file} itself if there is nothing to convert. */
    public JsonElement upgrade(JsonElement file)
    {
        if(!(file instanceof JsonObject root)
                || !(root.get("stats") instanceof JsonObject oldStats)
                || !(root.get("DataVersion") instanceof JsonPrimitive versionValue) || !versionValue.isNumber())
        {
            return file; // without a version the DataFixer would take it for a 1.12 file and delete everything
        }
        int version = versionValue.getAsInt();
        if(version < OLDEST_SUPPORTED_VERSION || version >= currentVersion)
        {
            return file;
        }

        JsonObject newStats = new JsonObject();
        for(Map.Entry<String, JsonElement> section : oldStats.entrySet())
        {
            if(!(section.getValue() instanceof JsonObject values))
            {
                continue;
            }
            for(Map.Entry<String, JsonElement> stat : values.entrySet())
            {
                if(stat.getValue() instanceof JsonPrimitive value && value.isNumber())
                {
                    Name name = converted.computeIfAbsent(new Name(version, section.getKey(), stat.getKey()), this::convert);
                    add(newStats, name, value.getAsLong());
                }
            }
        }

        JsonObject result = new JsonObject();
        result.add("stats", newStats);
        result.addProperty("DataVersion", currentVersion);
        return result;
    }

    private static void add(JsonObject stats, Name name, long value)
    {
        JsonObject section = stats.getAsJsonObject(name.section());
        if(section == null)
        {
            section = new JsonObject();
            stats.add(name.section(), section);
        }
        long sum = value + (section.has(name.key()) ? section.get(name.key()).getAsLong() : 0);
        section.addProperty(name.key(), Math.clamp(sum, Integer.MIN_VALUE, Integer.MAX_VALUE));
    }

    /** Runs the DataFixer on a file with just this one stat in it, to see what it is called now. */
    private Name convert(Name old)
    {
        JsonObject values = new JsonObject();
        values.addProperty(old.key(), 1);
        JsonObject stats = new JsonObject();
        stats.add(old.section(), values);
        JsonObject file = new JsonObject();
        file.add("stats", stats);
        file.addProperty("DataVersion", old.version());

        try
        {
            JsonElement fixed = DataFixTypes.STATS
                    .updateToCurrentVersion(fixer, new Dynamic<>(JsonOps.INSTANCE, file), old.version()).getValue();
            if(fixed instanceof JsonObject root && root.get("stats") instanceof JsonObject newStats)
            {
                for(Map.Entry<String, JsonElement> section : newStats.entrySet())
                {
                    if(section.getValue() instanceof JsonObject newValues && !newValues.isEmpty())
                    {
                        return new Name(currentVersion, section.getKey(), newValues.keySet().iterator().next());
                    }
                }
            }
        }
        catch(RuntimeException e)
        {
            LOGGER.debug("[stats-explorer] Could not convert the old stat {} {}", old.section(), old.key(), e);
        }
        return old; // the DataFixer does not know it: show it under its old name rather than losing it
    }
}
