package com.wt.mse;

import com.wt.mse.auth.AuthService;
import com.wt.mse.auth.LoginRateLimiter;
import com.wt.mse.auth.PasswordHasher;
import com.wt.mse.auth.PasswordStore;
import com.wt.mse.auth.SessionStore;
import com.wt.mse.command.MseCommand;
import com.wt.mse.config.ModConfig;
import com.wt.mse.mixin.CachedUserNameToIdResolverAccessor;
import com.wt.mse.profile.HttpNicknameService;
import com.wt.mse.profile.OnlineProfile;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.profile.SkinService;
import com.wt.mse.profile.UserCacheFile;
import com.wt.mse.services.DerivedStats;
import com.wt.mse.services.PlayerStatsParser;
import com.wt.mse.services.StatFormattingService;
import com.wt.mse.services.StatPresentationService;
import com.wt.mse.services.StatsFileService;
import com.wt.mse.services.StatsUpgrader;
import com.wt.mse.stats.BotDetector;
import com.wt.mse.stats.MinecraftLiveStats;
import com.wt.mse.stats.StatAdjustments;
import com.wt.mse.stats.StatsRepository;
import com.wt.mse.web.TlsContextFactory;
import com.wt.mse.web.WebServer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

public class StatsExplorer implements ModInitializer
{
    public static final String MOD_ID = "stats-explorer";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final long SESSION_LIFETIME_MS = TimeUnit.DAYS.toMillis(90);
    private static final int LOGIN_FREE_ATTEMPTS = 3;
    private static final long LOGIN_BASE_LOCK_MS = TimeUnit.SECONDS.toMillis(10);
    private static final long LOGIN_MAX_LOCK_MS = TimeUnit.HOURS.toMillis(1);
    private static final long SKIN_DOWNLOAD_DELAY_MS = 200;

    private static volatile ExplorerRuntime runtime;

