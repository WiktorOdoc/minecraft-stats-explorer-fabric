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
        profiles.addUnconfirmedNames(usercache);

        profiles.track(List.of(MOJANG_A), Map.of(MOJANG_A, online("NewName", SKIN_A)));

        assertEquals("NewName", profiles.getName(MOJANG_A));
        assertEquals(SKIN_A, profiles.getSkin(MOJANG_A));
        assertEquals(0, profiles.pendingLookups()); // name and skin both came from the online profile
    }

    @Test
    void usercacheGivesTheNameButTheSkinStillNeedsTheApi() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "Alex");
        profiles.addUnconfirmedNames(usercache);
        apiResults.put(MOJANG_A, new NicknameService.Found("Alex", new SkinTextures.Skin(SKIN_A, true)));

        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals("Alex", profiles.getName(MOJANG_A)); // shown right away
        assertEquals(1, profiles.pendingLookups());

        profiles.processLookup(MOJANG_A);
        assertEquals(SKIN_A, profiles.getSkin(MOJANG_A));
        assertTrue(profiles.getCached(MOJANG_A).slim());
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
        profiles.addUnconfirmedNames(usercache);
        profiles.track(List.of(OFFLINE), Map.of());
        assertEquals("Bot", profiles.getName(OFFLINE));
    }

    @Test
    void deletedAccountKeepsItsLastKnownName() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "Gone");
        profiles.addUnconfirmedNames(usercache);
        profiles.track(List.of(MOJANG_A), Map.of());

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
        profiles.addUnconfirmedNames(usercache);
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
    void neverSeenOfflineUuidIsABotOnlyWhenConfigured() {
        ProfileService onlineServer = create();
        assertEquals(PlayerKind.BOT, onlineServer.kind(OFFLINE));
        onlineServer.markPlayer(OFFLINE);
        assertEquals(PlayerKind.PLAYER, onlineServer.kind(OFFLINE));

        ProfileService offlineServer = new ProfileService(dir.resolve("other.json"),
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
    void usercacheNeverOverridesTheApi() {
        ProfileService profiles = create();
        usercache.put(MOJANG_A, "OldName");
        profiles.addUnconfirmedNames(usercache);
        apiResults.put(MOJANG_A, new NicknameService.Found("NewName", SkinTextures.Skin.DEFAULT));
        profiles.processLookup(MOJANG_A);

        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals("NewName", profiles.getName(MOJANG_A));

        // Nor after a restart, when usercache.json is read again and still has the old name.
        profiles.save();
        ProfileService restarted = create();
        restarted.load();
        restarted.addUnconfirmedNames(usercache);
        restarted.track(List.of(MOJANG_A), Map.of());
        assertEquals("NewName", restarted.getName(MOJANG_A));
        assertEquals(0, restarted.pendingLookups());
    }

    @Test
    void aTypedBotNameDoesNotReplaceOrConfirmAName() {
        ProfileService profiles = create();
        OnlineProfile typed = new OnlineProfile("OldName", null, false); // Carpet could not fetch the profile
        profiles.recordJoin(MOJANG_A, online("NewName", SKIN_A), false);
        profiles.recordJoin(MOJANG_A, typed, true);
        profiles.track(List.of(MOJANG_A), Map.of(MOJANG_A, typed));
        assertEquals("NewName", profiles.getName(MOJANG_A));

        profiles.recordJoin(MOJANG_B, typed, true);
        assertEquals("OldName", profiles.getName(MOJANG_B)); // better than no name
        assertEquals(0, profiles.getCached(MOJANG_B).lastChecked());
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_B));
    }

    @Test
    void namesFromAnOldCacheVersionAreCheckedOnce() throws Exception {
        long now = clock.get();
        java.nio.file.Files.writeString(dir.resolve("profiles.json"), "{\"version\":1,\"profiles\":{\"" + MOJANG_A
                + "\":{\"name\":\"Reverted\",\"status\":\"FOUND\",\"seenAsBot\":true,\"lastChecked\":" + now
                + ",\"skinChecked\":" + now + "}}}");
        ProfileService profiles = create();
        profiles.load();
        assertEquals("Reverted", profiles.getName(MOJANG_A)); // shown until the API answers
        assertEquals(PlayerKind.BOT, profiles.kind(MOJANG_A));
        profiles.track(List.of(MOJANG_A), Map.of());
        assertEquals(1, profiles.pendingLookups());

        apiResults.put(MOJANG_A, new NicknameService.Found("Renamed", SkinTextures.Skin.DEFAULT));
        profiles.processLookup(MOJANG_A);
        profiles.save();
        ProfileService restarted = create();
        restarted.load();
        restarted.track(List.of(MOJANG_A), Map.of());
        assertEquals("Renamed", restarted.getName(MOJANG_A));
        assertEquals(0, restarted.pendingLookups());
    }

    @Test
    void namesAreSavedEveryFiveMinutesAndBotMarksRightAway() {
        ProfileService profiles = create();
        Path file = dir.resolve("profiles.json");
        apiResults.put(MOJANG_A, new NicknameService.Found("Alex", SkinTextures.Skin.DEFAULT));
        profiles.processLookup(MOJANG_A);

        clock.addAndGet(TimeUnit.MINUTES.toMillis(4));
        profiles.saveIfDue();
        assertFalse(java.nio.file.Files.exists(file));
        clock.addAndGet(TimeUnit.MINUTES.toMillis(1));
        profiles.saveIfDue();
        assertTrue(java.nio.file.Files.exists(file));

        profiles.markBot(MOJANG_B);
        profiles.saveIfDue();
        ProfileService restarted = create();
        restarted.load();
        assertEquals(PlayerKind.BOT, restarted.kind(MOJANG_B));
    }

    @Test
    void aDamagedCacheFileIsKeptAside() throws Exception {
        String bot = "\"seenAsBot\":true";
        List<String> damaged = List.of(
                "{\"version\":2,\"profiles\":{\"" + MOJANG_A + "\":{\"status\":\"FOUND\"," + bot + "}", // cut off
                "{\"version\":2}",
                "null",
                "{\"version\":2,\"profiles\":{\"not-a-uuid\":{\"status\":\"FOUND\"," + bot + "}}}",
                "{\"version\":2,\"profiles\":{\"" + MOJANG_A + "\":{" + bot + "}}}",
                "{\"version\":2,\"profiles\":{\"" + MOJANG_A + "\":null}}",
                "{\"version\":2,\"profiles\":{\"" + MOJANG_A + "\":{\"lastChecked\":\"soon\"}}}",
                "\u0000\u0000\u0000\u0000");
        for (int i = 0; i < damaged.size(); i++) {
            Path folder = java.nio.file.Files.createDirectories(dir.resolve("case" + i));
            Path file = java.nio.file.Files.writeString(folder.resolve("profiles.json"), damaged.get(i));
            ProfileService profiles = new ProfileService(file, uuid -> new NicknameService.NotFound(), WEEK, 1000, clock::get, true);
            profiles.load();
            profiles.markBot(MOJANG_B);
            profiles.save();
            profiles.save(); // the copy must survive later saves too

            try (var saved = java.nio.file.Files.list(folder)) {
                List<String> others = new ArrayList<>();
                for (Path path : (Iterable<Path>) saved::iterator) {
                    if (!path.equals(file)) others.add(java.nio.file.Files.readString(path));
                }
                assertEquals(List.of(damaged.get(i)), others, "case " + i);
            }
            ProfileService restarted = new ProfileService(file, uuid -> new NicknameService.NotFound(), WEEK, 1000, clock::get, true);
            restarted.load();
            assertEquals(PlayerKind.BOT, restarted.kind(MOJANG_B), "saving must go on, case " + i);
        }
    }

    private static UUID offline(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void shortBotNamesAreFoundFromTheirUuidsAndSaved() {
        UUID lowercased = UUID.fromString("ee5540db-4b7c-3af4-a430-1060c9fa3f90"); // real, from /player T1 spawn
        UUID typedCase = UUID.fromString("da22deca-f3e3-3e76-a047-74be53e09c4f"); // also real, also T1
        List<String> names = List.of("1", "32", "Q32", "q7", "T-1", "_", "a.b", "x+", "999", "ZZZ");
        List<UUID> players = new ArrayList<>(names.stream().map(ProfileServiceTest::offline).toList());
        players.addAll(List.of(lowercased, typedCase));
        ProfileService profiles = create();

        profiles.track(players, Map.of());
        profiles.saveIfDue(); // right away, like bot marks

        ProfileService restarted = create();
        restarted.load();
        names.forEach(name -> assertEquals(name, restarted.getName(offline(name))));
        assertEquals("t1", restarted.getName(lowercased));
        assertEquals("T1", restarted.getName(typedCase));
        assertEquals(0, profiles.pendingLookups()); // nothing went to Mojang
    }

    @Test
    void namesTooLongToFindAreSearchedOnlyOnce() {
        UUID tooLong = offline("T100");
        ProfileService profiles = create();
        profiles.track(List.of(tooLong), Map.of());
        long searched = profiles.getCached(tooLong).lastChecked();
        assertEquals(clock.get(), searched);
        profiles.saveIfDue();

        clock.addAndGet(5 * WEEK);
        ProfileService restarted = create();
        restarted.load();
        restarted.track(List.of(tooLong), Map.of());
        assertEquals(searched, restarted.getCached(tooLong).lastChecked()); // a second search would move it
        assertNull(restarted.getName(tooLong));

        restarted.addUnconfirmedNames(Map.of(tooLong, "T100")); // usercache.json can still name it later
        assertEquals("T100", restarted.getName(tooLong));
    }

    @Test
    void aFoundNameNeverReplacesAKnownOneAndGivesWayToTheRealOne() {
        UUID known = offline("t2");
        UUID joining = offline("t3");
        ProfileService profiles = create();
        profiles.addUnconfirmedNames(Map.of(known, "T2"));

        profiles.track(List.of(known, joining), Map.of());
        assertEquals("T2", profiles.getName(known));
        assertEquals("t3", profiles.getName(joining));

        profiles.recordJoin(joining, online("T3"), true);
        assertEquals("T3", profiles.getName(joining));
    }

    @Test
    void onlyPlayersWithNoSkinToWaitForHaveNoSkin() {
        UUID deleted = MOJANG_A;
        UUID unreachable = MOJANG_B;
        ProfileService profiles = create();
        apiResults.put(unreachable, new NicknameService.Failed(false));
        assertFalse(profiles.hasNoSkin(deleted)); // still waiting for its turn

        profiles.track(List.of(deleted, unreachable), Map.of());
        assertFalse(profiles.hasNoSkin(deleted));
        profiles.processLookup(deleted);
        profiles.processLookup(unreachable);
        assertTrue(profiles.hasNoSkin(deleted));
        assertFalse(profiles.hasNoSkin(unreachable)); // asked again later
        profiles.markBot(deleted);
        assertTrue(profiles.hasNoSkin(deleted)); // so AFK keeps the Steve face as a bot

        assertFalse(profiles.hasNoSkin(OFFLINE)); // these get the bot icon
        profiles.markPlayer(OFFLINE);
        assertTrue(profiles.hasNoSkin(OFFLINE));

        UUID deletedWithSkin = UUID.fromString("33333333-3333-4333-8333-333333333333");
        profiles.recordOnline(deletedWithSkin, online("Gone", SKIN_A));
        profiles.processLookup(deletedWithSkin);
        assertFalse(profiles.hasNoSkin(deletedWithSkin)); // keeps the last known skin
    }

    @Test
    void ogNamesAreSavedOnlyOnceSet() throws Exception {
        ProfileService profiles = create();
        profiles.recordJoin(MOJANG_A, online("ilmango"), false);
        profiles.save();
        assertFalse(java.nio.file.Files.readString(dir.resolve("profiles.json")).contains("ogName"));

        profiles.setOgName(MOJANG_A, " Mango ");
        apiResults.put(MOJANG_A, new NicknameService.Found("ilmango2", null));
        profiles.processLookup(MOJANG_A); // a name update keeps it
        profiles.save();
        ProfileService restarted = create();
        restarted.load();
        assertEquals("Mango", restarted.getOgName(MOJANG_A));
        assertEquals("ilmango2", restarted.getName(MOJANG_A));

        restarted.setOgName(MOJANG_A, "  ");
        assertNull(restarted.getOgName(MOJANG_A));
    }

    @Test
    void anOgNameThatHashesToANamelessOfflineUuidBecomesTheName() throws Exception {
        UUID bot = UUID.nameUUIDFromBytes("OfflinePlayer:leaves2".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ProfileService profiles = create();
        assertFalse(profiles.setOgName(bot, "Leaves2")); // the wrong capitals: only an OG nick
        assertNull(profiles.getName(bot));

        assertTrue(profiles.setOgName(bot, " leaves2 "));
        profiles.save();
        ProfileService restarted = create();
        restarted.load();
        assertEquals("leaves2", restarted.getName(bot));
        assertNull(restarted.getOgName(bot));

        assertFalse(restarted.setOgName(bot, "leaves2")); // it has a name now, so this is an ordinary OG nick
        assertEquals("leaves2", restarted.getOgName(bot));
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
