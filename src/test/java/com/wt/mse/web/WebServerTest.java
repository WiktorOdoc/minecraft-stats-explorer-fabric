package com.wt.mse.web;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wt.mse.auth.AuthService;
import com.wt.mse.auth.LoginRateLimiter;
import com.wt.mse.auth.PasswordStore;
import com.wt.mse.auth.SessionStore;
import com.wt.mse.config.ModConfig;
import com.wt.mse.profile.NicknameService;
import com.wt.mse.profile.OnlineProfile;
import com.wt.mse.profile.SkinService;
import com.wt.mse.profile.SkinServiceTest;
import com.wt.mse.profile.PlayerKind;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.services.PlayerStatsParser;
import com.wt.mse.services.StatFormattingService;
import com.wt.mse.services.StatPresentationService;
import com.wt.mse.services.StatsFileService;
import com.wt.mse.stats.LiveStatsSource;
import com.wt.mse.stats.StatsRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Starts the real web server on a random port and talks to it over HTTP(S), without Minecraft. */
class WebServerTest {
    private static final UUID ALEX = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID STEVE = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final String STEVE_SKIN = "5e5e5e5e5e5e5e5e5e5e5e5e5e5e5e5e";
    private static final OnlineProfile STEVE_ONLINE = new OnlineProfile("Steve", Base64.getEncoder().encodeToString(
            ("{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + STEVE_SKIN + "\"}}}").getBytes()));

    @TempDir
    Path dir;

    private WebServer webServer;
    private ProfileService profiles;
    private boolean editing;
    private StatsRepository stats;
    private SkinService skins;
    private final CopyOnWriteArrayList<String> downloads = new CopyOnWriteArrayList<>();
    private AuthService auth;
    private HttpClient client = HttpClient.newHttpClient();
    private String base;

    private void start(boolean https) throws Exception {
        start(https, false);
    }

