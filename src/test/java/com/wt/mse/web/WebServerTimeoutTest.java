package com.wt.mse.web;

import com.wt.mse.auth.AuthService;
import com.wt.mse.auth.LoginRateLimiter;
import com.wt.mse.auth.PasswordStore;
import com.wt.mse.auth.SessionStore;
import com.wt.mse.config.ModConfig;
import com.wt.mse.model.Player;
import com.wt.mse.profile.NicknameService;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.profile.SkinService;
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
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Slow, stalled and excessive connections against the real web server. */
class WebServerTimeoutTest {
    private static final int TIMEOUT_SECONDS = 1;

    @TempDir
    Path dir;

    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final AtomicBoolean lagging = new AtomicBoolean();
    private final List<Socket> sockets = new ArrayList<>();
    private WebServer webServer;
    private StatsRepository stats;
    private AuthService auth;

    private void start(boolean https) throws Exception {
        UUID uuid = UUID.randomUUID();
        Player player = new Player(uuid);
        player.put("custom", "minecraft:jump", 777);
        LiveStatsSource live = background -> lagging.get()
                ? new CompletableFuture<>() // the server thread never answers
                : CompletableFuture.completedFuture(new LiveStatsSource.Capture(Map.of(uuid, player), Map.of()));
        stats = new StatsRepository(dir.resolve("stats"), live, new StatsFileService(), new PlayerStatsParser(),
                UnaryOperator.identity(), 10_000, clock::get, (players, online) -> {});

        ProfileService profiles = new ProfileService(dir.resolve("profiles.json"),
                uuidToLookUp -> new NicknameService.Failed(false), 1000, 1000, clock::get, true);
        SkinService skins = new SkinService(dir.resolve("skins"), hash -> { throw new IOException("offline"); }, 0, clock::get);
        auth = new AuthService(new PasswordStore(dir.resolve("auth.properties")),
                new SessionStore(dir.resolve("sessions.json"), 1_000_000, clock::get),
                new LoginRateLimiter(3, 10_000, 3_600_000), clock::get, 1_000);

        SSLContext ssl = https ? TlsContextFactory.selfSigned(dir.resolve("https")) : null;
        ModConfig config = new ModConfig(0, "127.0.0.1", false, true, TIMEOUT_SECONDS, false, https, "", "", 10, 7, 1000, null, 10, 60);
        webServer = new WebServer(config, ssl, stats, profiles, skins, auth,
                new StatPresentationService(new StatFormattingService()), 1000);
        webServer.start();
    }

    @AfterEach
    void stop() throws IOException {
        for (Socket socket : sockets) socket.close();
        if (webServer != null) webServer.stop();
        if (stats != null) stats.close();
    }

    private Socket open(byte[] firstBytes) throws IOException {
        Socket socket = new Socket("127.0.0.1", webServer.port());
        socket.setSoTimeout(5_000);
        sockets.add(socket);
        socket.getOutputStream().write(firstBytes);
        return socket;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private String request(String path) throws IOException {
        Socket socket = open(bytes("GET " + path + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"));
        return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    /** The server must end the connection by itself, around the timeout. */
    private static void assertCutOff(Socket socket) throws IOException {
        long start = System.nanoTime();
        try {
            socket.getInputStream().readAllBytes();
        } catch (SocketTimeoutException e) {
            throw new AssertionError("the server kept the connection open", e);
        } catch (IOException reset) {
            // also closed
        }
        assertTrue((System.nanoTime() - start) / 1_000_000 < TIMEOUT_SECONDS * 1000 + 1500);
    }

    @Test
    void halfSentHeadersAreCutOff() throws Exception {
        start(false);
        assertCutOff(open(bytes("GET /")));
    }

    @Test
    void halfSentBodiesAreCutOff() throws Exception {
        start(false);
        auth.setPassword("pw");
        assertCutOff(open(bytes("POST /api/login HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n"
                + "Content-Length: 100\r\n\r\n{\"pass")));
    }

    @Test
    void stalledTlsHandshakesAreCutOff() throws Exception {
        start(true);
        assertCutOff(open(new byte[]{22, 3, 1, 0}));
    }

    @Test
    void slowConnectionsDoNotBlockVisitors() throws Exception {
        start(false);
        for (int i = 0; i < 100; i++) open(bytes("GET /"));

        long started = System.nanoTime();
        assertTrue(request("/").startsWith("HTTP/1.1 200"));
        assertTrue((System.nanoTime() - started) / 1_000_000 < 700, "had to wait for the slow connections");
    }

    @Test
    void visitorsStillGetThroughWhenTheRequestLimitIsReached() throws Exception {
        start(false);
        for (int i = 0; i < 400; i++) { // more than the limit of 256
            try {
                open(bytes("GET /"));
            } catch (IOException refused) {
                // the listen backlog may overflow while flooding
            }
        }
        assertTrue(request("/").startsWith("HTTP/1.1 200"));
    }

    @Test
    void aLaggingServerThreadGivesThePreviousStatsBeforeTheTimeout() throws Exception {
        start(false);
        assertTrue(request("/api/category?name=custom").contains("777"));

        lagging.set(true);
        clock.addAndGet(11_000); // the snapshot is too old now, so the next request waits for the server thread
        assertTrue(request("/api/category?name=custom").contains("777"));
    }

    @Test
    void noJvmWideSettingsAreTouched() throws Exception {
        start(false);
        request("/");
        assertNull(System.getProperty("sun.net.httpserver.maxReqTime"));
        assertNull(System.getProperty("sun.net.httpserver.maxRspTime"));
    }
}
