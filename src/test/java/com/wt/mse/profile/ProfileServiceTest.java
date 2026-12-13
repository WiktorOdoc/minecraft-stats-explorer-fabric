package com.wt.mse.profile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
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

        profiles.track(List.of(MOJANG_A), Map.of(MOJANG_A, "NewName"));

        assertEquals("NewName", profiles.getName(MOJANG_A));
        assertEquals(0, profiles.pendingLookups());
    }

    @Test
    void usercacheHitNeedsNoApiLookup() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "Alex");

        profiles.track(List.of(MOJANG_A), Map.of());

        assertEquals("Alex", profiles.getName(MOJANG_A));
        assertEquals(0, profiles.pendingLookups());
    }

    @Test
    void unknownPlayerIsLookedUpThroughTheApiAndCached() {
        ProfileService profiles = create();
        apiResults.put(MOJANG_A, new NicknameService.Found("Steve"));

        profiles.track(List.of(MOJANG_A), Map.of());
        assertNull(profiles.getName(MOJANG_A));
        assertEquals(1, profiles.pendingLookups());

        profiles.processLookup(MOJANG_A);
        assertEquals("Steve", profiles.getName(MOJANG_A));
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
        usercache.put(MOJANG_A, "Alex");
        profiles.track(List.of(MOJANG_A, MOJANG_B), Map.of());
        assertEquals(1, profiles.pendingLookups()); // only B

        assertEquals(2, profiles.forceRefresh(List.of(MOJANG_A, MOJANG_B)));
        assertEquals(2, profiles.pendingLookups()); // B is not queued twice
    }

    @Test
    void botsAndPlayersAreToldApartByHowTheyJoined() {
        ProfileService profiles = create();

        // A Carpet bot with a made-up name: offline UUID, Mojang does not know it, the name still comes from the join.
        profiles.recordJoin(OFFLINE, "1", true);
        assertEquals(PlayerKind.BOT, profiles.kind(OFFLINE));
        assertEquals("1", profiles.getName(OFFLINE));

        // A Carpet bot using a real player's profile, and that player joining themselves later: a player for good,
        // even when spawned as a bot again.
        profiles.recordJoin(MOJANG_A, "ilmango", true);
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));
        profiles.recordJoin(MOJANG_A, "ilmango", false);
        assertEquals(PlayerKind.PLAYER, profiles.kind(MOJANG_A));
        profiles.recordJoin(MOJANG_A, "ilmango", true);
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

        profiles.recordJoin(MOJANG_A, "AfkAlt", true);              // spawned as a bot: still a bot
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));
        profiles.recordJoin(MOJANG_A, "AfkAlt", false);             // really joins: a player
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
        offlineServer.recordJoin(OFFLINE, "Bot", true);
        assertEquals(PlayerKind.BOT, offlineServer.kind(OFFLINE));
    }

    @Test
    void botFlagsSurviveNameUpdatesAndRestarts() {
        ProfileService profiles = create();
        profiles.recordJoin(MOJANG_A, "ilmango", true);
        apiResults.put(MOJANG_A, new NicknameService.Found("ilmango2"));
        profiles.processLookup(MOJANG_A);
        assertEquals("ilmango2", profiles.getName(MOJANG_A));
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));

        profiles.save();
        ProfileService restarted = create();
        restarted.load();
        assertEquals(PlayerKind.BOT, restarted.kind(MOJANG_A));
    }

    @Test
    void oldCacheFilesWithoutBotFlagsStillLoad() throws Exception {
        java.nio.file.Files.writeString(dir.resolve("profiles.json"), "{\"version\":1,\"profiles\":{\""
                + MOJANG_A + "\":{\"name\":\"Alex\",\"lastChecked\":1,\"status\":\"FOUND\"}}}");
        ProfileService profiles = create();
        profiles.load();
        assertEquals("Alex", profiles.getName(MOJANG_A));
        assertEquals(PlayerKind.PLAYER, profiles.kind(MOJANG_A));
    }

    @Test
    void cacheSurvivesRestart() {
        ProfileService profiles = create();
        apiResults.put(MOJANG_A, new NicknameService.Found("Steve"));
        profiles.processLookup(MOJANG_A);
        profiles.save();

        ProfileService restarted = create();
        restarted.load();
        assertEquals("Steve", restarted.getName(MOJANG_A));
        restarted.track(List.of(MOJANG_A), Map.of());
        assertEquals(0, restarted.pendingLookups());
    }
}
