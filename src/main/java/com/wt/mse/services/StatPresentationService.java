package com.wt.mse.services;

import com.wt.mse.model.Player;
import com.wt.mse.profile.PlayerKind;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Builds the data behind the web page's tables. Same calculations as the Swing version (server record, record holder,
 * server total, per-player values), but it returns plain data that is sent to the browser as JSON instead of padded
 * strings for a JTable.
 */
public class StatPresentationService
{
    /**
     * What the page shows about a player besides their stats. A null name means it is not known yet; a null skin
     * that their head image is not available (yet). Players without a skin get the classic Steve's. A non-null OG
     * name is the name the player was known by on the server, set by hand.
     */
    public record PlayerInfo(String name, PlayerKind kind, String skin, String ogName)
    {
        public PlayerInfo(String name, PlayerKind kind, String skin)
        {
            this(name, kind, skin, null);
        }
    }

    public record PlayerRef(String uuid, String name, PlayerKind kind, String skin, String ogName) {}

    /** One row of a category tab: statistic | server record | record holder | server total (or average). */
    public record CategoryRow(String key, String stat, long max, PlayerRef holder, long total) {}

    /** One row of a single statistic's table: player | value | formatted value. */
    public record StatRow(String uuid, String name, PlayerKind kind, String skin, String ogName, long value,
                          String formatted) {}

    public record StatView(String category, String key, String stat, StatWindowType type,
                           long total, String totalFormatted, List<StatRow> rows) {}

    /** The stat in which a player has the largest share of the server total. */
    public record DominantStat(String category, String key, String stat, long value, long total) {}

    /**
     * One row of the players list: player | number of non-zero stats | number of server records, shared ones
     * included | dominant stat (null if they have none).
     */
    public record PlayerSummary(String uuid, String name, PlayerKind kind, String skin, String ogName, int stats,
                                int records, DominantStat dominant) {}

    /**
     * One of the stats in a profile's table.
     *
     * @param rank 1 + how many players have a higher value
     */
    public record ProfileStat(String category, String key, String stat, StatWindowType type, long value,
                              String formatted, long total, int rank) {}

    /**
     * A player's profile page.
     *
     * @param stats   how many non-zero stats they have
     * @param records how many server records they hold, shared ones included
     * @param players how many players they were compared with (for "rank 3 of 45")
     */
    public record PlayerProfile(String uuid, String name, PlayerKind kind, String skin, String ogName, int stats, int records,
                                long playTime, String playTimeFormatted, int players, List<ProfileStat> rows) {}

    /** This many of the most dominant stats on a profile are listed whatever the player's rank in them. */
    static final int ALWAYS_LISTED = 1;
    private static final String PLAY_TIME = "minecraft:play_time";

    private static final class Totals
    {
        long total;
        long max;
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
        if(formattingService.isRatioStat(category, stat))
        {
            return StatWindowType.RATIO;
        }
        return StatWindowType.PLAIN;
    }

