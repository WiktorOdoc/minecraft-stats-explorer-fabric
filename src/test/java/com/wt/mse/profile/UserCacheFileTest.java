package com.wt.mse.profile;

import net.minecraft.server.players.CachedUserNameToIdResolver;
import net.minecraft.server.players.NameAndId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UserCacheFileTest {
    private static final UUID A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID B = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @TempDir
    Path dir;

    @Test
    void readsTheFileTheGameWrites() {
        Path file = dir.resolve("usercache.json");
        CachedUserNameToIdResolver game = new CachedUserNameToIdResolver(null, file.toFile());
        game.add(new NameAndId(A, "Alex"));
        game.add(new NameAndId(B, "Steve"));

        assertEquals(Map.of(A, "Alex", B, "Steve"), UserCacheFile.read(file));
    }

    @Test
    void missingOrBrokenFilesGiveNoNames() throws Exception {
        Path file = dir.resolve("usercache.json");
        assertEquals(Map.of(), UserCacheFile.read(file));
        Files.writeString(file, "[{\"uuid\":");
        assertEquals(Map.of(), UserCacheFile.read(file));
        Files.writeString(file, "{}");
        assertEquals(Map.of(), UserCacheFile.read(file));
    }

    @Test
    void skipsBrokenEntriesAndPrefersTheNewest() throws Exception {
        Path file = dir.resolve("usercache.json");
        Files.writeString(file, "[{\"uuid\":\"nope\",\"name\":\"X\"},{\"name\":\"NoId\"},5,"
                + "{\"uuid\":\"" + A + "\",\"name\":\"New\"},{\"uuid\":\"" + A + "\",\"name\":\"Old\"}]");
        assertEquals(Map.of(A, "New"), UserCacheFile.read(file));
    }
}
