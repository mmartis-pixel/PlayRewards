package cz.mmartis.playrewards.logic;

import cz.mmartis.playrewards.TestClock;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DailyStreakTest {

    private static final ZoneId PRAGUE = ZoneId.of("Europe/Prague");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 20);

    @Test
    void firstClaimIsDayOne() {
        assertEquals(1, DailyStreak.next(null, 0, TODAY));
    }

    @Test
    void claimedYesterdayContinuesTheStreak() {
        assertEquals(2, DailyStreak.next(TODAY.minusDays(1), 1, TODAY));
        assertEquals(7, DailyStreak.next(TODAY.minusDays(1), 6, TODAY));
    }

    @Test
    void afterDaySevenBackToOne() {
        assertEquals(1, DailyStreak.next(TODAY.minusDays(1), 7, TODAY));
    }

    @Test
    void missedDayStartsOver() {
        assertEquals(1, DailyStreak.next(TODAY.minusDays(2), 5, TODAY));
    }

    @Test
    void alreadyClaimedToday() {
        assertEquals(0, DailyStreak.next(TODAY, 3, TODAY));
    }

    @Test
    void claimDateInTheFutureCountsAsClaimed() {
        // the server clock was moved back; the database refuses this claim too (last_daily_date < today)
        assertEquals(0, DailyStreak.next(TODAY.plusDays(1), 3, TODAY));
    }

    @Test
    void currentStreakDropsToZeroAfterAMissedDay() {
        assertEquals(3, DailyStreak.current(TODAY, 3, TODAY));
        assertEquals(3, DailyStreak.current(TODAY.minusDays(1), 3, TODAY)); // can still continue today
        assertEquals(0, DailyStreak.current(TODAY.minusDays(2), 3, TODAY));
        assertEquals(0, DailyStreak.current(null, 0, TODAY));
    }

    @Test
    void todayIsTheCalendarDayInTheConfiguredZone() {
        TestClock clock = new TestClock(Instant.parse("2026-11-20T22:59:59Z")); // 23:59:59 in Prague (UTC+1)
        assertEquals(LocalDate.of(2026, 11, 20), DailyStreak.today(clock, PRAGUE));
        clock.advanceSeconds(1); // midnight in Prague, still the 20th in UTC
        assertEquals(LocalDate.of(2026, 11, 21), DailyStreak.today(clock, PRAGUE));
        assertEquals(LocalDate.of(2026, 11, 20), DailyStreak.today(clock, ZoneId.of("UTC")));
    }

    @Test
    void playerOnlineOverMidnightGetsTheNextDay() {
        TestClock clock = new TestClock(Instant.parse("2026-11-20T22:30:00Z")); // 23:30 Prague
        LocalDate claimed = DailyStreak.today(clock, PRAGUE);
        clock.advanceSeconds(3600); // 00:30, same session
        assertEquals(2, DailyStreak.next(claimed, 1, DailyStreak.today(clock, PRAGUE)));
    }

    @Test
    void daylightSavingChangesDoNotBreakTheStreak() {
        // spring: 2027-03-28 has 23 hours in Prague
        TestClock spring = new TestClock(Instant.parse("2027-03-27T22:30:00Z")); // 03-27 23:30 CET
        LocalDate before = DailyStreak.today(spring, PRAGUE);
        spring.advanceSeconds(3600); // 03-28 00:30 CET
        assertEquals(2, DailyStreak.next(before, 1, DailyStreak.today(spring, PRAGUE)));
        spring.advanceSeconds(23 * 3600); // 03-29 00:30 CEST: the short day is still one day
        assertEquals(LocalDate.of(2027, 3, 29), DailyStreak.today(spring, PRAGUE));

        // autumn: 2026-10-25 has 25 hours in Prague
        TestClock autumn = new TestClock(Instant.parse("2026-10-24T21:30:00Z")); // 10-24 23:30 CEST
        LocalDate day = DailyStreak.today(autumn, PRAGUE);
        autumn.advanceSeconds(24 * 3600); // 10-25 22:30 CET: the long day is not over yet
        assertEquals(LocalDate.of(2026, 10, 25), DailyStreak.today(autumn, PRAGUE));
        assertEquals(2, DailyStreak.next(day, 1, DailyStreak.today(autumn, PRAGUE)));
    }
}
