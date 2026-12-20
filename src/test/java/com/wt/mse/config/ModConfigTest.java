package com.wt.mse.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModConfigTest {
    @TempDir
    Path dir;

    @Test
    void createsCommentedDefaultFileOnFirstStart() throws Exception {
        ModConfig config = ModConfig.load(dir);

        assertTrue(Files.readString(dir.resolve(ModConfig.FILE_NAME)).contains("# ---- HTTPS ----"));
        assertEquals(ModConfig.defaults(), config);
        assertEquals(8124, config.port());
        assertEquals(10, config.refreshIntervalSeconds());
        assertEquals(7, config.profileRecheckDays());
        assertEquals(1000, config.apiDelayMs());
        assertEquals(3, config.requestTimeoutSeconds());
        assertFalse(config.httpsEnabled());
        assertTrue(config.httpWarnings());
        assertFalse(config.allowEditing(), "the page is read-only unless an admin says otherwise");
        assertTrue(config.offlineUuidsAreBots(true));   // auto follows online-mode
        assertFalse(config.offlineUuidsAreBots(false));
    }

    @Test
    void offlineUuidSettingCanBeForced() {
        Properties properties = new Properties();
        properties.setProperty("bots.offline-uuids-are-bots", "true");
        assertTrue(ModConfig.fromProperties(properties).offlineUuidsAreBots(false));
        properties.setProperty("bots.offline-uuids-are-bots", "false");
        assertFalse(ModConfig.fromProperties(properties).offlineUuidsAreBots(true));
    }

    @Test
    void readsValues() {
        Properties properties = new Properties();
        properties.setProperty("web.port", "9000");
        properties.setProperty("https.enabled", "true");
        properties.setProperty("web.bind-address", " 127.0.0.1 ");
        properties.setProperty("web.http-warnings", "false");
        properties.setProperty("web.allow-editing", "true");
        properties.setProperty("web.request-timeout-seconds", "15");
        properties.setProperty("profile.dominant-stats", "20");
        properties.setProperty("profile.dominant-stats-max", "80");

        ModConfig config = ModConfig.fromProperties(properties);
        assertEquals(20, config.dominantStats());
        assertEquals(80, config.dominantStatsMax());
        assertEquals(10, ModConfig.fromProperties(new Properties()).dominantStats());
        assertEquals(60, ModConfig.fromProperties(new Properties()).dominantStatsMax());
        assertEquals(9000, config.port());
        assertFalse(config.httpWarnings());
        assertTrue(config.allowEditing());
        assertTrue(config.httpsEnabled());
        assertEquals("127.0.0.1", config.bindAddress());
        assertEquals(15, config.requestTimeoutSeconds());
    }

    @Test
    void newSettingsAreAppendedWithoutRewritingTheFile() throws Exception {
        Path file = dir.resolve(ModConfig.FILE_NAME);
        String old = "# my note\r\nweb.port=9000\r\n# web.bind-address=127.0.0.1\r\nhttps.enabled=false"; // no final newline
        Files.writeString(file, old);

        assertEquals(9000, ModConfig.load(dir).port());

        String updated = Files.readString(file);
        assertTrue(updated.startsWith(old + "\r\n"));
        assertTrue(updated.contains("\r\nweb.request-timeout-seconds=3\r\n"));
        assertTrue(updated.contains("# A request that takes longer")); // with its comment
        assertFalse(updated.replace("\r\n", "").contains("\n"));     // same line endings
        assertFalse(updated.contains("\r\nweb.bind-address="));       // commented out counts as present

        ModConfig.load(dir);
        assertEquals(updated, Files.readString(file)); // only once
    }

    @Test
    void everySettingTheCodeReadsIsAddedWhenMissing() throws Exception {
        Set<String> read = new HashSet<>();
        ModConfig.fromProperties(new Properties() {
            @Override
            public String getProperty(String key) {
                read.add(key);
                return null;
            }

            @Override
            public String getProperty(String key, String defaultValue) {
                read.add(key);
                return defaultValue;
            }
        });

        ModConfig.load(dir);
        Path file = dir.resolve(ModConfig.FILE_NAME);
        String template = Files.readString(file);
        for (String key : read) {
            Files.writeString(file, template.replaceAll("(?m)^" + key + "=.*\\n", ""));
            assertEquals(ModConfig.defaults(), ModConfig.load(dir));
            assertTrue(Files.readString(file).contains("\n" + key + "="), key);
        }
    }

    @Test
    void aFileWithAnInvalidValueIsNotTouched() throws Exception {
        Path file = dir.resolve(ModConfig.FILE_NAME);
        Files.writeString(file, "web.port=abc\n");
        assertThrows(IllegalArgumentException.class, () -> ModConfig.load(dir));
        assertEquals("web.port=abc\n", Files.readString(file));
    }

    @Test
    void rejectsInvalidValues() {
        Properties badPort = new Properties();
        badPort.setProperty("web.port", "70000");
        assertThrows(IllegalArgumentException.class, () -> ModConfig.fromProperties(badPort));

        Properties noTimeout = new Properties();
        noTimeout.setProperty("web.request-timeout-seconds", "0");
        assertThrows(IllegalArgumentException.class, () -> ModConfig.fromProperties(noTimeout));

        Properties badBoolean = new Properties();
        badBoolean.setProperty("https.enabled", "maybe");
        assertThrows(IllegalArgumentException.class, () -> ModConfig.fromProperties(badBoolean));
    }
}
