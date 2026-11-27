package cz.mmartis.playrewards.papi;

import cz.mmartis.playrewards.PlayRewardsPlugin;
import cz.mmartis.playrewards.config.TimeFormat;
import cz.mmartis.playrewards.logic.DailyStreak;
import cz.mmartis.playrewards.storage.Storage;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * %playrewards_...% placeholders. PlaceholderAPI may call this from any thread, so it only reads caches
 * (the per-player view and the top list), never the database or other Bukkit API.
 * Registered only when PlaceholderAPI is enabled. Players who are not online get an empty text.
 */
public final class PlayRewardsExpansion extends PlaceholderExpansion {

    private static final Pattern TOP = Pattern.compile("top_(\\d{1,2})_(name|time)");

    private final PlayRewardsPlugin plugin;
    private final String version;

    public PlayRewardsExpansion(PlayRewardsPlugin plugin) {
        this.plugin = plugin;
        this.version = plugin.getPluginMeta().getVersion();
    }

    @Override
    public @NotNull String getIdentifier() {
        return "playrewards";
    }

    @Override
    public @NotNull String getAuthor() {
        return "mmartis";
    }

    @Override
    public @NotNull String getVersion() {
        return version;
    }

    /** Internal expansion: must survive /papi reload. */
    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        String key = params.toLowerCase(Locale.ROOT);
        Matcher top = TOP.matcher(key);
        if (top.matches()) {
            int rank = Integer.parseInt(top.group(1));
            List<Storage.TopEntry> entries = plugin.top();
            if (rank < 1 || rank > entries.size()) {
                return "";
            }
            Storage.TopEntry entry = entries.get(rank - 1);
            return top.group(2).equals("name") ? entry.name() : TimeFormat.format(entry.playtime());
        }
        PlayRewardsPlugin.View view = player == null ? null : plugin.view(player.getUniqueId());
        return switch (key) {
            case "playtime" -> view == null ? "" : TimeFormat.format(view.playtime());
            case "hours" -> view == null ? "" : String.valueOf(view.playtime() / 3600);
            case "streak" -> view == null ? "" : String.valueOf(DailyStreak.current(view.lastDaily(), view.streak(), plugin.today()));
            case "daily_available" -> view == null ? "" : String.valueOf(available(view, plugin.today()));
            case "next_milestone" -> view == null || view.nextMilestoneIn() < 0 ? "" : TimeFormat.format(view.nextMilestoneIn());
            default -> null; // PlaceholderAPI leaves an unknown placeholder as it is
        };
    }

    private static boolean available(PlayRewardsPlugin.View view, LocalDate today) {
        return DailyStreak.next(view.lastDaily(), view.streak(), today) > 0;
    }
}