    public List<CategoryRow> generateData(String category, Collection<Player> players, Function<UUID, PlayerInfo> info)
    {
        // One pass over the stats players have. Looking up every stat for every player was over 10 times slower.
        Map<String, Totals> byStat = new HashMap<>();
        for(Player player : players)
        {
            for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory(category)))
            {
                Totals stat = byStat.computeIfAbsent(entry.getKey(), key -> new Totals());
                long value = entry.getLongValue();
                stat.total += value;
                if(value > stat.max) //find maximum
                {
                    stat.max = value;
                    stat.recordHolder = player;
                }
            }
        }

        List<CategoryRow> rows = new ArrayList<>(byStat.size());
        boolean averages = Player.AVERAGES.equals(category); // their "total" is the server average
        new TreeMap<>(byStat).forEach((key, stat) ->
        {
            PlayerRef holder = null;
            if(stat.recordHolder != null)
            {
                UUID uuid = stat.recordHolder.getUUID();
                PlayerInfo holderInfo = info.apply(uuid);
                holder = new PlayerRef(uuid.toString(), holderInfo.name(), holderInfo.kind(), holderInfo.skin(),
                        holderInfo.ogName());
            }
            rows.add(new CategoryRow(key, displayName(key), stat.max, holder,
                    averages ? Averages.ofServer(key, players) : stat.total));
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
            long value = player.getCategory(category).getOrDefault(key, 0L);
            total += value;
            PlayerInfo playerInfo = info.apply(player.getUUID());
            rows.add(new StatRow(player.getUUID().toString(), playerInfo.name(), playerInfo.kind(), playerInfo.skin(),
                    playerInfo.ogName(), value, format(type, value)));
        }

        if(Player.AVERAGES.equals(category))
        {
            total = Averages.ofServer(key, players); // adding up averages would mean nothing
        }
        return new StatView(category, key, displayName(key), type, total, format(type, total), rows);
    }

    /**
     * Every player with their number of non-zero stats, how many server records they hold (counted as on the
     * profile) and their dominant stat: the one with the largest share of its server total, across all categories.
     * Equal shares go to the higher value, then to the one found first.
     */
    public List<PlayerSummary> getPlayerSummaries(Collection<Player> players, Function<UUID, PlayerInfo> info)
    {
        StatTotals totals = new StatTotals(players);
        List<PlayerSummary> rows = new ArrayList<>(players.size());
        for(Player player : players)
        {
            Candidate best = null;
            for(Candidate candidate : candidates(player, totals))
            {
                if(best == null || DOMINANCE.compare(candidate, best) < 0) // strictly: a tie keeps the one found first
                {
                    best = candidate;
                }
            }
            DominantStat dominant = best == null ? null : new DominantStat(Player.CATEGORIES.get(best.categoryIndex()),
                    best.key(), displayName(best.key()), best.value(), best.total());
            PlayerInfo playerInfo = info.apply(player.getUUID());
            rows.add(new PlayerSummary(player.getUUID().toString(), playerInfo.name(), playerInfo.kind(), playerInfo.skin(),
                    playerInfo.ogName(), countNonZero(player),
                    countRecords(player, totals), dominant));
        }
        return rows;
    }

    /**
     * One player's profile, compared with {@code players} (which must include them): play time, how many records
     * they hold (shared ones too), and their most dominant stats: at most {@code maxStats}, ordered as in the players
     * list. The first {@link #ALWAYS_LISTED} always counts; after that the list ends at the first stat where the
     * player is not in the top 10% (rounded up), so on a 10-player server only records continue it. Rank 1 means the
     * player holds the record, shared or not.
     * <p>
     * With a category, the rows are instead every stat the player has in it, in the same order, however many and
     * whatever the rank.
     * The 10% is of the real players, and of only the bots that have the stat: a server's many bots with 0 in most
     * stats would otherwise put nearly everyone in the top 10%.
     *
     * @param bots     which of {@code players} are bots
     * @param category the category to list every stat of, or null for the most dominant stats of all categories
     */
    public PlayerProfile getPlayerProfile(Player player, Collection<Player> players, Predicate<UUID> bots, PlayerInfo info,
                                          int maxStats, String category)
    {
        StatTotals totals = new StatTotals(players);

        List<Candidate> byDominance = new ArrayList<>(category == null ? candidates(player, totals)
                : candidates(player, totals, List.of(category)));
        byDominance.sort(DOMINANCE); // stable: a tie keeps the one found first, as in the players list
        List<Boolean> isBot = players.stream().map(other -> bots.test(other.getUUID())).toList();
        List<ProfileStat> rows = new ArrayList<>();
        for(Candidate candidate : byDominance.subList(0, category == null ? Math.min(maxStats, byDominance.size()) : byDominance.size()))
        {
            String statCategory = Player.ALL_CATEGORIES.get(candidate.categoryIndex());
            int rank = 1; // ties share the better rank
            int compared = 0; // the players this rank is out of
            int i = 0;
            for(Player other : players)
            {
                long value = other.getCategory(statCategory).getOrDefault(candidate.key(), 0L);
                boolean bot = isBot.get(i++);
                if(value > candidate.value())
                {
                    rank++;
                }
                if(value != 0 || !bot)
                {
                    compared++;
                }
            }
            int topRanks = (compared + 9) / 10; // the top 10%, rounded up
            if(category == null && rows.size() >= ALWAYS_LISTED && rank > topRanks)
            {
                break; // the list ends at the first one outside the top 10%
            }
            StatWindowType type = classify(statCategory, candidate.key());
            rows.add(new ProfileStat(statCategory, candidate.key(), displayName(candidate.key()), type,
                    candidate.value(), format(type, candidate.value()), candidate.total(), rank));
        }

        long playTime = player.getCategory("custom").getOrDefault(PLAY_TIME, 0L);
        return new PlayerProfile(player.getUUID().toString(), info.name(), info.kind(), info.skin(), info.ogName(),
                countNonZero(player), countRecords(player, totals), playTime, formattingService.formatTime(playTime), players.size(), rows);
    }

    /** A stat with a share of its server total. */
    private record Candidate(int categoryIndex, String key, long value, long total, double share) {}

    /** Larger share first, then the higher value. */
    private static final Comparator<Candidate> DOMINANCE = Comparator.comparingDouble(Candidate::share).reversed()
            .thenComparing(Comparator.comparingLong(Candidate::value).reversed());

    /** The player's stats that have a share: a positive value and a positive server total. */
    private static List<Candidate> candidates(Player player, StatTotals totals)
    {
        return candidates(player, totals, Player.CATEGORIES); // without the combined stats, which repeat these
    }

    private static List<Candidate> candidates(Player player, StatTotals totals, List<String> categories)
    {
        List<Candidate> candidates = new ArrayList<>();
        for(String category : categories)
        {
            int i = Player.ALL_CATEGORIES.indexOf(category);
            for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory(category)))
            {
                long value = entry.getLongValue();
                long total = totals.total(i, entry.getKey());
                // An average of 0 (no kills) is still one of the player's averages.
                if(value > 0 && total > 0 || Player.AVERAGES.equals(category))
                {
                    candidates.add(new Candidate(i, entry.getKey(), value, total, total > 0 ? (double) value / total : 0));
                }
            }
        }
        return candidates;
    }

    /** How many stats the player holds the server record in. A record shared with others counts for each of them. */
    private static int countRecords(Player player, StatTotals totals)
    {
        int records = 0;
        for(int i = 0; i < Player.CATEGORIES.size(); i++)
        {
            for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory(Player.CATEGORIES.get(i))))
            {
                if(entry.getLongValue() > 0 && entry.getLongValue() == totals.record(i, entry.getKey()))
                {
                    records++;
                }
            }
        }
        return records;
    }

    private static int countNonZero(Player player)
    {
        int count = 0;
        for(String category : Player.CATEGORIES)
        {
            for(Object2LongMap.Entry<String> entry : Object2LongMaps.fastIterable(player.getCategory(category)))
            {
                if(entry.getLongValue() != 0)
                {
                    count++;
                }
            }
        }
        return count;
    }

    private String format(StatWindowType type, long value)
    {
        return switch(type)
        {
            case TIME -> formattingService.formatTime(value);
            case DISTANCE -> formattingService.formatDistance(value);
            case RATIO -> formattingService.formatRatio(value);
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
