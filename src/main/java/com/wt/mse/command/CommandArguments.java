package com.wt.mse.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Argument types and suggestions for {@code /mse} that work on every supported Minecraft version.
 * <p>
 * Since 26.4, commands only accept Minecraft's own argument types and suggestion providers: Brigadier's
 * {@link StringArgumentType} and {@link LongArgumentType} and plain {@link SuggestionProvider} lambdas are rejected.
 * Minecraft's {@code StringArgument}, {@code LongArgument} and {@code SuggestionProviders.serverOnly} have to be used
 * instead, and those do not exist before 26.4, so they are looked up by name: the mod then builds against any version
 * and runs on all of them. Either way the parsed values are plain strings and longs, so
 * {@link StringArgumentType#getString} and {@link LongArgumentType#getLong} read them on every version.
 */
final class CommandArguments
{
    private static final String STRING_ARGUMENT = "net.minecraft.commands.arguments.StringArgument";
    private static final String LONG_ARGUMENT = "net.minecraft.commands.arguments.LongArgument";
    private static final String SUGGESTION_PROVIDERS = "net.minecraft.commands.suggestions.SuggestionProviders";
    private static final String SERVER_ONLY_SUGGESTION = "net.minecraft.commands.suggestions.ServerOnlyCustomSuggestion";

    private CommandArguments()
    {
    }

    /** A single word. */
    static ArgumentType<String> word()
    {
        return create(STRING_ARGUMENT, "word", StringArgumentType::word);
    }

    /** The rest of the command, spaces included. */
    static ArgumentType<String> greedyString()
    {
        return create(STRING_ARGUMENT, "greedyString", StringArgumentType::greedyString);
    }

    /** Any long. */
    static ArgumentType<Long> longArg()
    {
        return create(LONG_ARGUMENT, "longArg", LongArgumentType::longArg);
    }

    /** Suggestions worked out on the server from what has been typed so far. */
    @SuppressWarnings("unchecked")
    static SuggestionProvider<CommandSourceStack> suggestions(
            Function<SuggestionsBuilder, CompletableFuture<Suggestions>> suggest)
    {
        Class<?> providers = find(SUGGESTION_PROVIDERS);
        if (providers == null)
        {
            return (context, builder) -> suggest.apply(builder);
        }
        try
        {
            Class<?> serverOnly = Class.forName(SERVER_ONLY_SUGGESTION, true, CommandArguments.class.getClassLoader());
            // Implements the one abstract method, generate(server, context, builder); the default methods keep
            // Minecraft's own behaviour.
            InvocationHandler handler = (proxy, method, args) ->
            {
                if (method.isDefault())
                {
                    return InvocationHandler.invokeDefault(proxy, method, args);
                }
                return switch (method.getName())
                {
                    case "generate" -> suggest.apply((SuggestionsBuilder) args[args.length - 1]);
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "mse suggestions";
                    default -> throw new UnsupportedOperationException(method.toString());
                };
            };
            Object suggestion = Proxy.newProxyInstance(CommandArguments.class.getClassLoader(),
                    new Class<?>[] {serverOnly}, handler);
            return (SuggestionProvider<CommandSourceStack>) providers.getMethod("serverOnly", serverOnly)
                    .invoke(null, suggestion);
        }
        catch (ReflectiveOperationException e)
        {
            throw new IllegalStateException("Could not create the /mse suggestions", e);
        }
    }

    /** Calls the no-argument factory {@code method} of Minecraft's class, or uses Brigadier's type before 26.4. */
    @SuppressWarnings("unchecked")
    private static <T> ArgumentType<T> create(String className, String method, Supplier<ArgumentType<T>> beforeVersion26_4)
    {
        Class<?> argumentClass = find(className);
        if (argumentClass == null)
        {
            return beforeVersion26_4.get();
        }
        try
        {
            return (ArgumentType<T>) argumentClass.getMethod(method).invoke(null);
        }
        catch (ReflectiveOperationException e)
        {
            throw new IllegalStateException("Could not create the " + className + "." + method + "() argument", e);
        }
    }

    /** Minecraft's class of that name, or null on versions without it. */
    private static Class<?> find(String className)
    {
        try
        {
            return Class.forName(className, true, CommandArguments.class.getClassLoader());
        }
        catch (ClassNotFoundException e)
        {
            return null;
        }
    }
}
