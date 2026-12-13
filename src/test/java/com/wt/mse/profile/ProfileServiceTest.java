package com.wt.mse.profile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileServiceTest {
    private static final long WEEK = TimeUnit.DAYS.toMillis(7);
    private static final UUID MOJANG_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID MOJANG_B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID OFFLINE = UUID.nameUUIDFromBytes("OfflinePlayer:Bot".getBytes()); // version 3

    @TempDir
    Path dir;

    private final AtomicLong clock = new AtomicLong(1_000_000_000L);
    private final Map<UUID, String> usercache = new HashMap<>();
    private final Map<UUID, NicknameService.Result> apiResults = new HashMap<>();
    private final List<UUID> apiCalls = new ArrayList<>();

    private static final String SKIN_A = "aaaa1111bbbb2222cccc3333dddd4444eeee5555ffff6666aaaa7777bbbb8888";
    private static final String SKIN_B = "1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef";

    /** A textures property value as the game and the session server have it. */
    static String textures(String hash, boolean slim) {
        String skin = hash == null ? "" : "\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + hash + "\""
                + (slim ? ",\"metadata\":{\"model\":\"slim\"}" : "") + "}";
        String json = "{\"timestamp\":1,\"profileName\":\"x\",\"textures\":{" + skin + "}}";
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static OnlineProfile online(String name, String skinHash) {
        return new OnlineProfile(name, textures(skinHash, false));
    }

    private static OnlineProfile online(String name) {
        return new OnlineProfile(name, null);
    }

    private ProfileService create() {
        return new ProfileService(dir.resolve("profiles.json"),
                uuid -> Optional.ofNullable(usercache.get(uuid)),
                uuid -> {
                    apiCalls.add(uuid);
                    return apiResults.getOrDefault(uuid, new NicknameService.NotFound());
                },
                WEEK, 1000, clock::get, true);
    }

    @Test
    void onlineNameWinsOverUsercache() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "OldName");

        profiles.track(List.of(MOJANG_A), Map.of(MOJANG_A, online("NewName", SKIN_A)));

        assertEquals("NewName", profiles.getName(MOJANG_A));
        assertEquals(SKIN_A, profiles.getSkin(MOJANG_A));
        assertEquals(0, profiles.pendingLookups()); // name and skin both came from the online profile
    }

    @Test
    void usercacheGivesTheNameButTheSkinStillNeedsTheApi() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "Alex");
        apiResults.put(MOJANG_A, new NicknameService.Found("Alex", new SkinTextures.Skin(SKIN_A, true)));

        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals("Alex", profiles.getName(MOJANG_A)); // shown right away
        assertEquals(1, profiles.pendingLookups());

        profiles.processLookup(MOJANG_A);
        assertEquals(SKIN_A, profiles.getSkin(MOJANG_A));
        assertTrue(profiles.getCached(MOJANG_A).slim());

        // Both checked now: nothing to do for a week; then only the skin is stale (usercache keeps the name fresh).
        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals(0, profiles.pendingLookups());
        clock.addAndGet(WEEK);
        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals(1, profiles.pendingLookups());
    }

    @Test
    void skinChangesAreFollowedFromOnlineProfiles() {
        ProfileService profiles = create();
        List<String> notified = new ArrayList<>();
        profiles.setSkinListener(notified::add);

        profiles.recordJoin(MOJANG_A, online("Alex", SKIN_A), false);
        profiles.track(List.of(MOJANG_A), Map.of(MOJANG_A, online("Alex", SKIN_B)));
        assertEquals(SKIN_B, profiles.getSkin(MOJANG_A));
        assertEquals(List.of(SKIN_A, SKIN_B), notified);

        // A default skin (textures without SKIN) clears it.
        profiles.track(List.of(MOJANG_A), Map.of(MOJANG_A, online("Alex", null)));
        assertNull(profiles.getSkin(MOJANG_A));
        assertEquals(0, profiles.pendingLookups());
        assertEquals(java.util.Set.of(), profiles.knownSkins());
    }

    @Test
    void onlinePlayerWithoutTexturesIsLookedUpForTheSkin() {
        ProfileService profiles = create();

        // A Mojang UUID online without a textures property (e.g. behind a proxy that drops it): ask the API.
        profiles.track(List.of(MOJANG_A), Map.of(MOJANG_A, online("Alex")));
        assertEquals("Alex", profiles.getName(MOJANG_A));
        assertEquals(1, profiles.pendingLookups());

        // A bot without a Mojang account has none either; it never goes to the API.
        profiles.recordJoin(OFFLINE, online("1"), true);
        profiles.track(List.of(OFFLINE), Map.of(OFFLINE, online("1")));
        assertNull(profiles.getSkin(OFFLINE));
        assertEquals(1, profiles.pendingLookups());
    }

    @Test
    void unknownPlayerIsLookedUpThroughTheApiAndCached() {
        ProfileService profiles = create();
        apiResults.put(MOJANG_A, new NicknameService.Found("Steve", new SkinTextures.Skin(SKIN_A, false)));

        profiles.track(List.of(MOJANG_A), Map.of());
        assertNull(profiles.getName(MOJANG_A));
        assertEquals(1, profiles.pendingLookups());

        profiles.processLookup(MOJANG_A);
        assertEquals("Steve", profiles.getName(MOJANG_A));
        assertEquals(SKIN_A, profiles.getSkin(MOJANG_A));
        assertEquals(0, profiles.pendingLookups());

        // Checked recently: no new lookup until a week has passed.
        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals(0, profiles.pendingLookups());
        clock.addAndGet(WEEK);
        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals(1, profiles.pendingLookups());
    }

    @Test
    void offlineModeUuidsNeverGoToTheApi() {
        ProfileService profiles = create();

        profiles.track(List.of(OFFLINE), Map.of());
        assertEquals(0, profiles.pendingLookups());
        assertEquals(0, profiles.forceRefresh(List.of(OFFLINE)));

        usercache.put(OFFLINE, "Bot");
        profiles.track(List.of(OFFLINE), Map.of());
        assertEquals("Bot", profiles.getName(OFFLINE));
    }

    @Test
    void deletedAccountKeepsItsLastKnownName() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "Gone");
        profiles.track(List.of(MOJANG_A), Map.of());
        usercache.clear();

        profiles.processLookup(MOJANG_A); // API says: not found

        assertEquals("Gone", profiles.getName(MOJANG_A));
        assertEquals(ProfileService.Status.NOT_FOUND, profiles.getCached(MOJANG_A).status());
    }

    @Test
    void failedLookupIsRetriedOnlyAfterABackoff() {
        ProfileService profiles = create();
        apiResults.put(MOJANG_A, new NicknameService.Failed(false));

        profiles.track(List.of(MOJANG_A), Map.of());
        assertFalse(profiles.processLookup(MOJANG_A));
        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals(0, profiles.pendingLookups());

        clock.addAndGet(TimeUnit.MINUTES.toMillis(11));
        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals(1, profiles.pendingLookups());
    }

    @Test
    void rateLimitIsReported() {
        ProfileService profiles = create();
        apiResults.put(MOJANG_A, new NicknameService.Failed(true));
        assertTrue(profiles.processLookup(MOJANG_A));
    }

    @Test
    void forceRefreshQueuesFreshEntriesToo() {
        ProfileService profiles = create();
        profiles.track(List.of(MOJANG_A, MOJANG_B), Map.of(MOJANG_A, online("Alex", SKIN_A)));
        assertEquals(1, profiles.pendingLookups()); // only B

        assertEquals(2, profiles.forceRefresh(List.of(MOJANG_A, MOJANG_B)));
        assertEquals(2, profiles.pendingLookups()); // B is not queued twice
    }

    @Test
    void botsAndPlayersAreToldApartByHowTheyJoined() {
        ProfileService profiles = create();

        // A Carpet bot with a made-up name: offline UUID, Mojang does not know it, the name still comes from the join.
        profiles.recordJoin(OFFLINE, online("1"), true);
        assertEquals(PlayerKind.BOT, profiles.kind(OFFLINE));
        assertEquals("1", profiles.getName(OFFLINE));

        // A Carpet bot using a real player's profile, and that player joining themselves later: a player for good,
        // even when spawned as a bot again.
        profiles.recordJoin(MOJANG_A, online("ilmango", SKIN_A), true);
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));
        assertEquals(SKIN_A, profiles.getSkin(MOJANG_A)); // a bot copying a real profile has its skin too
        profiles.recordJoin(MOJANG_A, online("ilmango", SKIN_A), false);
        assertEquals(PlayerKind.PLAYER, profiles.kind(MOJANG_A));
        profiles.recordJoin(MOJANG_A, online("ilmango", SKIN_A), true);
        assertEquals(PlayerKind.PLAYER, profiles.kind(MOJANG_A));

        // Never seen joining: a Mojang UUID is a player.
        assertEquals(PlayerKind.PLAYER, profiles.kind(MOJANG_B));
    }

    @Test
    void pastBotsCanBeMarkedAndARealJoinOverridesTheMark() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "AfkAlt");
        profiles.track(List.of(MOJANG_A, MOJANG_B), Map.of());

        profiles.markBot(MOJANG_A);
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));
        assertEquals("AfkAlt", profiles.getName(MOJANG_A));       // the mark keeps the name
        assertEquals(List.of(MOJANG_A), profiles.findByName("afkalt", List.of(MOJANG_A, MOJANG_B)));

        profiles.recordJoin(MOJANG_A, online("AfkAlt"), true);      // spawned as a bot: still a bot
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));
        profiles.recordJoin(MOJANG_A, online("AfkAlt"), false);     // really joins: a player
        assertEquals(PlayerKind.PLAYER, profiles.kind(MOJANG_A));

        profiles.markBot(MOJANG_A);                                 // the admin can still insist
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));

        // Marking someone the cache knows nothing about yet works too, and survives a restart.
        profiles.markBot(MOJANG_B);
        profiles.save();
        ProfileService restarted = create();
        restarted.load();
        assertEquals(PlayerKind.BOT, restarted.kind(MOJANG_A));
        assertEquals(PlayerKind.BOT, restarted.kind(MOJANG_B));
    }

    @Test
    void offlineUuidCanBeMarkedAsARealPlayer() {
        ProfileService profiles = create();
        assertEquals(PlayerKind.BOT, profiles.kind(OFFLINE));
        profiles.markPlayer(OFFLINE);
        assertEquals(PlayerKind.PLAYER, profiles.kind(OFFLINE));
    }

    @Test
    void neverSeenOfflineUuidIsABotOnlyWhenConfigured() {
        ProfileService onlineServer = create();
        assertEquals(PlayerKind.BOT, onlineServer.kind(OFFLINE));

        ProfileService offlineServer = new ProfileService(dir.resolve("other.json"), uuid -> Optional.empty(),
                uuid -> new NicknameService.NotFound(), WEEK, 1000, clock::get, false);
        assertEquals(PlayerKind.PLAYER, offlineServer.kind(OFFLINE));
        offlineServer.recordJoin(OFFLINE, online("Bot"), true);
        assertEquals(PlayerKind.BOT, offlineServer.kind(OFFLINE));
    }

    @Test
    void botFlagsSurviveNameUpdatesAndRestarts() {
        ProfileService profiles = create();
        profiles.recordJoin(MOJANG_A, online("ilmango"), true);
        apiResults.put(MOJANG_A, new NicknameService.Found("ilmango2", null));
        profiles.processLookup(MOJANG_A);
        assertEquals("ilmango2", profiles.getName(MOJANG_A));
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));

        profiles.save();
        ProfileService restarted = create();
        restarted.load();
        assertEquals(PlayerKind.BOT, restarted.kind(MOJANG_A));
    }

    @Test
    void oldCacheFilesWithoutBotFlagsOrSkinsStillLoad() throws Exception {
        java.nio.file.Files.writeString(dir.resolve("profiles.json"), "{\"version\":1,\"profiles\":{\""
                + MOJANG_A + "\":{\"name\":\"Alex\",\"lastChecked\":1,\"status\":\"FOUND\"}}}");
        ProfileService profiles = create();
        profiles.load();
        assertEquals("Alex", profiles.getName(MOJANG_A));
        assertEquals(PlayerKind.PLAYER, profiles.kind(MOJANG_A));
        assertNull(profiles.getSkin(MOJANG_A));
        assertEquals(0, profiles.getCached(MOJANG_A).skinChecked()); // so the skin is looked up once
    }

    @Test
    void cacheSurvivesRestart() {
        ProfileService profiles = create();
        apiResults.put(MOJANG_A, new NicknameService.Found("Steve", new SkinTextures.Skin(SKIN_A, true)));
        profiles.processLookup(MOJANG_A);
        profiles.save();

        ProfileService restarted = create();
        restarted.load();
        assertEquals("Steve", restarted.getName(MOJANG_A));
        assertEquals(SKIN_A, restarted.getSkin(MOJANG_A));
        assertTrue(restarted.getCached(MOJANG_A).slim());
        assertEquals(java.util.Set.of(SKIN_A), restarted.knownSkins());
        restarted.track(List.of(MOJANG_A), Map.of());
        assertEquals(0, restarted.pendingLookups());
    }
}
