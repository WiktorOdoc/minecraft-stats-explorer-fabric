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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    private StatsRepository stats;
    private SkinService skins;
    private AuthService auth;
    private HttpClient client = HttpClient.newHttpClient();
    private String base;

    private void start(boolean https) throws Exception {
        Path statsDir = Files.createDirectories(dir.resolve("stats"));
        Files.writeString(statsDir.resolve(ALEX + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":10,\"minecraft:walk_one_cm\":123456}}}");
        Files.writeString(statsDir.resolve(STEVE + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":30}}}");

        ProfileService profiles = new ProfileService(dir.resolve("profiles.json"),
                uuid -> Optional.ofNullable(ALEX.equals(uuid) ? "Alex" : null),
                uuid -> new NicknameService.Failed(false), 1000, 1000, System::currentTimeMillis, true);
        profiles.recordJoin(STEVE, STEVE_ONLINE, true); // Steve is a bot
        // Steve is online: his live stats replace his file.
        com.wt.mse.model.Player liveSteve = new com.wt.mse.model.Player(STEVE);
        liveSteve.put("custom", "minecraft:jump", 31);
        LiveStatsSource live = background -> CompletableFuture.completedFuture(new LiveStatsSource.Capture(
                Map.of(STEVE, liveSteve), Map.of(STEVE, STEVE_ONLINE)));
        stats = new StatsRepository(statsDir, live, new StatsFileService(), new PlayerStatsParser(), 10_000,
                System::currentTimeMillis, profiles::track);

        auth = new AuthService(new PasswordStore(dir.resolve("auth.properties")),
                new SessionStore(dir.resolve("sessions.json"), 90L * 24 * 3600 * 1000, System::currentTimeMillis),
                new LoginRateLimiter(3, 10_000, 3_600_000), System::currentTimeMillis, 1_000);

        SSLContext ssl = https ? TlsContextFactory.selfSigned(dir.resolve("https")) : null;
        ModConfig config = new ModConfig(0, "127.0.0.1", false, true, https, "", "", 10, 7, 1000, null);
        skins = new SkinService(dir.resolve("skins"), hash -> SkinServiceTest.skinPng(64, 0xFFFF0000, 0),
                0, System::currentTimeMillis);
        skins.start();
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

        assertEquals(400, get("/api/category?name=nope", null).statusCode());
        assertEquals(200, login("anything").statusCode()); // login is a no-op without a password
        assertEquals(405, client.send(HttpRequest.newBuilder(URI.create(base + "/api/category?name=custom"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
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

        assertEquals(404, get("/heads/0000000000000000000000.png", null).statusCode()); // not downloaded yet
        assertEquals(404, get("/heads/../profiles.json", null).statusCode());
        assertEquals(404, get("/heads/NOTAHASH.png", null).statusCode());

        auth.setPassword("pw");
        assertEquals(401, get("/heads/" + STEVE_SKIN + ".png", null).statusCode());
    }

    @Test
    void httpWarningsSettingReachesThePage() throws Exception {
        start(false);
        assertTrue(json(get("/api/session", null)).get("httpWarnings").getAsBoolean());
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
