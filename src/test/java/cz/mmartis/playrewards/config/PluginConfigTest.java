package cz.mmartis.playrewards.config;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginConfigTest {

    private final List<String> warnings = new ArrayList<>();

    private PluginConfig parse(String yaml) throws InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return PluginConfig.parse(config, warnings::add);
    }

    @Test
    void bundledConfigIsValid() throws IOException, InvalidConfigurationException {
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            PluginConfig config = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(List.of(), warnings);
            assertEquals("sqlite", config.storageType());
            assertEquals(PluginConfig.Mysql.DEFAULT, config.mysql());
            assertEquals(Duration.ofMinutes(5), config.saveInterval());
            assertEquals(Duration.ofMinutes(5), config.afkTimeout());
            assertFalse(config.countAfk());
            assertEquals(ZoneId.of("Europe/Prague"), config.timezone());
            assertEquals(List.of("first-hour", "ten-hours"), config.milestones().stream().map(PluginConfig.Milestone::id).toList());
            assertEquals(Duration.ofHours(1), config.milestones().getFirst().after());
            assertEquals(7, config.dailyRewards().size());
            assertEquals(List.of("minecraft:give %player% minecraft:diamond 3"), config.dailyRewards().get(6).commands());
        }
    }

    @Test
    void invalidValuesWarnAndUseDefaults() throws InvalidConfigurationException {
        PluginConfig config = parse("""
                save-interval: 300
                afk:
                  timeout: 0m
                  count-afk: true
                timezone: Mars/Olympus
                top-refresh: soon
                """);
        assertEquals(Duration.ofMinutes(5), config.saveInterval());
        assertEquals(Duration.ofMinutes(5), config.afkTimeout());
        assertTrue(config.countAfk());
        assertEquals(ZoneId.systemDefault(), config.timezone());
        assertEquals(Duration.ofMinutes(5), config.topRefresh());
        assertEquals(4 + 7, warnings.size(), warnings.toString()); // 4 values + 7 missing daily days
    }

    @Test
    void brokenMilestonesAreSkippedAndTheRestSortedByTime() throws InvalidConfigurationException {
        PluginConfig config = parse("""
                milestones:
                  late:
                    after: 2h
                    commands: ["a"]
                  early:
                    after: 30m
                  noafter:
                    commands: ["b"]
                  badtime:
                    after: ten hours
                  notasection: 5
                """);
        assertEquals(List.of("early", "late"), config.milestones().stream().map(PluginConfig.Milestone::id).toList());
        assertEquals(List.of(), config.milestones().getFirst().commands());
        assertEquals(3, warnings.stream().filter(w -> w.startsWith("milestones.")).count(), warnings.toString());
    }

    @Test
    void mysqlSettingsWithDefaults() throws InvalidConfigurationException {
        PluginConfig config = parse("""
                storage:
                  type: MySQL
                  mysql:
                    host: db.example.net
                    database: survival
                    password: secret
                """);
        assertEquals("mysql", config.storageType());
        assertEquals(new PluginConfig.Mysql("db.example.net", 3306, "survival", "root", "secret"), config.mysql());
        assertEquals("jdbc:mysql://db.example.net:3306/survival", config.mysql().url());
        assertFalse(config.mysql().toString().contains("secret"), "the password must never reach a log");
        assertEquals(PluginConfig.Mysql.DEFAULT, parse("").mysql());
    }

    @Test
    void invalidMysqlPortWarns() throws InvalidConfigurationException {
        assertEquals(3306, parse("storage: {mysql: {port: 99999}}").mysql().port());
        assertEquals(1, warnings.stream().filter(w -> w.startsWith("storage.mysql.port")).count(), warnings.toString());
    }

    @Test
    void missingDailyDayGivesNothing() throws InvalidConfigurationException {
        PluginConfig config = parse("""
                daily-rewards:
                  1:
                    description: "<gray>bread"
                    commands: ["give"]
                """);
        assertEquals("<gray>bread", config.dailyRewards().getFirst().description());
        assertEquals(List.of(), config.dailyRewards().get(1).commands());
        assertEquals(6, warnings.size());
    }
}
