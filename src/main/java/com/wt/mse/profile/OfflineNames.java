package com.wt.mse.profile;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Finds the names behind offline-mode UUIDs. Such a UUID is a hash of {@code OfflinePlayer:<name>}, so short names,
 * like those of Carpet bots ({@code 1}, {@code T1}), can be found by hashing every possible one.
 */
final class OfflineNames
{
    /** About 290,000 hashes, well under a second. Each further character multiplies that by 66. */
    private static final int MAX_LENGTH = 3;
    /** What {@code /player <name> spawn} accepts. */
    private static final char[] CHARACTERS =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-.+".toCharArray();

    private OfflineNames()
    {
    }

    /** True if this is the offline-mode UUID of exactly this name (case matters). */
    static boolean isNameOf(String name, UUID uuid)
    {
        return uuid.equals(UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8)));
    }

    /** The names, as they were hashed, of those {@code uuids} that come from a short name. */
    static Map<UUID, String> find(Set<UUID> uuids)
    {
        Map<UUID, String> found = new HashMap<>();
        search("", uuids, found);
        return found;
    }

    private static void search(String prefix, Set<UUID> uuids, Map<UUID, String> found)
    {
        for(char character : CHARACTERS)
        {
            String name = prefix + character;
            UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
            if(uuids.contains(uuid))
            {
                found.put(uuid, name);
            }
            if(name.length() < MAX_LENGTH)
            {
                search(name, uuids, found);
            }
        }
    }
}
