package com.wt.mse.auth;

import com.wt.mse.auth.PasswordHasher.PasswordHash;
import com.wt.mse.util.AtomicFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Properties;

/**
 * Keeps the password hash in its own file ({@code config/stats-explorer/auth.properties}), so the mod never has to
 * rewrite the hand-edited {@code stats-explorer.properties}. No file means no password: the page is public.
 */
public class PasswordStore
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    private final Path file;
    private volatile PasswordHash hash;

    public PasswordStore(Path file)
    {
        this.file = file;
    }

    public void load()
    {
        if(!Files.isRegularFile(file))
        {
            hash = null;
            return;
        }

        Properties properties = new Properties();
        try(Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8))
        {
            properties.load(reader);
            String algorithm = properties.getProperty("algorithm");
            if(!PasswordHasher.ALGORITHM.equals(algorithm))
            {
                throw new IOException("unsupported algorithm " + algorithm);
            }
            hash = new PasswordHash(
                    Integer.parseInt(properties.getProperty("iterations")),
                    Base64.getDecoder().decode(properties.getProperty("salt")),
                    Base64.getDecoder().decode(properties.getProperty("hash")));
        }
        catch(IOException | RuntimeException e)
        {
            // Failing closed: a broken file must not silently make the page public.
            throw new IllegalStateException("Could not read " + file + " (" + e + "). Delete it (removes the password) "
                    + "or run /mse setpassword <password>, then restart the server.", e);
        }
    }

    public boolean isSet()
    {
        return hash != null;
    }

    public PasswordHash get()
    {
        return hash;
    }

    /** Stores a new hash, or removes the password when {@code newHash} is null. */
    public synchronized void set(PasswordHash newHash) throws IOException
    {
        if(newHash == null)
        {
            Files.deleteIfExists(file);
            hash = null;
            return;
        }

        Properties properties = new Properties();
        properties.setProperty("algorithm", PasswordHasher.ALGORITHM);
        properties.setProperty("iterations", Integer.toString(newHash.iterations()));
        properties.setProperty("salt", Base64.getEncoder().encodeToString(newHash.salt()));
        properties.setProperty("hash", Base64.getEncoder().encodeToString(newHash.hash()));

        StringWriter writer = new StringWriter();
        properties.store(writer, "Stats Explorer password hash. Managed by /mse setpassword; do not edit.");
        AtomicFiles.writeString(file, writer.toString(), true);
        hash = newHash;
        LOGGER.debug("[stats-explorer] Password hash written to {}", file);
    }
}
