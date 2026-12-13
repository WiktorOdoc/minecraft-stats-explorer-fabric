package com.wt.mse.config;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** {@code config/stats-explorer/stats-explorer.properties}. Read once at server start. */
public record ModConfig(
        int port,
        String bindAddress,
        boolean trustProxy,
        boolean httpWarnings,
        boolean httpsEnabled,
        String httpsCertificate,
        String httpsPrivateKey,
        int refreshIntervalSeconds,
        int profileRecheckDays,
        int apiDelayMs,
        Boolean offlineUuidsAreBots)
{
    public static final String FILE_NAME = "stats-explorer.properties";

    private static final String DEFAULT_FILE = """
            # Stats Explorer configuration. Changes take effect after a server restart.

            # ---- Web server ----
            # Port the stats page is served on: open http://<server-address>:<port>/ in a browser.
            web.port=8124
            # Network address to listen on. Empty means all addresses. Use 127.0.0.1 to allow only this machine,
            # for example when the page sits behind a reverse proxy.
            web.bind-address=
            # Set to true ONLY if the page is reached through a reverse proxy (nginx, Caddy, ...). The login lockout
            # then uses the visitor's IP from the X-Forwarded-For header, and the session cookie is marked secure
            # when the proxy reports HTTPS (X-Forwarded-Proto). With direct access, anyone could fake those headers.
            web.trust-proxy=false
            # Warn that the password is sent unencrypted while a password is set and HTTPS is off: in the server
            # log, after /mse setpassword, and on the page's login form. Set to false to hide these warnings.
            web.http-warnings=true

            # ---- HTTPS ----
            # Encrypts the connection, so the password and the session cookie cannot be read on the way.
            https.enabled=false
            # Certificate chain and private key in PEM format, e.g. Let's Encrypt's fullchain.pem and privkey.pem.
            # Relative paths are resolved from the server folder. The key must be unencrypted PKCS#8
            # ("BEGIN PRIVATE KEY"); convert other keys with: openssl pkcs8 -topk8 -nocrypt -in key.pem -out key8.pem
            # Leave both empty to generate a self-signed certificate. It encrypts just as well, but browsers show a
            # warning the first time.
            https.certificate=
            https.private-key=

            # ---- Stats ----
            # Online players' stats are copied from memory at most this often, and only while someone is viewing
            # the page.
            stats.refresh-interval-seconds=10

            # ---- Player names ----
            # Names not confirmed by anything (online player, the server's usercache.json, or the Mojang API) for
            # this many days are looked up from the Mojang API again.
            profiles.recheck-days=7
            # Minimum time between two Mojang API requests, in milliseconds.
            profiles.api-delay-ms=1000

            # ---- Bots ----
            # Bots (Carpet fake players) are recognised when they join, and can be hidden on the page.
            # Stats from before the mod was installed have no such record. For those, an offline-mode UUID can only
            # be a bot on an online-mode server, where real players always have Mojang UUIDs.
            # auto = true when online-mode=true in server.properties. Set true behind an online-mode proxy
            # (Velocity, BungeeCord); set false if real players use offline-mode accounts.
            bots.offline-uuids-are-bots=auto
            """;

    public static ModConfig defaults()
    {
        return fromProperties(new Properties());
    }

    /** Loads the config, creating it with defaults and comments if it does not exist yet. */
    public static ModConfig load(Path configDirectory) throws IOException
    {
        Path file = configDirectory.resolve(FILE_NAME);
        if(!Files.exists(file))
        {
            Files.createDirectories(configDirectory);
            Files.writeString(file, DEFAULT_FILE, StandardCharsets.UTF_8);
        }

        Properties properties = new Properties();
        try(Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8))
        {
            properties.load(reader);
        }
        return fromProperties(properties);
    }

    static ModConfig fromProperties(Properties p)
    {
        return new ModConfig(
                intValue(p, "web.port", 8124, 1, 65535),
                p.getProperty("web.bind-address", "").strip(),
                booleanValue(p, "web.trust-proxy", false),
                booleanValue(p, "web.http-warnings", true),
                booleanValue(p, "https.enabled", false),
                p.getProperty("https.certificate", "").strip(),
                p.getProperty("https.private-key", "").strip(),
                intValue(p, "stats.refresh-interval-seconds", 10, 1, 3600),
                intValue(p, "profiles.recheck-days", 7, 1, 3650),
                intValue(p, "profiles.api-delay-ms", 1000, 200, 3_600_000),
                autoBooleanValue(p, "bots.offline-uuids-are-bots"));
    }

    /** Resolves {@code bots.offline-uuids-are-bots}: "auto" follows the server's online-mode setting. */
    public boolean offlineUuidsAreBots(boolean serverOnlineMode)
    {
        return offlineUuidsAreBots == null ? serverOnlineMode : offlineUuidsAreBots;
    }

    /** true, false, or null for "auto" (also when missing). */
    private static Boolean autoBooleanValue(Properties p, String key)
    {
        String raw = p.getProperty(key);
        if(raw == null || raw.isBlank() || raw.strip().equalsIgnoreCase("auto"))
        {
            return null;
        }
        return booleanValue(p, key, false);
    }

    private static int intValue(Properties p, String key, int defaultValue, int min, int max)
    {
        String raw = p.getProperty(key);
        if(raw == null || raw.isBlank())
        {
            return defaultValue;
        }
        try
        {
            int value = Integer.parseInt(raw.strip());
            if(value < min || value > max)
            {
                throw new IllegalArgumentException(key + " must be between " + min + " and " + max + ", got " + value);
            }
            return value;
        }
        catch(NumberFormatException e)
        {
            throw new IllegalArgumentException(key + " must be a whole number, got '" + raw.strip() + "'");
        }
    }

    private static boolean booleanValue(Properties p, String key, boolean defaultValue)
    {
        String raw = p.getProperty(key);
        if(raw == null || raw.isBlank())
        {
            return defaultValue;
        }
        return switch(raw.strip().toLowerCase())
        {
            case "true", "yes", "on" -> true;
            case "false", "no", "off" -> false;
            default -> throw new IllegalArgumentException(key + " must be true or false, got '" + raw.strip() + "'");
        };
    }
}