    @Override
    public void onInitialize()
    {
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) ->
                MseCommand.register(dispatcher, () -> runtime));
        ServerLifecycleEvents.SERVER_STARTED.register(StatsExplorer::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stop());
    }

    private static void start(MinecraftServer server)
    {
        List<Runnable> cleanup = new ArrayList<>(); // stops what was started, if a later step fails
        try
        {
            Path configDirectory = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
            Path cacheDirectory = configDirectory.resolve("cache");
            ModConfig config = ModConfig.load(configDirectory);
            LongSupplier clock = System::currentTimeMillis;

            PasswordStore passwords = new PasswordStore(configDirectory.resolve("auth.properties"));
            boolean passwordReadable = true;
            try
            {
                passwords.load();
            }
            catch(IllegalStateException e)
            {
                passwordReadable = false; // never fall back to a public page because the password file is broken
                LOGGER.error("[stats-explorer] {} The web page will not start.", e.getMessage());
            }

            SessionStore sessions = new SessionStore(cacheDirectory.resolve("sessions.json"), SESSION_LIFETIME_MS, clock);
            sessions.load();
            AuthService auth = new AuthService(passwords, sessions,
                    new LoginRateLimiter(LOGIN_FREE_ATTEMPTS, LOGIN_BASE_LOCK_MS, LOGIN_MAX_LOCK_MS),
                    clock, PasswordHasher.DEFAULT_ITERATIONS);

            ProfileService profiles = new ProfileService(cacheDirectory.resolve("profiles.json"),
                    new HttpNicknameService(),
                    TimeUnit.DAYS.toMillis(config.profileRecheckDays()), config.apiDelayMs(), clock,
                    config.offlineUuidsAreBots(server.usesAuthentication()));
            profiles.load();
            addUserCacheNames(server, profiles); // after load(): usercache.json never replaces a name the mod knows

            SkinService skins = new SkinService(cacheDirectory.resolve("skins"), SkinService.mojangDownloader(),
                    SKIN_DOWNLOAD_DELAY_MS, clock);
            skins.start();
            cleanup.add(skins::stop);
            profiles.knownSkins().forEach(skins::request); // heads from the disk cache are ready before anyone asks
            profiles.setSkinListener(skins::request);
            profiles.start();
            cleanup.add(profiles::stop);

            StatAdjustments adjustments = new StatAdjustments(cacheDirectory.resolve("stat-adjustments.json"));
            adjustments.load();

            StatsRepository stats = new StatsRepository(server.getWorldPath(LevelResource.PLAYER_STATS_DIR),
                    new MinecraftLiveStats(server), new StatsFileService(), new PlayerStatsParser(),
                    new StatsUpgrader(server.getFixerUpper())::upgrade,
                    TimeUnit.SECONDS.toMillis(config.refreshIntervalSeconds()), clock,
                    (players, online) ->
                    {
                        skins.request(SkinService.CLASSIC_STEVE); // on every refresh, so a failed download is retried
                        profiles.track(players, online);
                    }, adjustments::apply, new DerivedStats(blockItems())::apply);
            cleanup.add(stats::close);
            stats.refreshNow(); // first load, in the background

            // Off the server thread: generating a self-signed certificate runs keytool, which can take a while.
            CompletableFuture<WebServer> webServer = !passwordReadable ? CompletableFuture.completedFuture(null)
                    : CompletableFuture.supplyAsync(() -> startWebServer(config, configDirectory, stats, profiles, skins, auth),
                            task -> Thread.ofPlatform().daemon().name("stats-explorer-web-start").start(task));
            ExplorerRuntime started = new ExplorerRuntime(config, stats, adjustments, profiles, skins, auth, webServer);
            webServer.thenAccept(web -> { if(web != null) warnAboutSettings(started, passwords, configDirectory); });
            runtime = started; // last: nothing after this can fail
        }
        catch(Exception e)
        {
            LOGGER.error("[stats-explorer] Stats Explorer failed to start", e);
            cleanup.reversed().forEach(Runnable::run);
        }
    }

    private static void warnAboutSettings(ExplorerRuntime runtime, PasswordStore passwords, Path configDirectory)
    {
        if(runtime.config().allowEditing() && !passwords.isSet())
        {
            LOGGER.warn("[stats-explorer] web.allow-editing is on and no password is set: everyone who can open the page can mark "
                    + "players as bots. Set a password with /mse setpassword, or turn editing off when you are done.");
        }
        if(passwords.isSet() && runtime.shouldWarnInsecure())
        {
            LOGGER.warn("[stats-explorer] A password is set but HTTPS is off: the password and session cookie are sent unencrypted. "
                    + "Set https.enabled=true in {} or use an HTTPS reverse proxy (or web.http-warnings=false to hide this).", configDirectory.resolve(ModConfig.FILE_NAME));
        }
    }

    /** The ids of the items that place a block, from the game's registry, so new and modded blocks are included. */
    private static Set<String> blockItems()
    {
        return BuiltInRegistries.ITEM.stream()
                .filter(item -> item instanceof BlockItem)
                .map(item -> BuiltInRegistries.ITEM.getKey(item).toString())
                .collect(Collectors.toSet());
    }

    /** Reads usercache.json, once. The game's cache object is never queried, see the accessor for why. */
    private static void addUserCacheNames(MinecraftServer server, ProfileService profiles)
    {
        if(server.services().nameToIdCache() instanceof CachedUserNameToIdResolverAccessor userCache)
        {
            profiles.addUnconfirmedNames(UserCacheFile.read(userCache.mse$getFile().toPath()));
        }
    }

    /** Called on the server thread by {@link com.wt.mse.mixin.PlayerListMixin} whenever a player or bot joins. */
    public static void onPlayerJoined(ServerPlayer player)
    {
        ExplorerRuntime current = runtime;
        if(current == null)
        {
            return;
        }
        try
        {
            OnlineProfile online = MinecraftLiveStats.onlineProfile(player);
            switch(BotDetector.classify(player))
            {
                case PLAYER -> current.profiles().recordJoin(player.getUUID(), online, false);
                case BOT -> current.profiles().recordJoin(player.getUUID(), online, true);
                case SHADOW -> current.profiles().recordOnline(player.getUUID(), online);
            }
        }
        catch(RuntimeException e)
        {
            LOGGER.warn("[stats-explorer] Could not record the join of {}", player.getUUID(), e); // never break joining
        }
    }

    private static WebServer startWebServer(ModConfig config, Path configDirectory, StatsRepository stats,
                                            ProfileService profiles, SkinService skins, AuthService auth)
    {
        try
        {
            SSLContext ssl = config.httpsEnabled() ? createSslContext(config, configDirectory) : null;
            WebServer webServer = new WebServer(config, ssl, stats, profiles, skins, auth,
                    new StatPresentationService(new StatFormattingService()), SESSION_LIFETIME_MS / 1000);
            webServer.start();
            return webServer;
        }
        catch(Exception e)
        {
            // With HTTPS enabled but broken, the page stays off rather than falling back to plain HTTP.
            LOGGER.error("[stats-explorer] Could not start the Stats Explorer web server on port {}: {}", config.port(), e.toString());
            return null;
        }
    }

    private static SSLContext createSslContext(ModConfig config, Path configDirectory) throws Exception
    {
        boolean hasCertificate = !config.httpsCertificate().isEmpty();
        boolean hasKey = !config.httpsPrivateKey().isEmpty();
        if(!hasCertificate && !hasKey)
        {
            return TlsContextFactory.selfSigned(configDirectory.resolve("https"));
        }
        if(hasCertificate != hasKey)
        {
            throw new IllegalArgumentException("Set both https.certificate and https.private-key, or neither for a self-signed certificate");
        }

        Path serverDirectory = FabricLoader.getInstance().getGameDir();
        return TlsContextFactory.fromPem(serverDirectory.resolve(config.httpsCertificate()),
                serverDirectory.resolve(config.httpsPrivateKey()));
    }

    private static void stop()
    {
        ExplorerRuntime current = runtime;
        runtime = null;
        if(current != null)
        {
            current.stop();
        }
    }
}
