package com.wt.mse.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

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
        assertFalse(config.httpsEnabled());
        assertTrue(config.httpWarnings());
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

        ModConfig config = ModConfig.fromProperties(properties);
        assertEquals(9000, config.port());
        assertFalse(config.httpWarnings());
        assertTrue(config.httpsEnabled());
        assertEquals("127.0.0.1", config.bindAddress());
    }

    @Test
    void rejectsInvalidValues() {
        Properties badPort = new Properties();
        badPort.setProperty("web.port", "70000");
        assertThrows(IllegalArgumentException.class, () -> ModConfig.fromProperties(badPort));

        Properties badBoolean = new Properties();
        badBoolean.setProperty("https.enabled", "maybe");
        assertThrows(IllegalArgumentException.class, () -> ModConfig.fromProperties(badBoolean));
    }
}
