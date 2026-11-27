package cz.mmartis.playrewards.config;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Times as admins write them ("10h", "1h30m") and as players read them ("1d 2h 3m"). */
public final class TimeFormat {

    private static final Pattern VALID = Pattern.compile("(\\d{1,9}[dhms])+");
    private static final Pattern PART = Pattern.compile("(\\d{1,9})([dhms])");

    private TimeFormat() {
    }

    /** Units d, h, m, s, combined without spaces ("1h30m"), case-insensitive. @return null when invalid */
    public static Duration parse(String text) {
        if (text == null) {
            return null;
        }
        String input = text.trim().toLowerCase(Locale.ROOT);
        if (!VALID.matcher(input).matches()) {
            return null;
        }
        Matcher part = PART.matcher(input);
        Duration total = Duration.ZERO;
        while (part.find()) {
            long amount = Long.parseLong(part.group(1));
            total = total.plus(switch (part.group(2)) {
                case "d" -> Duration.ofDays(amount);
                case "h" -> Duration.ofHours(amount);
                case "m" -> Duration.ofMinutes(amount);
                default -> Duration.ofSeconds(amount);
            });
        }
        return total;
    }

    /** Whole minutes: "0m", "5h 3m", "2d 0h 7m". */
    public static String format(long seconds) {
        long minutes = Math.max(0, seconds) / 60;
        long days = minutes / 1440;
        long hours = minutes / 60 % 24;
        if (days > 0) {
            return "%dd %dh %dm".formatted(days, hours, minutes % 60);
        }
        return hours > 0 ? "%dh %dm".formatted(hours, minutes % 60) : minutes + "m";
    }
}