    private void start(boolean https, boolean trustProxy) throws Exception {
        Path statsDir = Files.createDirectories(dir.resolve("stats"));
        Files.writeString(statsDir.resolve(ALEX + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":10,\"minecraft:walk_one_cm\":123456}}}");
        Files.writeString(statsDir.resolve(STEVE + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":30}}}");

        profiles = new ProfileService(dir.resolve("profiles.json"),
                uuid -> new NicknameService.Failed(false), 1000, 1000, System::currentTimeMillis, true);
        profiles.load();
        profiles.addUnconfirmedNames(Map.of(ALEX, "Alex"));
        profiles.recordJoin(STEVE, STEVE_ONLINE, true); // Steve is a bot
        // Steve is online: his live stats replace his file.
        com.wt.mse.model.Player liveSteve = new com.wt.mse.model.Player(STEVE);
        liveSteve.put("custom", "minecraft:jump", 31);
        LiveStatsSource live = background -> CompletableFuture.completedFuture(new LiveStatsSource.Capture(
                Map.of(STEVE, liveSteve), Map.of(STEVE, STEVE_ONLINE)));
        stats = new StatsRepository(statsDir, live, new StatsFileService(), new PlayerStatsParser(),
                UnaryOperator.identity(), 10_000,
                System::currentTimeMillis, profiles::track);

        auth = new AuthService(new PasswordStore(dir.resolve("auth.properties")),
                new SessionStore(dir.resolve("sessions.json"), 90L * 24 * 3600 * 1000, System::currentTimeMillis),
                new LoginRateLimiter(3, 10_000, 3_600_000), System::currentTimeMillis, 1_000);

        SSLContext ssl = https ? TlsContextFactory.selfSigned(dir.resolve("https")) : null;
        ModConfig config = new ModConfig(0, "127.0.0.1", trustProxy, true, 3, editing, https, "", "", 10, 7, 1000, null, 10, 60);
        skins = new SkinService(dir.resolve("skins"), hash -> {
                    downloads.add(hash);
                    return SkinServiceTest.skinPng(64, 0xFFFF0000, 0);
                }, 0, System::currentTimeMillis);
        skins.start();
        profiles.setSkinListener(skins::request);
        webServer = new WebServer(config, ssl, stats, profiles, skins, auth,
                new StatPresentationService(new StatFormattingService()), 90L * 24 * 3600);
        webServer.start();
        base = (https ? "https" : "http") + "://127.0.0.1:" + webServer.port();
    }

    @AfterEach
    void stop() {
        if (webServer != null) webServer.stop();
        if (stats != null) stats.close();
        if (skins != null) skins.stop();
    }

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).GET();
        if (cookie != null) request.header("Cookie", cookie);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> login(String password) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + "/api/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"password\":\"" + password + "\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> response) {
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    @Test
    void publicPageServesFilesAndLiveData() throws Exception {
        start(false);

        HttpResponse<String> page = get("/", null);
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("Statistics Explorer"));
        assertTrue(page.headers().firstValue("Content-Security-Policy").isPresent());
        assertEquals(200, get("/app.js", null).statusCode());
        assertEquals(404, get("/../config/stats-explorer/auth.properties", null).statusCode());

        JsonObject session = json(get("/api/session", null));
        assertFalse(session.get("authRequired").getAsBoolean());
        assertTrue(session.get("httpWarnings").getAsBoolean());

        JsonObject category = json(get("/api/category?name=custom", null));
        assertEquals(1, category.get("online").getAsInt());
        JsonObject jump = category.getAsJsonArray("rows").asList().stream().map(e -> e.getAsJsonObject())
                .filter(row -> row.get("key").getAsString().equals("minecraft:jump")).findFirst().orElseThrow();
        assertEquals(31, jump.get("max").getAsInt());     // Steve's live value, not his file's 30
        assertEquals(41, jump.get("total").getAsInt());
        assertEquals("Steve", jump.getAsJsonObject("holder").get("name").getAsString());

        JsonObject walk = json(get("/api/ranking?category=custom&key=minecraft%3Awalk_one_cm", null)).getAsJsonObject("view");
        assertEquals("DISTANCE", walk.get("type").getAsString());
        assertEquals("1 km, 234 m, 56 cm", walk.get("totalFormatted").getAsString());

        assertEquals("BOT", jump.getAsJsonObject("holder").get("kind").getAsString());
        assertEquals(1, category.get("players").getAsInt());
        assertEquals(1, category.get("bots").getAsInt());

        // Bots hidden: the record and total are recomputed from real players only.
        JsonObject withoutBots = json(get("/api/category?name=custom&bots=0", null));
        JsonObject playerJump = withoutBots.getAsJsonArray("rows").asList().stream().map(e -> e.getAsJsonObject())
                .filter(row -> row.get("key").getAsString().equals("minecraft:jump")).findFirst().orElseThrow();
        assertEquals(10, playerJump.get("max").getAsInt());
        assertEquals(10, playerJump.get("total").getAsInt());
        assertEquals("Alex", playerJump.getAsJsonObject("holder").get("name").getAsString());
        assertEquals(1, json(get("/api/ranking?category=custom&key=jump&bots=0", null))
                .getAsJsonObject("view").getAsJsonArray("rows").size());

        // Players list: non-zero stats and the stat with the largest share of its total.
        JsonObject playerList = json(get("/api/players", null));
        assertEquals(STEVE.toString(), playerList.getAsJsonArray("onlinePlayers").get(0).getAsString());
        Map<String, JsonObject> summaries = new java.util.HashMap<>();
        playerList.getAsJsonArray("rows").forEach(e -> summaries.put(e.getAsJsonObject().get("uuid").getAsString(), e.getAsJsonObject()));
        assertEquals(2, summaries.get(ALEX.toString()).get("stats").getAsInt());
        assertEquals("minecraft:walk_one_cm", summaries.get(ALEX.toString()).getAsJsonObject("dominant").get("key").getAsString());
        JsonObject steveDominant = summaries.get(STEVE.toString()).getAsJsonObject("dominant");
        assertEquals("minecraft:jump", steveDominant.get("key").getAsString());
        assertEquals(31, steveDominant.get("value").getAsInt());
        assertEquals(41, steveDominant.get("total").getAsInt());
        assertEquals(1, json(get("/api/players?bots=0", null)).getAsJsonArray("rows").size());

        // A profile: Alex holds the walking record, not the jump one.
        JsonObject alexProfile = json(get("/api/player?uuid=" + ALEX, null)).getAsJsonObject("profile");
        assertEquals("Alex", alexProfile.get("name").getAsString());
        assertEquals(1, alexProfile.get("records").getAsInt());
        assertEquals(1, alexProfile.getAsJsonArray("rows").size()); // jump is outside the top 10%
        // A category's tab has all of them.
        assertEquals(2, json(get("/api/player?uuid=" + ALEX + "&category=custom", null)).getAsJsonObject("profile").getAsJsonArray("rows").size());
        assertEquals(400, get("/api/player?uuid=" + ALEX + "&category=nope", null).statusCode());
        JsonObject alexPage = json(get("/api/player?uuid=" + ALEX, null));
        assertTrue(alexPage.get("mojang").getAsBoolean());
        assertFalse(alexPage.has("checked")); // Alex's name is from usercache.json, never confirmed
        assertFalse(alexProfile.has("ogName")); // left out until one is set
        assertEquals(10, alexPage.get("pageSize").getAsInt());
        // A bot's profile with bots hidden still compares the bot with everyone (see aBotsProfileIgnoresHiddenBots).
        assertEquals(2, json(get("/api/player?uuid=" + STEVE + "&bots=0", null)).getAsJsonObject("profile").get("players").getAsInt());
        assertEquals(404, get("/api/player?uuid=" + UUID.randomUUID(), null).statusCode());
        assertEquals(404, get("/api/player?uuid=nope", null).statusCode());

        assertEquals(400, get("/api/category?name=nope", null).statusCode());
        assertEquals(200, login("anything").statusCode()); // login is a no-op without a password
        assertEquals(405, client.send(HttpRequest.newBuilder(URI.create(base + "/api/category?name=custom"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void servesEveryFileOfThePage() throws Exception {
        Path webDir = Path.of("src/main/resources/web");
        java.util.List<String> onDisk;
        try (var files = Files.walk(webDir)) {
            onDisk = files.filter(Files::isRegularFile)
                    .map(file -> webDir.relativize(file).toString().replace('\\', '/'))
                    .sorted().toList();
        }
        assertEquals(onDisk, WebServer.WEB_FILES.stream().sorted().toList(),
                "WebServer.WEB_FILES must list exactly the files in " + webDir);

        start(false);
        for (String file : WebServer.WEB_FILES) {
            HttpResponse<String> response = get(file.equals("index.html") ? "/" : "/" + file, null);
            assertEquals(200, response.statusCode(), file);
            String type = response.headers().firstValue("Content-Type").orElse("");
            assertTrue(type.startsWith(file.endsWith(".js") ? "text/javascript" : file.endsWith(".css") ? "text/css" : "text/html"),
                    file + " served as " + type);
        }
    }

    @Test
    void servesHeadsOnceTheSkinIsDownloaded() throws Exception {
        start(false);

        // The first request starts the download; until it is done the API sends no skin, so the page shows none.
        JsonObject first = json(get("/api/ranking?category=custom&key=jump", null));
        JsonObject steveRow = first.getAsJsonObject("view").getAsJsonArray("rows").asList().stream()
                .map(e -> e.getAsJsonObject()).filter(row -> row.get("uuid").getAsString().equals(STEVE.toString())).findFirst().orElseThrow();
        assertTrue(steveRow.get("skin") == null || steveRow.get("skin").isJsonNull()
                || steveRow.get("skin").getAsString().equals(STEVE_SKIN));

        long deadline = System.currentTimeMillis() + 5000;
        while (get("/heads/" + STEVE_SKIN + ".png", null).statusCode() != 200) {
            assertTrue(System.currentTimeMillis() < deadline, "head was never ready");
            Thread.sleep(50);
        }
        HttpResponse<byte[]> head = client.send(HttpRequest.newBuilder(URI.create(base + "/heads/" + STEVE_SKIN + ".png")).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals("image/png", head.headers().firstValue("Content-Type").orElseThrow());
        assertTrue(head.headers().firstValue("Cache-Control").orElseThrow().contains("immutable"));
        assertEquals(8, javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(head.body())).getWidth());
        assertTrue(Files.exists(dir.resolve("skins/" + STEVE_SKIN + ".png")));

        JsonObject category = json(get("/api/category?name=custom", null));
        JsonObject jump = category.getAsJsonArray("rows").asList().stream().map(e -> e.getAsJsonObject())
                .filter(row -> row.get("key").getAsString().equals("minecraft:jump")).findFirst().orElseThrow();
        assertEquals(STEVE_SKIN, jump.getAsJsonObject("holder").get("skin").getAsString());

        // The profile's 3D model is drawn from the whole skin file.
        HttpResponse<byte[]> skin = client.send(HttpRequest.newBuilder(URI.create(base + "/skins/" + STEVE_SKIN + ".png")).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, skin.statusCode());
        assertEquals("image/png", skin.headers().firstValue("Content-Type").orElseThrow());
        assertEquals(64, javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(skin.body())).getWidth());
        assertEquals(404, get("/skins/0000000000000000000000.png", null).statusCode());
        assertEquals(404, get("/skins/../profiles.json", null).statusCode());

        assertEquals(404, get("/heads/0000000000000000000000.png", null).statusCode()); // not downloaded yet
        assertEquals(404, get("/heads/../profiles.json", null).statusCode());
        assertEquals(404, get("/heads/NOTAHASH.png", null).statusCode());

        auth.setPassword("pw");
        assertEquals(401, get("/heads/" + STEVE_SKIN + ".png", null).statusCode());
    }

    private String skinInRanking(UUID uuid) throws Exception {
        return json(get("/api/ranking?category=custom&key=jump", null)).getAsJsonObject("view").getAsJsonArray("rows")
                .asList().stream().map(e -> e.getAsJsonObject())
                .filter(row -> row.get("uuid").getAsString().equals(uuid.toString())).findFirst()
                .map(row -> row.has("skin") && !row.get("skin").isJsonNull() ? row.get("skin").getAsString() : null).orElse(null);
    }

    @Test
    void aDeletedAccountIsGrayUntilTheClassicSteveIsDownloaded() throws Exception {
        long now = System.currentTimeMillis();
        Files.writeString(dir.resolve("profiles.json"), "{\"version\":2,\"profiles\":{\"" + ALEX + "\":{\"lastChecked\":"
                + now + ",\"status\":\"NOT_FOUND\",\"skinChecked\":" + now + "}}}");
        start(false);
        assertNull(skinInRanking(ALEX)); // no stand-in while it downloads

        String classic = "1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b";
        skins.request(classic);
        long deadline = System.currentTimeMillis() + 5000;
        while (skins.head(classic) == null) {
            assertTrue(System.currentTimeMillis() < deadline, "head was never ready");
            Thread.sleep(50);
        }
        assertEquals(classic, skinInRanking(ALEX));
        assertEquals(200, get("/heads/" + classic + ".png", null).statusCode());
    }

    @Test
    void headUrlsCannotStartDownloads() throws Exception {
        start(false);
        String hash = "292009a4925b58f02c77dadc3ecef07ea4c7472f64e0fdc32ce5522489362680";
        assertEquals(404, get("/heads/" + hash + ".png", null).statusCode());
        Thread.sleep(300);
        assertEquals(404, get("/heads/" + hash + ".png", null).statusCode());
        assertFalse(downloads.contains(hash));
        assertFalse(Files.exists(dir.resolve("skins/" + hash + ".png")));
    }

    @Test
    void passwordProtectsTheApiButNotThePage() throws Exception {
        start(false);
        auth.setPassword("hunter2");

        assertEquals(200, get("/", null).statusCode());
        assertEquals(401, get("/api/category?name=custom", null).statusCode());
        assertTrue(json(get("/api/session", null)).get("authRequired").getAsBoolean());

        HttpResponse<String> ok = login("hunter2");
        assertEquals(200, ok.statusCode());
        String setCookie = ok.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(setCookie.contains("HttpOnly"));
        assertTrue(setCookie.contains("SameSite=Strict"));
        assertFalse(setCookie.contains("Secure")); // plain HTTP
        String cookie = setCookie.substring(0, setCookie.indexOf(';'));

        assertEquals(200, get("/api/category?name=custom", cookie).statusCode());
        assertTrue(json(get("/api/session", cookie)).get("authenticated").getAsBoolean());

        // Wrong passwords: the third one starts the lockout.
        assertEquals(401, login("a").statusCode());
        assertEquals(401, login("b").statusCode());
        HttpResponse<String> third = login("c");
        assertEquals(401, third.statusCode());
        assertEquals("10", third.headers().firstValue("Retry-After").orElseThrow());
        HttpResponse<String> locked = login("hunter2");
        assertEquals(429, locked.statusCode());

        // Logging out ends the session.
        HttpResponse<String> logout = client.send(HttpRequest.newBuilder(URI.create(base + "/api/logout"))
                .header("Cookie", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, logout.statusCode());
        assertEquals(401, get("/api/category?name=custom", cookie).statusCode());
    }

    /** Raw, because the header lines must arrive exactly as a proxy would send them. */
    private int wrongLogin(String... forwardedFor) throws Exception {
        String body = "{\"password\":\"wrong\"}";
        StringBuilder request = new StringBuilder("POST /api/login HTTP/1.1\r\nHost: x\r\nConnection: close\r\n"
                + "Content-Type: application/json\r\nContent-Length: " + body.length() + "\r\n");
        for (String line : forwardedFor) request.append("X-Forwarded-For: ").append(line).append("\r\n");
        request.append("\r\n").append(body);
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", webServer.port())) {
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(request.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Integer.parseInt(new String(socket.getInputStream().readAllBytes()).substring(9, 12));
        }
    }

    @Test
    void forwardedForCannotBeUsedToAvoidTheLockout() throws Exception {
        start(false, true);
        auth.setPassword("pw");
        // HAProxy keeps the visitor's line and adds its own after it.
        for (int i = 0; i < 3; i++) assertEquals(401, wrongLogin("6.6.6." + i, "203.0.113.5"));
        assertEquals(429, wrongLogin("6.6.6.9", "203.0.113.5"));
        assertEquals(401, wrongLogin("203.0.113.5", "203.0.113.6"), "someone else must not be locked out");
        // nginx appends to the visitor's line.
        for (int i = 0; i < 3; i++) assertEquals(401, wrongLogin("6.6.6." + i + ", 203.0.113.7"));
        assertEquals(429, wrongLogin("6.6.6.9, 203.0.113.7"));
        // IIS adds the visitor's port, which is new on every connection.
        for (int i = 0; i < 3; i++) assertEquals(401, wrongLogin("203.0.113.8:5000" + i));
        assertEquals(429, wrongLogin("203.0.113.8:50009"));
        for (int i = 0; i < 3; i++) assertEquals(401, wrongLogin("[2001:db8::1]:5000" + i));
        assertEquals(429, wrongLogin("[2001:db8::1]:50009"));
        assertEquals(401, wrongLogin("2001:db8::2"), "a plain IPv6 address has no port to remove");
        // An empty header falls back to the connection.
        for (int i = 0; i < 3; i++) assertEquals(401, wrongLogin(","));
        assertEquals(429, wrongLogin(","));
    }

    private HttpResponse<String> mark(String body, String contentType, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/api/mark"))
                .header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) request.header("Cookie", cookie);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> mark(UUID uuid, String kind) throws Exception {
        return mark("{\"uuid\":\"" + uuid + "\",\"kind\":\"" + kind + "\"}", "application/json", null);
    }

    @Test
    void thePageIsReadOnlyUnlessEditingIsAllowed() throws Exception {
        start(false);
        assertFalse(json(get("/api/ranking?category=custom&key=jump", null)).get("editing").getAsBoolean());

        assertEquals(403, mark(ALEX, "BOT").statusCode());
        assertEquals(PlayerKind.PLAYER, profiles.kind(ALEX));
    }

    @Test
    void marksPlayersAsBotsAndBack() throws Exception {
        editing = true;
        start(false);
        JsonObject before = json(get("/api/ranking?category=custom&key=jump", null)); // also loads the stats
        assertTrue(before.get("editing").getAsBoolean());
        assertEquals(1, before.get("bots").getAsInt());

        HttpResponse<String> bot = mark(ALEX, "BOT");
        assertEquals(200, bot.statusCode());
        assertEquals("BOT", json(bot).get("kind").getAsString());
        assertEquals(PlayerKind.BOT, profiles.kind(ALEX));
        // At once, without waiting for the stats to refresh
        JsonObject hidden = json(get("/api/ranking?category=custom&key=jump&bots=0", null));
        assertEquals(2, hidden.get("bots").getAsInt());
        assertEquals(0, hidden.getAsJsonObject("view").getAsJsonArray("rows").size());

        assertEquals(200, mark(STEVE, "PLAYER").statusCode()); // one that joined as a bot
        assertEquals(PlayerKind.PLAYER, profiles.kind(STEVE));
        assertEquals(200, mark(STEVE, "BOT").statusCode());
        assertEquals(PlayerKind.BOT, profiles.kind(STEVE));
    }

    @Test
    void aBotsProfileIgnoresHiddenBots() throws Exception {
        start(false);
        get("/api/players", null); // loads the stats
        profiles.markBot(ALEX); // two bots: with bots hidden, Steve would otherwise be compared with no one else

        JsonObject shown = json(get("/api/player?uuid=" + STEVE, null)).getAsJsonObject("profile");
        JsonObject hidden = json(get("/api/player?uuid=" + STEVE + "&bots=0", null)).getAsJsonObject("profile");
        assertEquals(2, hidden.get("players").getAsInt());
        assertEquals(shown, hidden);

        // A real player's profile still follows the setting.
        profiles.markPlayer(ALEX);
        assertEquals(1, json(get("/api/player?uuid=" + ALEX + "&bots=0", null)).getAsJsonObject("profile")
                .get("players").getAsInt());
        assertEquals(2, json(get("/api/player?uuid=" + ALEX, null)).getAsJsonObject("profile").get("players").getAsInt());
    }

    @Test
    void markingNeedsASessionWhileAPasswordIsSet() throws Exception {
        editing = true;
        start(false);
        auth.setPassword("pw");
        String body = "{\"uuid\":\"" + ALEX + "\",\"kind\":\"BOT\"}";
        assertEquals(401, mark(body, "application/json", null).statusCode());
        assertEquals(PlayerKind.PLAYER, profiles.kind(ALEX));

        String setCookie = login("pw").headers().firstValue("Set-Cookie").orElseThrow();
        String cookie = setCookie.substring(0, setCookie.indexOf(';'));
        get("/api/ranking?category=custom&key=jump", cookie);
        assertEquals(200, mark(body, "application/json", cookie).statusCode());
        assertEquals(PlayerKind.BOT, profiles.kind(ALEX));
    }

    @Test
    void otherWebsitesCannotMakeVisitorsMark() throws Exception {
        editing = true;
        start(false);
        get("/api/ranking?category=custom&key=jump", null);
        String body = "{\"uuid\":\"" + ALEX + "\",\"kind\":\"BOT\"}";
        // What a browser sends to another site without asking it first (no CORS preflight)
        for (String type : new String[]{"text/plain", "application/x-www-form-urlencoded", "multipart/form-data",
                "text/plain; application/json"}) {
            assertEquals(415, mark(body, type, null).statusCode(), type);
        }
        assertEquals(405, client.send(HttpRequest.newBuilder(URI.create(base + "/api/mark"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(PlayerKind.PLAYER, profiles.kind(ALEX));
    }

    private HttpResponse<String> ogName(String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + "/api/ogname"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void ogNamesAreSetShownAndRemoved() throws Exception {
        start(false);
        get("/api/players", null);
        assertEquals(403, ogName("{\"uuid\":\"" + ALEX + "\",\"name\":\"Old\"}").statusCode());
        assertNull(profiles.getOgName(ALEX));
        stop();

        editing = true;
        start(false);
        get("/api/players", null);
        HttpResponse<String> set = ogName("{\"uuid\":\"" + ALEX + "\",\"name\":\"  OldAlex \"}");
        assertEquals(200, set.statusCode());
        assertEquals("OldAlex", json(set).get("ogName").getAsString());
        assertEquals("OldAlex", json(get("/api/player?uuid=" + ALEX, null)).getAsJsonObject("profile").get("ogName").getAsString());
        JsonObject row = json(get("/api/ranking?category=custom&key=jump", null)).getAsJsonObject("view").getAsJsonArray("rows")
                .asList().stream().map(e -> e.getAsJsonObject()).filter(r -> r.get("uuid").getAsString().equals(ALEX.toString()))
                .findFirst().orElseThrow();
        assertEquals("OldAlex", row.get("ogName").getAsString());

        assertEquals(400, ogName("{\"uuid\":\"" + ALEX + "\",\"name\":\"" + "x".repeat(com.wt.mse.profile.ProfileService.MAX_OG_NAME + 1) + "\"}").statusCode());
        assertEquals(400, ogName("{\"uuid\":\"" + ALEX + "\",\"name\":\"a\\nb\"}").statusCode());
        assertEquals(400, ogName("{\"uuid\":\"" + ALEX + "\"}").statusCode());
        assertEquals(400, ogName("{\"uuid\":\"" + ALEX + "\",\"name\":5}").statusCode());
        assertEquals(413, ogName("{\"uuid\":\"" + ALEX + "\",\"name\":\"" + "y".repeat(5000) + "\"}").statusCode());
        assertEquals(404, ogName("{\"uuid\":\"" + UUID.randomUUID() + "\",\"name\":\"x\"}").statusCode());
        assertEquals("OldAlex", profiles.getOgName(ALEX));

        assertEquals(200, ogName("{\"uuid\":\"" + ALEX + "\",\"name\":\"\"}").statusCode());
        assertNull(profiles.getOgName(ALEX));
    }

    @Test
    void ogNamesAreOnlyVisibleCharacters() {
        for (String ok : new String[]{"", "  ", "Steve", "Ste ve_2", "<b>&\"'</b>", "Żółw", "名前", "🐢🐢", "x".repeat(32),
                " " + "x".repeat(32) + " "}) {
            assertTrue(com.wt.mse.profile.ProfileService.isValidOgName(ok), ok);
        }
        for (String bad : new String[]{null, "x".repeat(33), "a\nb", "a\tb", "a\u0000b", "a\u202Eb", "a\u200Bb",
                "a\u2028b", "a\uE000b", "a\uD800b", "a\u0378b"}) {
            assertFalse(com.wt.mse.profile.ProfileService.isValidOgName(bad), String.valueOf(bad));
        }
    }

    @Test
    void marksOnlyPlayersWithStats() throws Exception {
        editing = true;
        start(false);
        get("/api/ranking?category=custom&key=jump", null);
        UUID stranger = UUID.randomUUID();
        assertEquals(404, mark(stranger, "BOT").statusCode()); // profiles.json must not fill up with made-up UUIDs
        assertNull(profiles.getCached(stranger));

        for (String body : new String[]{"", "[]", "{", "{\"uuid\":\"nope\",\"kind\":\"BOT\"}",
                "{\"uuid\":\"" + ALEX + "\"}", "{\"uuid\":\"" + ALEX + "\",\"kind\":\"ADMIN\"}",
                "{\"uuid\":5,\"kind\":\"BOT\"}", "{\"uuid\":\"" + ALEX + "\",\"kind\":null}"}) {
            assertEquals(400, mark(body, "application/json", null).statusCode(), body);
        }
        assertEquals(413, mark(" ".repeat(5000), "application/json", null).statusCode());
        assertEquals(PlayerKind.PLAYER, profiles.kind(ALEX));
    }

    @Test
    void loginRejectsFormPosts() throws Exception {
        start(false);
        auth.setPassword("pw");
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + "/api/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("password=pw")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(415, response.statusCode());
    }

    @Test
    void httpsWithSelfSignedCertificateMarksTheCookieSecure() throws Exception {
        start(true);
        assertTrue(Files.exists(dir.resolve("https/self-signed.p12")));

        // Trust-all is fine here: we only check that TLS works and the cookie flags are right.
        SSLContext trustAll = SSLContext.getInstance("TLS");
        trustAll.init(null, new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, new SecureRandom());
        client = HttpClient.newBuilder().sslContext(trustAll).build(); // the certificate covers 127.0.0.1

        auth.setPassword("pw");
        assertTrue(json(get("/api/session", null)).get("secure").getAsBoolean());
        HttpResponse<String> ok = login("pw");
        assertEquals(200, ok.statusCode());
        assertTrue(ok.headers().firstValue("Set-Cookie").orElseThrow().contains("Secure"));
    }
}
