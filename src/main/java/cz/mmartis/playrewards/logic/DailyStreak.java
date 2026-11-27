package cz.mmartis.playrewards.logic;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** The daily reward streak: one claim per calendar day in the configured zone, days 1 to 7, then 1 again. */
public final class DailyStreak {

    public static final int DAYS = 7;

    private DailyStreak() {
    }

    public static LocalDate today(Clock clock, ZoneId zone) {
        return LocalDate.ofInstant(clock.instant(), zone);
    }

    /**
     * @param lastClaim day of the last claim, null if never
     * @param streak    streak day of the last claim
     * @return the streak day a claim today gives (1 to 7), or 0 when today is already claimed
     */
    public static int next(LocalDate lastClaim, int streak, LocalDate today) {
        if (lastClaim == null) {
            return 1;
        }
        if (!lastClaim.isBefore(today)) {
            return 0;
        }
        return lastClaim.plusDays(1).equals(today) ? streak % DAYS + 1 : 1;
    }

    /** The streak as the player sees it: 0 once a day was missed. */
    public static int current(LocalDate lastClaim, int streak, LocalDate today) {
        return lastClaim != null && !lastClaim.plusDays(1).isBefore(today) ? streak : 0;
    }
}
