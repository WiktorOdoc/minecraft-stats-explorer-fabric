package com.wt.mse.services;

import com.wt.mse.model.Player;
import com.wt.mse.profile.PlayerKind;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * Builds the data behind the web page's tables. Same calculations as the Swing version (server record, record holder,
 * server total, per-player values), but it returns plain data that is sent to the browser as JSON instead of padded
 * strings for a JTable.
 */
public class StatPresentationService
{
    /**
     * What the page shows about a player besides their stats. A null name means it is not known yet; a null skin
     * that their head image is not available (yet). Players without a skin get the classic Steve's.
     */
    public record PlayerInfo(String name, PlayerKind kind, String skin) {}

    public record PlayerRef(String uuid, String name, PlayerKind kind, String skin) {}

    /** One row of a category tab: statistic | server record | record holder | server total. */
    public record CategoryRow(String key, String stat, int max, PlayerRef holder, long total) {}

    /** One row of a single statistic's table: player | value | formatted value. */
    public record StatRow(String uuid, String name, PlayerKind kind, String skin, int value, String formatted) {}

    public record StatView(String category, String key, String stat, StatWindowType type,
                           long total, String totalFormatted, List<StatRow> rows) {}

    private static final class Totals
    {
        long total;
        int max;
        Player recordHolder;
    }

    private final StatFormattingService formattingService;

    public StatPresentationService(StatFormattingService formattingService)
    {
        this.formattingService = formattingService;
    }

    public StatWindowType classify(String category, String stat)
    {
        if(formattingService.isTimeStat(category, stat))
        {
            return StatWindowType.TIME;
        }
        if(formattingService.isDistanceStat(category, stat))
        {
            return StatWindowType.DISTANCE;
        }
        return StatWindowType.PLAIN;
    }

    public List<CategoryRow> generateData(String category, Collection<Player> players, Function<UUID, PlayerInfo> info)
    {
        // One pass over the stats players have. Looking up every stat for every player was over 10 times slower.
        Map<String, Totals> byStat = new HashMap<>();
        for(Player player : players)
        {
            for(Object2IntMap.Entry<String> entry : Object2IntMaps.fastIterable(player.getCategory(category)))
            {
                Totals stat = byStat.computeIfAbsent(entry.getKey(), key -> new Totals());
                int value = entry.getIntValue();
                stat.total += value;
                if(value > stat.max) //find maximum
                {
                    stat.max = value;
                    stat.recordHolder = player;
                }
            }
        }

        List<CategoryRow> rows = new ArrayList<>(byStat.size());
        new TreeMap<>(byStat).forEach((key, stat) ->
        {
            PlayerRef holder = null;
            if(stat.recordHolder != null)
            {
                UUID uuid = stat.recordHolder.getUUID();
                PlayerInfo holderInfo = info.apply(uuid);
                holder = new PlayerRef(uuid.toString(), holderInfo.name(), holderInfo.kind(), holderInfo.skin());
            }
            rows.add(new CategoryRow(key, displayName(key), stat.max, holder, stat.total));
        });
        return rows;
    }

    public StatView getPlayerData(String category, String stat, Collection<Player> players, Function<UUID, PlayerInfo> info)
    {
        String key = normalizeStatKey(stat);
        StatWindowType type = classify(category, key);
        List<StatRow> rows = new ArrayList<>(players.size());
        long total = 0L;

        for(Player player : players)
        {
            int value = player.getCategory(category).getOrDefault(key, 0);
            total += value;
            PlayerInfo playerInfo = info.apply(player.getUUID());
            rows.add(new StatRow(player.getUUID().toString(), playerInfo.name(), playerInfo.kind(), playerInfo.skin(),
                    value, format(type, value)));
        }

        return new StatView(category, key, displayName(key), type, total, format(type, total), rows);
    }

    private String format(StatWindowType type, long value)
    {
        return switch(type)
        {
            case TIME -> formattingService.formatTime(value);
            case DISTANCE -> formattingService.formatDistance(value);
            case PLAIN -> Long.toString(value);
        };
    }

    private static String displayName(String statKey)
    {
        //remove the prefix for clearer display (not with a regex: this runs for every row of every request)
        return statKey.startsWith("minecraft:") ? statKey.substring("minecraft:".length()) : statKey;
    }

    private static String normalizeStatKey(String stat)
    {
        if(stat.contains(":"))
        {
            return stat;
        }
        return "minecraft:" + stat;
    }
}
