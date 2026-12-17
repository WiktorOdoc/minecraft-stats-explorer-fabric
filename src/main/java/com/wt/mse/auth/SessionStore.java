package com.wt.mse.auth;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import com.wt.mse.util.AtomicFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Login sessions. The browser gets a random 256-bit token in a cookie; only the token's SHA-256 is stored (in
 * {@code config/stats-explorer/cache/sessions.json}), so reading that file does not let anyone log in. Sessions
 * survive server restarts and expire after a fixed time.
 */
public class SessionStore
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Session(String token, long expiresAt) {}

    private final Gson gson = new Gson();
    private final Path file;
    private final long lifetimeMs;
    private final LongSupplier clock;
    /** SHA-256 of the token (hex) to its expiry time. */
    private final Map<String, Long> sessions = new ConcurrentHashMap<>();

    public SessionStore(Path file, long lifetimeMs, LongSupplier clock)
    {
        this.file = file;
        this.lifetimeMs = lifetimeMs;
        this.clock = clock;
    }

    public void load()
    {
        if(!Files.isRegularFile(file))
        {
            return;
        }
        try
        {
            Map<String, Long> stored = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    new TypeToken<Map<String, Long>>() {}.getType());
            if(stored != null)
            {
                long now = clock.getAsLong();
                stored.forEach((hash, expiresAt) ->
                {
                    if(hash != null && expiresAt != null && expiresAt > now)
                    {
                        sessions.put(hash, expiresAt);
                    }
                });
            }
        }
        catch(IOException | JsonParseException e)
        {
            LOGGER.warn("[stats-explorer] Could not read {}; everyone will need to log in again: {}", file, e.toString());
        }
    }

    public Session create()
    {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiresAt = clock.getAsLong() + lifetimeMs;
        sessions.put(hash(token), expiresAt);
        save();
        return new Session(token, expiresAt);
    }

    public boolean isValid(String token)
    {
        if(token == null || token.isEmpty() || token.length() > 128)
        {
            return false;
        }
        String key = hash(token);
        Long expiresAt = sessions.get(key);
        if(expiresAt == null)
        {
            return false;
        }
        if(expiresAt <= clock.getAsLong())
        {
            sessions.remove(key);
            save();
            return false;
        }
        return true;
    }

    public void remove(String token)
    {
        if(token != null && sessions.remove(hash(token)) != null)
        {
            save();
        }
    }

    public void clear()
    {
        sessions.clear();
        save();
    }

    public int size()
    {
        return sessions.size();
    }

    private synchronized void save()
    {
        long now = clock.getAsLong();
        sessions.values().removeIf(expiresAt -> expiresAt <= now);
        try
        {
            AtomicFiles.writeString(file, gson.toJson(new HashMap<>(sessions)), true);
        }
        catch(IOException e)
        {
            LOGGER.warn("[stats-explorer] Could not save {}: {}", file, e.toString());
        }
    }

    private static String hash(String token)
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        }
        catch(NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }
}
