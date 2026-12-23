package com.wt.mse.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.wt.mse.ExplorerRuntime;
import com.wt.mse.model.Player;
import com.wt.mse.profile.PlayerKind;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.stats.StatsRepository;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * {@code /mse setpassword [password]}, {@code /mse reloadcache}, {@code /mse markbot <player>},
 * {@code /mse markplayer <player>}, {@code /mse bots}, {@code /mse setognick <player> [ognick]},
 * {@code /mse add <player> <category:stat> <amount>} and {@code /mse adjustments}. Owner-level
 * permission (op level 4, or the server console).
 */
public final class MseCommand
{
    /** One thread, so password changes finish in the order they were typed. */
    private static final Executor PASSWORD_CHANGES = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());

    private MseCommand()
    {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, Supplier<ExplorerRuntime> runtime)
    {
        dispatcher.register(Commands.literal("mse")
                // Commands.LEVEL_OWNERS no longer exists in 26.4, and since 26.4 Fabric API rejects custom lambdas
                // in requires(): the check has to be one of vanilla's permission checks.
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_OWNER)))
                .then(Commands.literal("setpassword")
                        .executes(context -> setPassword(context.getSource(), runtime.get(), ""))
                        .then(Commands.argument("password", CommandArguments.greedyString())
                                .executes(context -> setPassword(context.getSource(), runtime.get(),
                                        StringArgumentType.getString(context, "password")))))
                .then(Commands.literal("reloadcache")
                        .executes(context -> reloadCache(context.getSource(), runtime.get())))
                .then(Commands.literal("markbot")
                        .then(Commands.argument("player", CommandArguments.word())
                                .suggests(CommandArguments.suggestions(builder -> suggestPlayers(runtime.get(), builder)))
                                .executes(context -> mark(context.getSource(), runtime.get(),
                                        StringArgumentType.getString(context, "player"), true))))
                .then(Commands.literal("markplayer")
                        .then(Commands.argument("player", CommandArguments.word())
                                .suggests(CommandArguments.suggestions(builder -> suggestPlayers(runtime.get(), builder)))
                                .executes(context -> mark(context.getSource(), runtime.get(),
                                        StringArgumentType.getString(context, "player"), false))))
                .then(Commands.literal("bots")
                        .executes(context -> listBots(context.getSource(), runtime.get())))
                .then(Commands.literal("add")
                        .then(Commands.argument("player", CommandArguments.word())
                                .suggests(CommandArguments.suggestions(builder -> suggestPlayers(runtime.get(), builder)))
                                // "custom:aviate_one_cm" is read as an identifier; its namespace is the category.
                                .then(Commands.argument("stat", IdentifierArgument.id())
                                        .suggests(CommandArguments.suggestions(builder -> suggestStats(builder)))
                                        .then(Commands.argument("amount", CommandArguments.longArg())
                                                .executes(context -> addToStat(context.getSource(), runtime.get(),
                                                        StringArgumentType.getString(context, "player"),
                                                        IdentifierArgument.getId(context, "stat"),
                                                        LongArgumentType.getLong(context, "amount")))))))
                .then(Commands.literal("adjustments")
                        .executes(context -> listAdjustments(context.getSource(), runtime.get())))
                // Works whatever web.allow-editing says: the page's setting is about visitors, this is the owner.
                .then(Commands.literal("setognick")
                        .then(Commands.argument("player", CommandArguments.word())
                                .suggests(CommandArguments.suggestions(builder -> suggestPlayers(runtime.get(), builder)))
                                .executes(context -> setOgName(context.getSource(), runtime.get(),
                                        StringArgumentType.getString(context, "player"), ""))
                                .then(Commands.argument("ognick", CommandArguments.greedyString())
                                        .executes(context -> setOgName(context.getSource(), runtime.get(),
                                                StringArgumentType.getString(context, "player"),
                                                StringArgumentType.getString(context, "ognick")))))));
    }

    /** Every player who has stats, by name (or UUID while the name is not known). */
    private static CompletableFuture<Suggestions> suggestPlayers(ExplorerRuntime runtime, SuggestionsBuilder builder)
    {
        StatsRepository.Snapshot snapshot = runtime == null ? null : runtime.stats().current();
        if(snapshot != null)
        {
            // Plain Brigadier rather than SharedSuggestionProvider.suggest, which 26.4 removed.
            String typed = builder.getRemainingLowerCase();
            for(Player player : snapshot.players())
            {
                String suggestion = label(runtime, player.getUUID());
                if(suggestion.toLowerCase().startsWith(typed))
                {
                    builder.suggest(suggestion);
                }
            }
        }
        return builder.buildFuture();
    }

    private static String label(ExplorerRuntime runtime, UUID uuid)
    {
        String name = runtime.profiles().getName(uuid);
        return name != null ? name : uuid.toString();
    }

    /** The latest stats, or null after telling the sender why there are none. */
    private static StatsRepository.Snapshot loadedStats(CommandSourceStack source, ExplorerRuntime runtime)
    {
        StatsRepository.Snapshot snapshot = runtime == null ? null : runtime.stats().current();
        if(snapshot == null)
        {
            source.sendFailure(Component.literal(runtime == null ? "Stats Explorer is not running."
                    : "Player stats are still loading, try again in a moment."));
        }
        return snapshot;
    }

    /** The player with stats called {@code target} (a name or a UUID), or null after telling the sender why not. */
    private static UUID findPlayer(CommandSourceStack source, ExplorerRuntime runtime, String target)
    {
        StatsRepository.Snapshot snapshot = loadedStats(source, runtime);
        if(snapshot == null)
        {
            return null;
        }

        List<UUID> withStats = snapshot.players().stream().map(Player::getUUID).toList();
        List<UUID> matches;
        try
        {
            UUID uuid = UUID.fromString(target);
            matches = withStats.contains(uuid) ? List.of(uuid) : List.of();
        }
        catch(IllegalArgumentException notAUuid)
        {
            matches = runtime.profiles().findByName(target, withStats);
        }

        if(matches.isEmpty())
        {
            source.sendFailure(Component.literal("No player with stats is called " + target + "."));
            return null;
        }
        if(matches.size() > 1)
        {
            source.sendFailure(Component.literal("Several players are called " + target + ", use one of their UUIDs: "
                    + String.join(", ", matches.stream().map(UUID::toString).toList())));
            return null;
        }
        return matches.getFirst();
    }

    private static int mark(CommandSourceStack source, ExplorerRuntime runtime, String target, boolean bot)
    {
        UUID uuid = findPlayer(source, runtime, target);
        if(uuid == null)
        {
            return 0;
        }
        String name = label(runtime, uuid);
        if(bot)
        {
            runtime.profiles().markBot(uuid);
            source.sendSuccess(() -> Component.literal(name + " is now a bot. If they join as a real player, "
                    + "they become a player again."), false);
        }
        else
        {
            runtime.profiles().markPlayer(uuid);
            source.sendSuccess(() -> Component.literal(name + " is now a real player."), false);
        }
        return 1;
    }

    /** Sets the player's OG nick; an empty one removes it. */
    private static int setOgName(CommandSourceStack source, ExplorerRuntime runtime, String target, String ogName)
    {
        if(!ProfileService.isValidOgName(ogName))
        {
            source.sendFailure(Component.literal(ProfileService.OG_NAME_RULES + "."));
            return 0;
        }
        UUID uuid = findPlayer(source, runtime, target);
        if(uuid == null)
        {
            return 0;
        }

        boolean becameName = runtime.profiles().setOgName(uuid, ogName);
        String name = label(runtime, uuid);
        String saved = runtime.profiles().getOgName(uuid);
        if(becameName)
        {
            source.sendSuccess(() -> Component.literal(name + " matches this UUID, so it is now their name."), false);
            return 1;
        }
        source.sendSuccess(() -> Component.literal(saved == null ? name + " no longer has an OG nick."
                : name + "'s OG nick is now " + saved + "."), false);
        return 1;
    }

    /** The categories ("custom:"), then, once one is typed, its statistics. */
    private static CompletableFuture<Suggestions> suggestStats(SuggestionsBuilder builder)
    {
        String typed = builder.getRemainingLowerCase();
        int colon = typed.indexOf(':');
        if(colon < 0)
        {
            for(String category : Player.CATEGORIES)
            {
                if(category.startsWith(typed))
                {
                    builder.suggest(category + ":");
                }
            }
        }
        else if(Player.isCategory(typed.substring(0, colon)))
        {
            String category = typed.substring(0, colon);
            for(Identifier id : statRegistry(category).keySet())
            {
                String suggestion = category + ":" + id.getPath();
                if("minecraft".equals(id.getNamespace()) && suggestion.startsWith(typed))
                {
                    builder.suggest(suggestion);
                }
            }
        }
        return builder.buildFuture();
    }

    /** What a category's statistics are about: blocks, items, entities or the custom statistics. */
    private static Registry<?> statRegistry(String category)
    {
        return BuiltInRegistries.STAT_TYPE.getValue(Identifier.withDefaultNamespace(category)).getRegistry();
    }

    private static int addToStat(CommandSourceStack source, ExplorerRuntime runtime, String target, Identifier stat,
                                 long amount)
    {
        String category = stat.getNamespace();
        if(!Player.isCategory(category)
                || !statRegistry(category).containsKey(Identifier.withDefaultNamespace(stat.getPath())))
        {
            source.sendFailure(Component.literal("There is no statistic " + stat + ". Write it as category:stat, "
                    + "for example custom:aviate_one_cm."));
            return 0;
        }
        UUID uuid = findPlayer(source, runtime, target);
        if(uuid == null)
        {
            return 0;
        }

        String key = category + ":" + stat.getPath();
        long added;
        try
        {
            added = runtime.adjustments().add(uuid, key, amount);
        }
        catch(IllegalArgumentException e)
        {
            source.sendFailure(Component.literal(e.getMessage() + "."));
            return 0;
        }
        catch(IOException e)
        {
            source.sendFailure(Component.literal("Could not save the amount: " + e.getMessage()));
            return 0;
        }
        runtime.stats().invalidate();
        String name = label(runtime, uuid);
        // true = also told to the other operators and logged, as it changes what everyone sees
        source.sendSuccess(() -> Component.literal(added == 0 ? "Nothing is added to " + name + "'s " + key + " any more."
                : added + " is now added to " + name + "'s " + key + " on the stats page."), true);
        return 1;
    }

    private static int listAdjustments(CommandSourceStack source, ExplorerRuntime runtime)
    {
        if(runtime == null)
        {
            source.sendFailure(Component.literal("Stats Explorer is not running."));
            return 0;
        }

        List<String> lines = new ArrayList<>();
        runtime.adjustments().all().forEach((uuid, stats) ->
                stats.forEach((key, amount) -> lines.add(label(runtime, uuid) + " " + key + " +" + amount)));
        lines.sort(String.CASE_INSENSITIVE_ORDER);
        source.sendSuccess(() -> Component.literal(lines.isEmpty() ? "Nothing is added to any stat."
                : "Added to stats:\n" + String.join("\n", lines)), false);
        return lines.size();
    }

    private static int listBots(CommandSourceStack source, ExplorerRuntime runtime)
    {
        StatsRepository.Snapshot snapshot = loadedStats(source, runtime);
        if(snapshot == null)
        {
            return 0;
        }

        List<String> bots = snapshot.players().stream()
                .map(Player::getUUID)
                .filter(uuid -> runtime.profiles().kind(uuid) == PlayerKind.BOT)
                .map(uuid -> label(runtime, uuid))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
        source.sendSuccess(() -> Component.literal(bots.isEmpty() ? "No bots."
                : bots.size() + " bots: " + String.join(", ", bots)), false);
        return bots.size();
    }

    private static int setPassword(CommandSourceStack source, ExplorerRuntime runtime, String password)
    {
        if(runtime == null)
        {
            source.sendFailure(Component.literal("Stats Explorer is not running."));
            return 0;
        }

        MinecraftServer server = source.getServer();
        boolean clearing = password.isEmpty();

        // Hashing takes about half a second, so it runs off the server thread; the reply comes back on it.
        CompletableFuture.runAsync(() ->
        {
            try
            {
                runtime.auth().setPassword(password);
            }
            catch(Exception e)
            {
                throw new RuntimeException(e);
            }
        }, PASSWORD_CHANGES).whenComplete((ignored, error) -> server.execute(() ->
        {
            if(error != null)
            {
                Throwable cause = error;
                while(cause.getCause() != null)
                {
                    cause = cause.getCause();
                }
                source.sendFailure(Component.literal("Could not save the password: " + cause.getMessage()));
                return;
            }

            // false = not broadcast to other operators or the log
            if(clearing)
            {
                source.sendSuccess(() -> Component.literal("Stats Explorer password removed. The stats page is now public."), false);
                return;
            }

            source.sendSuccess(() -> Component.literal("Stats Explorer password set. Everyone logged in to the page was logged out."), false);
            if(runtime.shouldWarnInsecure())
            {
                source.sendSuccess(() -> Component.literal("Warning: HTTPS is off, so the password is sent to the page unencrypted. "
                        + "Set https.enabled=true in config/stats-explorer/stats-explorer.properties, "
                        + "or put the page behind an HTTPS reverse proxy. (web.http-warnings=false hides this.)").withStyle(ChatFormatting.YELLOW), false);
            }
        }));
        return 1;
    }

    private static int reloadCache(CommandSourceStack source, ExplorerRuntime runtime)
    {
        StatsRepository.Snapshot snapshot = loadedStats(source, runtime);
        if(snapshot == null)
        {
            return 0;
        }

        List<UUID> players = snapshot.players().stream().map(Player::getUUID).toList();
        int queued = runtime.profiles().forceRefresh(players);
        long minutes = Math.max(1, Math.round(runtime.profiles().pendingLookups() * runtime.config().apiDelayMs() / 60_000.0));
        source.sendSuccess(() -> Component.literal("Looking up " + queued + " player names and skins from the Mojang API, one at a time "
                + "(about " + minutes + " min). Offline-mode UUIDs, which most bots have, are skipped."), false);
        return queued;
    }
}
