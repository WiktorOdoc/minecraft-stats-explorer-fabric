package com.wt.mse.web;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import com.wt.mse.auth.AuthService;
import com.wt.mse.config.ModConfig;
import com.wt.mse.model.Player;
import com.wt.mse.profile.PlayerKind;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.profile.SkinService;
import com.wt.mse.services.StatPresentationService;
import com.wt.mse.stats.StatsRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

/**
 * Serves the stats page and its JSON API on its own port. Every request has its own virtual thread and a time limit
 * (see {@link RequestExecutor}); only a few at a time may do CPU-heavy work, to leave the cores to the game.
 *
 * <p>The page's files (HTML, JS, CSS) are public; every {@code /api/} endpoint except session, login and logout
 * requires a valid session while a password is set.
 */
public class WebServer
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");

    private static final String SESSION_COOKIE = "mse_session";
    private static final int MAX_BODY_BYTES = 4096;
    private static final long SNAPSHOT_WAIT_MS = 5_000;
    private static final int MAX_REQUESTS = 256;
    private static final int MAX_BUSY_REQUESTS = 4;
    private static final int GZIP_MIN_BYTES = 1024;
    private static final String JSON_TYPE = "application/json; charset=utf-8";
    /** Some proxies (IIS) add the visitor's port, which differs on every connection. */
    private static final Pattern ADDRESS_WITH_PORT = Pattern.compile("^\\[(.+)]:\\d+$|^([^:]+):\\d+$");
    private static final String HEADS_PATH = "/heads/";
    private static final String BODIES_PATH = "/bodies/";
    private static final String CONTENT_SECURITY_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";

    /**
     * The page's files in {@code src/main/resources/web}, served at the same paths. A jar's folders cannot be listed
     * reliably, so every file is named here; a test checks that none is missing.
     */
    static final List<String> WEB_FILES = List.of(
            "index.html",
            "app.js",
            "components/api.js",
            "components/categoryView.js",
            "components/dom.js",
            "components/format.js",
            "components/login.js",
            "components/marking.js",
            "components/player.js",
            "components/playersView.js",
            "components/profileView.js",
            "components/routing.js",
            "components/state.js",
            "components/statView.js",
            "components/table.js",
            "components/ticking.js",
            "styles/base.css",
            "styles/layout.css",
            "styles/login.css",
            "styles/players.css",
            "styles/profile.css",
            "styles/table.css");

    private record StaticFile(byte[] content, String contentType) {}

    private final Gson gson = new Gson();
    private final ModConfig config;
    private final SSLContext sslContext;
    private final StatsRepository stats;
    private final ProfileService profiles;
    private final SkinService skins;
    private final AuthService auth;
    private final StatPresentationService presentation;
    private final long sessionLifetimeSeconds;
    private final Map<String, StaticFile> staticFiles = new HashMap<>();

    private HttpServer server;
    private final Semaphore cpuSlots = new Semaphore(MAX_BUSY_REQUESTS);
    private final long snapshotWaitMs;
    private RequestExecutor executor;

    public WebServer(ModConfig config, SSLContext sslContext, StatsRepository stats, ProfileService profiles,
                     SkinService skins, AuthService auth, StatPresentationService presentation, long sessionLifetimeSeconds)
    {
        this.skins = skins;
        this.config = config;
        this.sslContext = sslContext;
        this.stats = stats;
        this.profiles = profiles;
        this.auth = auth;
        this.presentation = presentation;
        this.sessionLifetimeSeconds = sessionLifetimeSeconds;
        // Give up waiting for a lagging server early enough to still send the previous stats before the timeout.
        this.snapshotWaitMs = Math.min(SNAPSHOT_WAIT_MS, TimeUnit.SECONDS.toMillis(config.requestTimeoutSeconds()) * 3 / 4);
    }

    public void start() throws IOException
    {
        for(String file : WEB_FILES)
        {
            staticFiles.put(file.equals("index.html") ? "/" : "/" + file, loadResource("/web/" + file, contentType(file)));
        }
        staticFiles.put("/favicon.png", loadResource("/assets/stats-explorer/icon.png", "image/png"));

        InetSocketAddress address = config.bindAddress().isEmpty()
                ? new InetSocketAddress(config.port())
                : new InetSocketAddress(config.bindAddress(), config.port());

        if(sslContext != null)
        {
            HttpsServer httpsServer = HttpsServer.create(address, 0);
            httpsServer.setHttpsConfigurator(new HttpsConfigurator(sslContext));
            server = httpsServer;
        }
        else
        {
            server = HttpServer.create(address, 0);
        }

        executor = new RequestExecutor(TimeUnit.SECONDS.toMillis(config.requestTimeoutSeconds()), MAX_REQUESTS);
        server.setExecutor(executor);
        server.createContext("/", exchange ->
        {
            handle(exchange);
            if(Thread.currentThread().isInterrupted())
            {
                // The JDK forgets a connection that broke only if the handler throws; otherwise it keeps it forever.
                throw new InterruptedIOException("Request timed out");
            }
        });
        server.start();

        LOGGER.info("[stats-explorer] Stats Explorer page available at {}://{}:{}/", isHttps() ? "https" : "http",
                config.bindAddress().isEmpty() ? "<server-address>" : config.bindAddress(), config.port());
    }

    public void stop()
    {
        if(server != null)
        {
            server.stop(0);
            server = null;
        }
        if(executor != null)
        {
            executor.shutdown();
            executor = null;
        }
    }

    public boolean isHttps()
    {
        return sslContext != null;
    }

    /** The port actually listened on (differs from the config only when it asks for port 0, as tests do). */
    public int port()
    {
        return server.getAddress().getPort();
    }

    // ---- routing ----

    private void handle(HttpExchange exchange) throws IOException
    {
        try
        {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();

            if(path.equals("/index.html"))
            {
                path = "/";
            }

            StaticFile file = staticFiles.get(path);
            if(file != null)
            {
                if(requireMethod(exchange, method, "GET"))
                {
                    send(exchange, 200, file.contentType(), file.content(), "no-cache");
                }
                return;
            }

            switch(path)
            {
                case "/api/session" -> { if(requireMethod(exchange, method, "GET")) handleSession(exchange); }
                case "/api/login" -> { if(requireMethod(exchange, method, "POST")) handleLogin(exchange); }
                case "/api/logout" -> { if(requireMethod(exchange, method, "POST")) handleLogout(exchange); }
                case "/api/mark" ->
                {
                    if(requireMethod(exchange, method, "POST") && requireSession(exchange))
                    {
                        handleMark(exchange);
                    }
                }
                case "/api/ogname" ->
                {
                    if(requireMethod(exchange, method, "POST") && requireSession(exchange))
                    {
                        handleOgName(exchange);
                    }
                }
                // Not "/api/stat": ad blockers' tracker lists (EasyPrivacy) block any URL containing "/api/stat?".
                case "/api/category", "/api/ranking", "/api/players", "/api/player" ->
                {
                    if(requireMethod(exchange, method, "GET") && requireSession(exchange))
                    {
                        handleData(exchange, path);
                    }
                }
                default ->
                {
                    if(path.startsWith(HEADS_PATH) || path.startsWith(BODIES_PATH))
                    {
                        if(requireMethod(exchange, method, "GET") && requireSession(exchange))
                        {
                            handleSkinImage(exchange, path);
                        }
                        return;
                    }
                    sendError(exchange, 404, "Not found");
                }
            }
        }
        catch(IOException e)
        {
            // Timed out, or the visitor went away. Nothing to report, and the JDK closes the connection on a throw.
            LOGGER.debug("[stats-explorer] Connection lost while handling {}: {}", exchange.getRequestURI().getPath(), e.toString());
            throw e;
        }
        catch(Exception e)
        {
            LOGGER.error("[stats-explorer] Error while handling {}", exchange.getRequestURI().getPath(), e);
            try
            {
                sendError(exchange, 500, "Internal server error");
            }
            catch(IOException | RuntimeException ignored)
            {
                // the response may already have started; nothing more to do
            }
        }
        finally
        {
            exchange.close(); // not try(exchange): that closes before the catch can send the 500
        }
    }

    private boolean requireMethod(HttpExchange exchange, String method, String expected) throws IOException
    {
        if(expected.equals(method))
        {
            return true;
        }
        exchange.getResponseHeaders().set("Allow", expected);
        sendError(exchange, 405, "Method not allowed");
        return false;
    }

    private boolean requireSession(HttpExchange exchange) throws IOException
    {
        if(auth.isAuthorized(sessionToken(exchange)))
        {
            return true;
        }
        sendError(exchange, 401, "Login required");
        return false;
    }

    // ---- auth endpoints ----

    private void handleSession(HttpExchange exchange) throws IOException
    {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authRequired", auth.isPasswordSet());
        body.put("authenticated", auth.isAuthorized(sessionToken(exchange)));
        body.put("refreshSeconds", config.refreshIntervalSeconds());
        body.put("secure", isSecure(exchange));
        body.put("httpWarnings", config.httpWarnings());
        sendJson(exchange, 200, body);
    }

    private void handleLogin(HttpExchange exchange) throws IOException
    {
        JsonObject request = readJson(exchange);
        if(request == null)
        {
            return;
        }
        String password = stringField(request, "password");
        if(password == null)
        {
            sendError(exchange, 400, "Expected {\"password\": \"...\"}");
            return;
        }

        switch(auth.login(clientIp(exchange), password))
        {
            case AuthService.Success success ->
            {
                long maxAge = Math.max(0, (success.session().expiresAt() - System.currentTimeMillis()) / 1000);
                exchange.getResponseHeaders().add("Set-Cookie", sessionCookie(exchange, success.session().token(), maxAge));
                sendJson(exchange, 200, Map.of("authenticated", true));
            }
            case AuthService.WrongPassword wrong ->
            {
                setRetryAfter(exchange, wrong.retryAfterMs());
                sendJson(exchange, 401, Map.of("error", "Wrong password", "retryAfter", seconds(wrong.retryAfterMs())));
            }
            case AuthService.LockedOut locked ->
            {
                setRetryAfter(exchange, locked.retryAfterMs());
                sendJson(exchange, 429, Map.of("error", "Too many wrong passwords", "retryAfter", seconds(locked.retryAfterMs())));
            }
            case AuthService.Busy _ ->
            {
                setRetryAfter(exchange, 1000);
                sendJson(exchange, 503, Map.of("error", "Busy, try again in a moment", "retryAfter", 1));
            }
            case AuthService.NotRequired _ -> sendJson(exchange, 200, Map.of("authenticated", true));
        }
    }

    private void handleLogout(HttpExchange exchange) throws IOException
    {
        auth.logout(sessionToken(exchange));
        exchange.getResponseHeaders().add("Set-Cookie", sessionCookie(exchange, "", 0));
        sendJson(exchange, 200, Map.of("authenticated", false));
    }

    // ---- editing ----

    /** {@code {"uuid": "...", "kind": "BOT" or "PLAYER"}}, the same as /mse markbot and /mse markplayer. */
    private void handleMark(HttpExchange exchange) throws IOException
    {
        if(!config.allowEditing())
        {
            sendError(exchange, 403, "Editing is turned off");
            return;
        }
        JsonObject request = readJson(exchange);
        if(request == null)
        {
            return;
        }

        UUID uuid;
        PlayerKind kind;
        try
        {
            uuid = UUID.fromString(Objects.requireNonNullElse(stringField(request, "uuid"), ""));
            kind = PlayerKind.valueOf(Objects.requireNonNullElse(stringField(request, "kind"), ""));
        }
        catch(IllegalArgumentException e)
        {
            sendError(exchange, 400, "Expected a uuid, and BOT or PLAYER as kind");
            return;
        }

        StatsRepository.Snapshot snapshot = stats.current();
        if(snapshot == null || snapshot.players().stream().noneMatch(player -> player.getUUID().equals(uuid)))
        {
            sendError(exchange, 404, "No such player"); // or anyone could fill profiles.json with made-up UUIDs
            return;
        }

        if(kind == PlayerKind.BOT)
        {
            profiles.markBot(uuid);
        }
        else
        {
            profiles.markPlayer(uuid);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("kind", profiles.kind(uuid));
        body.put("skin", headFor(uuid)); // a player without a skin gets Steve, a bot the robot
        sendJson(exchange, 200, body);
    }

    /** Longest OG name accepted, in characters. Minecraft names have at most 16; this leaves room for notes. */
    static final int MAX_OG_NAME = 32;

    /** {@code {"uuid": "...", "name": "..."}}: sets the name the player was known by. An empty name removes it. */
    private void handleOgName(HttpExchange exchange) throws IOException
    {
        if(!config.allowEditing())
        {
            sendError(exchange, 403, "Editing is turned off");
            return;
        }
        JsonObject request = readJson(exchange);
        if(request == null)
        {
            return;
        }

        String name = stringField(request, "name");
        if(!isValidOgName(name))
        {
            sendError(exchange, 400, "Expected a name of at most " + MAX_OG_NAME + " letters, digits, symbols or spaces");
            return;
        }
        StatsRepository.Snapshot snapshot = stats.current();
        Player player = snapshot == null ? null : findPlayer(snapshot, stringField(request, "uuid"));
        if(player == null)
        {
            sendError(exchange, 404, "No such player"); // or anyone could fill profiles.json with made-up UUIDs
            return;
        }

        profiles.setOgName(player.getUUID(), name);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ogName", profiles.getOgName(player.getUUID())); // a JSON null when removed
        sendJson(exchange, 200, body);
    }

    /**
     * At most {@link #MAX_OG_NAME} characters once trimmed, and only visible ones and spaces: no line breaks or other
     * control characters, no invisible formatting ones (zero-width spaces, right-to-left overrides that would flip the
     * text around it), no private-use or unassigned ones and no broken surrogate pairs. Empty is allowed: it removes
     * the name.
     */
    static boolean isValidOgName(String name)
    {
        if(name == null)
        {
            return false;
        }
        String trimmed = name.strip();
        return trimmed.codePointCount(0, trimmed.length()) <= MAX_OG_NAME && name.codePoints().allMatch(c -> switch(Character.getType(c))
        {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
                 Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false;
            default -> true;
        });
    }

    // ---- data endpoints ----

    private void handleData(HttpExchange exchange, String path) throws IOException
    {
        StatsRepository.Snapshot snapshot = stats.awaitFresh(snapshotWaitMs);
        if(snapshot == null)
        {
            setRetryAfter(exchange, 2000);
            sendJson(exchange, 503, Map.of("error", "Stats are still loading", "loading", true));
            return;
        }

        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String category = query.get(path.equals("/api/category") ? "name" : "category");
        String stat = query.get("key");
        Player profilePlayer = null;
        switch(path)
        {
            case "/api/category", "/api/ranking" ->
            {
                boolean ranking = path.equals("/api/ranking");
                if(category == null || !Player.isCategory(category)
                        || (ranking && (stat == null || stat.isEmpty() || stat.length() > 256)))
                {
                    sendError(exchange, 400, ranking ? "Unknown category or statistic" : "Unknown category");
                    return;
                }
            }
            case "/api/player" ->
            {
                profilePlayer = findPlayer(snapshot, query.get("uuid"));
                if(profilePlayer == null)
                {
                    sendError(exchange, 404, "No such player");
                    return;
                }
            }
            default -> { } // the players list takes no parameters
        }

        byte[] json;
        acquireCpuSlot();
        try
        {
            json = dataJson(snapshot, path, category, stat, profilePlayer, query);
        }
        finally
        {
            cpuSlots.release();
        }
        send(exchange, 200, JSON_TYPE, json, "no-store"); // not while holding a slot: the visitor may read slowly
    }

    /** The player with stats with this UUID, or null. */
    private static Player findPlayer(StatsRepository.Snapshot snapshot, String uuid)
    {
        try
        {
            UUID wanted = UUID.fromString(Objects.requireNonNullElse(uuid, ""));
            return snapshot.players().stream().filter(player -> player.getUUID().equals(wanted)).findFirst().orElse(null);
        }
        catch(IllegalArgumentException e)
        {
            return null;
        }
    }

    /** @param profilePlayer the player whose profile is asked for ({@code /api/player}), otherwise null */
    private byte[] dataJson(StatsRepository.Snapshot snapshot, String path, String category, String stat,
                            Player profilePlayer, Map<String, String> query)
    {
        boolean includeBots = !"0".equals(query.get("bots"));

        // With bots hidden they are left out before anything is computed, so records and totals are players-only.
        // A profile always includes its own player, even a bot.
        List<Player> allPlayers = snapshot.players();
        List<Player> players = new ArrayList<>(allPlayers.size());
        int botCount = 0;
        for(Player player : allPlayers)
        {
            boolean bot = profiles.kind(player.getUUID()) == PlayerKind.BOT;
            if(bot)
            {
                botCount++;
            }
            if(includeBots || !bot || player == profilePlayer)
            {
                players.add(player);
            }
        }
        Function<UUID, StatPresentationService.PlayerInfo> info = uuid -> new StatPresentationService.PlayerInfo(
                profiles.getName(uuid), profiles.kind(uuid), headFor(uuid), profiles.getOgName(uuid));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("updated", snapshot.createdAt());
        body.put("now", System.currentTimeMillis()); // with "updated": the snapshot's age, free of clock differences
        body.put("players", allPlayers.size() - botCount);
        body.put("bots", botCount);
        body.put("online", snapshot.online().size());

        if(!path.equals("/api/category"))
        {
            body.put("editing", config.allowEditing()); // not in the session, so open pages notice a change
            body.put("onlinePlayers", snapshot.online().stream().map(Object::toString).toList());
        }
        switch(path)
        {
            case "/api/players" -> body.put("rows", presentation.getPlayerSummaries(players, info));
            case "/api/ranking" -> body.put("view", presentation.getPlayerData(category, stat, players, info));
            case "/api/player" ->
            {
                UUID uuid = profilePlayer.getUUID();
                StatPresentationService.PlayerInfo playerInfo = info.apply(uuid);
                body.put("profile", presentation.getPlayerProfile(profilePlayer, players, playerInfo, config.notableStats()));
                // The front view uses the same skin as the head; the slim model only belongs to the player's own skin.
                ProfileService.CachedProfile cached = profiles.getCached(uuid);
                body.put("slim", profiles.getSkin(uuid) != null && cached != null && cached.slim());
                boolean mojang = ProfileService.isMojangUuid(uuid);
                body.put("mojang", mojang);
                // When the name (and with it the skin) was last confirmed. Bots without a Mojang account have no
                // name to confirm, so they get none.
                if(cached != null && cached.lastChecked() > 0 && (mojang || playerInfo.kind() != PlayerKind.BOT))
                {
                    body.put("checked", cached.lastChecked());
                }
            }
            default ->
            {
                body.put("category", category);
                body.put("rows", presentation.generateData(category, players, info));
            }
        }

        return gson.toJson(body).getBytes(StandardCharsets.UTF_8);
    }

    private void acquireCpuSlot() throws InterruptedIOException
    {
        try
        {
            cpuSlots.acquire();
        }
        catch(InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Timed out waiting for a free CPU slot");
        }
    }

    /** The hash of the player's skin, or of the classic Steve if they have none. Null until that head is loaded. */
    private String headFor(UUID uuid)
    {
        String hash = profiles.getSkin(uuid);
        if(hash == null && profiles.hasNoSkin(uuid))
        {
            hash = SkinService.CLASSIC_STEVE;
        }
        return hash != null && skins.head(hash) != null ? hash : null;
    }

    /**
     * {@code /heads/<texture hash>.png}: the 8×8 head of a skin; {@code /bodies/<texture hash>.png} and
     * {@code /bodies/<texture hash>-slim.png}: its 16×32 front view. A hash's images never change.
     */
    private void handleSkinImage(HttpExchange exchange, String path) throws IOException
    {
        boolean head = path.startsWith(HEADS_PATH);
        String file = path.substring(head ? HEADS_PATH.length() : BODIES_PATH.length());
        String name = file.endsWith(".png") ? file.substring(0, file.length() - 4) : "";
        byte[] image;
        if(head)
        {
            image = skins.head(name); // null for anything that is not a valid, loaded hash
        }
        else
        {
            boolean slim = name.endsWith("-slim");
            acquireCpuSlot(); // drawn from the skin file on every request
            try
            {
                image = skins.body(slim ? name.substring(0, name.length() - "-slim".length()) : name, slim);
            }
            finally
            {
                cpuSlots.release();
            }
        }
        if(image == null)
        {
            sendError(exchange, 404, "Not found");
            return;
        }
        send(exchange, 200, "image/png", image, "private, max-age=31536000, immutable");
    }

    // ---- helpers ----

    /**
     * The request's JSON object (empty if it is none), or null after sending an error. Insisting on application/json
     * also keeps other websites out: browsers do not send that type to another site without asking it first.
     */
    private JsonObject readJson(HttpExchange exchange) throws IOException
    {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if(contentType == null || !contentType.toLowerCase().startsWith("application/json"))
        {
            sendError(exchange, 415, "Expected application/json");
            return null;
        }

        byte[] raw = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if(raw.length > MAX_BODY_BYTES)
        {
            sendError(exchange, 413, "Request too large");
            return null;
        }

        try
        {
            if(JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)) instanceof JsonObject object)
            {
                return object;
            }
        }
        catch(JsonParseException e)
        {
            // handled like a missing field
        }
        return new JsonObject();
    }

    private static String stringField(JsonObject object, String key)
    {
        return object.get(key) instanceof JsonPrimitive value && value.isString() ? value.getAsString() : null;
    }

    private String sessionToken(HttpExchange exchange)
    {
        List<String> cookieHeaders = exchange.getRequestHeaders().get("Cookie");
        if(cookieHeaders == null)
        {
            return null;
        }
        for(String header : cookieHeaders)
        {
            for(String cookie : header.split(";"))
            {
                String trimmed = cookie.strip();
                if(trimmed.startsWith(SESSION_COOKIE + "="))
                {
                    return trimmed.substring(SESSION_COOKIE.length() + 1);
                }
            }
        }
        return null;
    }

    private String sessionCookie(HttpExchange exchange, String token, long maxAgeSeconds)
    {
        return SESSION_COOKIE + "=" + token + "; Path=/; Max-Age=" + Math.min(maxAgeSeconds, sessionLifetimeSeconds)
                + "; HttpOnly; SameSite=Strict" + (isSecure(exchange) ? "; Secure" : "");
    }

    /** True if the browser reached us over HTTPS, directly or through a trusted reverse proxy. */
    private boolean isSecure(HttpExchange exchange)
    {
        if(isHttps())
        {
            return true;
        }
        if(config.trustProxy())
        {
            String proto = exchange.getRequestHeaders().getFirst("X-Forwarded-Proto");
            return proto != null && proto.strip().equalsIgnoreCase("https");
        }
        return false;
    }

    private String clientIp(HttpExchange exchange)
    {
        if(config.trustProxy())
        {
            // The proxy adds the address it saw last: at the end of the line (nginx) or as a line of its own (HAProxy).
            // Everything before that comes from the visitor and can be forged.
            List<String> lines = exchange.getRequestHeaders().get("X-Forwarded-For");
            if(lines != null)
            {
                String line = lines.getLast();
                String last = line.substring(line.lastIndexOf(',') + 1).strip();
                if(!last.isEmpty())
                {
                    return ADDRESS_WITH_PORT.matcher(last).replaceFirst("$1$2");
                }
            }
        }
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    private static Map<String, String> parseQuery(String rawQuery)
    {
        Map<String, String> result = new HashMap<>();
        if(rawQuery == null || rawQuery.isEmpty())
        {
            return result;
        }
        for(String pair : rawQuery.split("&"))
        {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            try
            {
                result.putIfAbsent(URLDecoder.decode(key, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
            }
            catch(IllegalArgumentException e)
            {
                // ignore a malformed parameter
            }
        }
        return result;
    }

    private static long seconds(long millis)
    {
        return (millis + 999) / 1000;
    }

    private static void setRetryAfter(HttpExchange exchange, long millis)
    {
        if(millis > 0)
        {
            exchange.getResponseHeaders().set("Retry-After", Long.toString(seconds(millis)));
        }
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException
    {
        sendJson(exchange, status, Map.of("error", message));
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException
    {
        send(exchange, status, JSON_TYPE, gson.toJson(body).getBytes(StandardCharsets.UTF_8), "no-store");
    }

    private void send(HttpExchange exchange, int status, String contentType, byte[] body, String cacheControl) throws IOException
    {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType);
        headers.set("Cache-Control", cacheControl);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Content-Security-Policy", CONTENT_SECURITY_POLICY);

        if(body.length >= GZIP_MIN_BYTES && acceptsGzip(exchange) && !contentType.startsWith("image/"))
        {
            acquireCpuSlot();
            try
            {
                body = gzip(body);
            }
            finally
            {
                cpuSlots.release();
            }
            headers.set("Content-Encoding", "gzip");
            headers.set("Vary", "Accept-Encoding");
        }

        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if(body.length > 0)
        {
            try(OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
            }
        }
    }

    private static boolean acceptsGzip(HttpExchange exchange)
    {
        String accept = exchange.getRequestHeaders().getFirst("Accept-Encoding");
        return accept != null && accept.toLowerCase().contains("gzip");
    }

    private static byte[] gzip(byte[] data) throws IOException
    {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(data.length / 4);
        try(GZIPOutputStream out = new GZIPOutputStream(buffer))
        {
            out.write(data);
        }
        return buffer.toByteArray();
    }

    private static String contentType(String file)
    {
        if(file.endsWith(".html")) return "text/html; charset=utf-8";
        if(file.endsWith(".js")) return "text/javascript; charset=utf-8"; // modules load only with a JavaScript type
        if(file.endsWith(".css")) return "text/css; charset=utf-8";
        throw new IllegalArgumentException("No content type for " + file);
    }

    private static StaticFile loadResource(String path, String contentType) throws IOException
    {
        try(InputStream in = WebServer.class.getResourceAsStream(path))
        {
            if(in == null)
            {
                throw new IOException("Missing resource " + path + " in the mod jar");
            }
            return new StaticFile(in.readAllBytes(), contentType);
        }
    }
}
