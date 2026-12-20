package com.wt.mse.stats;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import com.wt.mse.model.Player;
import com.wt.mse.util.AtomicFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Amounts added by hand (/mse add) on top of players' stats, for stats that had to be reduced in the stats file
 * because they neared the game's limit of 2^31-1. Kept in {@code config/stats-explorer/cache/stat-adjustments.json}, with the
 * mod's other data. Unlike names and skins, they cannot be looked up again:
 * <pre>{"&lt;uuid&gt;": {"custom:aviate_one_cm": 2000000000}}</pre>
 * Only what the page shows changes; the stats files are never written.
 */
public class StatAdjustments
{
    /** Far more than any stat needs, and small enough that totals stay exact in the browser (below 2^53). */
    public static final long MAX_AMOUNT = 1_000_000_000_000_000L;

    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;
    /** UUID to "category:stat" to amount. Guarded by this. Amounts are always above 0. */
    private final Map<UUID, Map<String, Long>> amounts = new TreeMap<>();
    /** The file exists but could not be read: it is left alone, so nothing may be changed. Guarded by this. */
    private boolean unreadable;

    public StatAdjustments(Path file)
    {
        this.file = file;
    }

    public synchronized void load()
    {
        if(!Files.isRegularFile(file))
        {
            return;
        }
        try
        {
            Map<String, Map<String, Long>> stored = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    new TypeToken<Map<String, Map<String, Long>>>() {}.getType());
            if(stored == null)
            {
                throw new JsonParseException("it is empty");
            }
            Map<UUID, Map<String, Long>> read = new TreeMap<>();
            stored.forEach((uuid, stats) ->
            {
                Map<String, Long> checked = new TreeMap<>();
                stats.forEach((key, amount) ->
                {
                    int colon = key.indexOf(':');
                    if(colon < 0 || !Player.isCategory(key.substring(0, colon))
                            || amount == null || amount <= 0 || amount > MAX_AMOUNT)
                    {
                        throw new IllegalArgumentException("invalid entry " + key + " = " + amount);
                    }
                    checked.put(key, amount);
                });
                read.put(UUID.fromString(uuid), checked);
            });
            amounts.putAll(read); // all or nothing
        }
        catch(IOException | RuntimeException e)
        {
            unreadable = true;
            LOGGER.error("[stats-explorer] Could not read {}: stats are shown without the added amounts, and /mse add "
                    + "is off until the file is fixed or removed and the server restarted: {}", file, e.toString());
        }
    }

    /**
     * Adds to (or with a negative amount takes from) what is added to one stat, and saves. Returns what is added now;
     * an entry that reaches 0 is removed.
     *
     * @param key "category:stat", e.g. "custom:aviate_one_cm"
     * @throws IllegalArgumentException if the result would be below 0 or above {@link #MAX_AMOUNT}
     * @throws IOException              if the file cannot be saved; nothing is changed then
     */
    public synchronized long add(UUID uuid, String key, long amount) throws IOException
    {
        if(unreadable)
        {
            throw new IOException(file.getFileName() + " could not be read at server start");
        }
        Map<String, Long> old = amounts.get(uuid);
        Map<String, Long> stats = old == null ? new TreeMap<>() : new TreeMap<>(old);
        long current = stats.getOrDefault(key, 0L);
        // Compared this way round, so a huge amount cannot overflow.
        if(amount < -current)
        {
            throw new IllegalArgumentException("Only " + current + " is added to " + key + ", cannot take away more");
        }
        if(amount > MAX_AMOUNT - current)
        {
            throw new IllegalArgumentException("At most " + MAX_AMOUNT + " can be added to a stat");
        }

        long result = current + amount;
        if(result == 0)
        {
            stats.remove(key);
        }
        else
        {
            stats.put(key, result);
        }
        put(uuid, stats);
        try
        {
            AtomicFiles.writeString(file, gson.toJson(amounts), false);
        }
        catch(IOException e)
        {
            put(uuid, old);
            throw e;
        }
        return result;
    }

    /** A copy of every adjustment: UUID to "category:stat" to amount. */
    public synchronized Map<UUID, Map<String, Long>> all()
    {
        Map<UUID, Map<String, Long>> copy = new TreeMap<>();
        amounts.forEach((uuid, stats) -> copy.put(uuid, new TreeMap<>(stats)));
        return copy;
    }

    /** The player with the added amounts: a changed copy, or {@code player} itself if nothing is added to them. */
    public synchronized Player apply(Player player)
    {
        Map<String, Long> stats = amounts.get(player.getUUID());
        if(stats == null)
        {
            return player;
        }
        Player adjusted = player.copy(); // the original is cached and reused by later refreshes
        stats.forEach((key, amount) ->
        {
            int colon = key.indexOf(':');
            String category = key.substring(0, colon);
            String stat = key.substring(colon + 1);
            if(!stat.contains(":"))
            {
                stat = "minecraft:" + stat;
            }
            adjusted.put(category, stat, adjusted.getCategory(category).getOrDefault(stat, 0L) + amount);
        });
        return adjusted;
    }

    private void put(UUID uuid, Map<String, Long> stats)
    {
        if(stats == null || stats.isEmpty())
        {
            amounts.remove(uuid);
        }
        else
        {
            amounts.put(uuid, stats);
        }
    }
}
