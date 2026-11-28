package cz.mmartis.playrewards.config;

import cz.mmartis.playrewards.logic.DailyStreak;
import org.bukkit.configuration.ConfigurationSection;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** config.yml, checked. Invalid values are reported through {@code warn} and replaced by the default. */
public record PluginConfig(String storageType, Mysql mysql, Duration saveInterval, Duration afkTimeout,
                           boolean countAfk, ZoneId timezone, Duration topRefresh, List<Milestone> milestones,
                           List<DailyReward> dailyRewards) {

    /** storage.mysql; toString leaves the password out, so the record can be logged. */
    public record Mysql(String host, int port, String database, String username, String password) {

        public static final Mysql DEFAULT = new Mysql("localhost", 3306, "playrewards", "root", "");

        public String url() {
            return "jdbc:mysql://" + host + ":" + port + "/" + database;
        }

        @Override
        public String toString() {
            return username + "@" + host + ":" + port + "/" + database;
        }
    }

    /** @param id the name it is stored under (max 64 characters) */
    public record Milestone(String id, Duration after, List<String> commands) {
    }

    /** @param description MiniMessage text for the /daily menu */
    public record DailyReward(String description, List<String> commands) {
    }

    private static final Duration FIVE_MINUTES = Duration.ofMinutes(5);
    private static final int MAX_ID_LENGTH = 64;

    public static final PluginConfig DEFAULT = new PluginConfig("sqlite", Mysql.DEFAULT, FIVE_MINUTES, FIVE_MINUTES, false,
            ZoneId.systemDefault(), FIVE_MINUTES, List.of(),
            Collections.nCopies(DailyStreak.DAYS, new DailyReward("", List.of())));

    public static PluginConfig parse(ConfigurationSection root, Consumer<String> warn) {
        String storage = root.getString("storage.type", "sqlite").trim().toLowerCase(Locale.ROOT);
        return new PluginConfig(storage,
                mysql(root, warn),
                duration(root, "save-interval", warn),
                duration(root, "afk.timeout", warn),
                root.getBoolean("afk.count-afk", false),
                timezone(root.getString("timezone", ""), warn),
                duration(root, "top-refresh", warn),
                milestones(root.getConfigurationSection("milestones"), warn),
                dailyRewards(root.getConfigurationSection("daily-rewards"), warn));
    }

    private static Mysql mysql(ConfigurationSection root, Consumer<String> warn) {
        Mysql def = Mysql.DEFAULT;
        int port = root.getInt("storage.mysql.port", def.port());
        if (port < 1 || port > 65535) {
            warn.accept("storage.mysql.port: '" + port + "' is not a port number, using " + def.port());
            port = def.port();
        }
        return new Mysql(root.getString("storage.mysql.host", def.host()).trim(), port,
                root.getString("storage.mysql.database", def.database()).trim(),
                root.getString("storage.mysql.username", def.username()),
                root.getString("storage.mysql.password", def.password()));
    }

    private static Duration duration(ConfigurationSection root, String path, Consumer<String> warn) {
        String raw = root.getString(path);
        if (raw == null) {
            return FIVE_MINUTES;
        }
        Duration parsed = TimeFormat.parse(raw);
        if (parsed == null || parsed.isZero()) {
            warn.accept(path + ": '" + raw + "' is not a time like 30s, 5m or 1h, using 5m");
            return FIVE_MINUTES;
        }
        return parsed;
    }

    private static ZoneId timezone(String raw, Consumer<String> warn) {
        if (raw.isBlank()) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(raw.trim());
        } catch (DateTimeException e) {
            warn.accept("timezone: unknown timezone '" + raw + "', using the server's (" + ZoneId.systemDefault() + ")");
            return ZoneId.systemDefault();
        }
    }

    private static List<Milestone> milestones(ConfigurationSection section, Consumer<String> warn) {
        List<Milestone> milestones = new ArrayList<>();
        if (section == null) {
            return milestones;
        }
        for (String id : section.getKeys(false)) {
            ConfigurationSection milestone = section.getConfigurationSection(id);
            Duration after = milestone == null ? null : TimeFormat.parse(milestone.getString("after"));
            if (after == null) {
                warn.accept("milestones." + id + ": needs 'after' with a time like 10h or 1h30m, skipped");
            } else if (id.length() > MAX_ID_LENGTH) {
                warn.accept("milestones." + id + ": the name is longer than " + MAX_ID_LENGTH + " characters, skipped");
            } else {
                milestones.add(new Milestone(id, after, List.copyOf(milestone.getStringList("commands"))));
            }
        }
        milestones.sort(Comparator.comparing(Milestone::after));
        return List.copyOf(milestones);
    }

    private static List<DailyReward> dailyRewards(ConfigurationSection section, Consumer<String> warn) {
        List<DailyReward> rewards = new ArrayList<>();
        for (int day = 1; day <= DailyStreak.DAYS; day++) {
            ConfigurationSection reward = section == null ? null : section.getConfigurationSection(String.valueOf(day));
            if (reward == null) {
                warn.accept("daily-rewards: day " + day + " is missing, it gives nothing");
                rewards.add(new DailyReward("", List.of()));
            } else {
                rewards.add(new DailyReward(reward.getString("description", ""), List.copyOf(reward.getStringList("commands"))));
            }
        }
        return List.copyOf(rewards);
    }
}
