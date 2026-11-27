package cz.mmartis.playrewards.logic;

import cz.mmartis.playrewards.TestClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityTest {

    private static final Duration AFK = Duration.ofMinutes(5);

    private final TestClock clock = new TestClock();
    private final Activity activity = new Activity(clock);
    private int step;

    /** Five seconds later, at a new position. */
    private long moved() {
        clock.advanceSeconds(5);
        return activity.sample("pos" + ++step, AFK, false);
    }

    private long still(long seconds) {
        clock.advanceSeconds(seconds);
        return activity.sample("still", AFK, false);
    }

    @Test
    void countsRealClockTimeBetweenSamples() {
        assertEquals(5, moved());
        clock.advanceSeconds(7);
        assertEquals(7, activity.sample("x", AFK, false));
    }

    @Test
    void atMostTenSecondsPerSample() {
        clock.advanceSeconds(90); // lag spike or frozen ticks
        assertEquals(10, activity.sample("a", AFK, false));
    }

    @Test
    void clockGoingBackAddsNothing() {
        clock.advanceSeconds(-30);
        assertEquals(0, activity.sample("a", AFK, false));
        assertEquals(5, moved());
    }

    @Test
    void partSecondsCarryOver() {
        clock.advanceMillis(2500);
        assertEquals(2, activity.sample("a", AFK, false));
        clock.advanceMillis(2500);
        assertEquals(3, activity.sample("b", AFK, false));
    }

    @Test
    void standingStillCountsUntilTheTimeoutThenStops() {
        long counted = 0;
        for (int i = 0; i < 60; i++) { // 5 minutes without moving
            counted += still(5);
        }
        assertEquals(295, counted); // the sample that reaches the timeout no longer counts
        assertTrue(activity.afk(AFK));
        assertEquals(0, still(5));
        assertEquals(0, still(5));
    }

    @Test
    void movingAgainCountsFromTheNextSample() {
        for (int i = 0; i < 61; i++) {
            still(5);
        }
        assertEquals(0, moved()); // this interval was still AFK
        assertFalse(activity.afk(AFK));
        assertEquals(5, moved());
    }

    @Test
    void turningCountsAsActivity() {
        for (int i = 0; i < 59; i++) {
            still(5);
        }
        clock.advanceSeconds(5);
        activity.sample("still, looking elsewhere", AFK, false);
        assertFalse(activity.afk(AFK));
    }

    @Test
    void chatOrCommandCountsAsActivity() {
        for (int i = 0; i < 61; i++) {
            still(5);
        }
        assertTrue(activity.afk(AFK));
        activity.active();
        assertFalse(activity.afk(AFK));
        assertEquals(5, still(5));
    }

    @Test
    void countAfkCountsEverything() {
        long counted = 0;
        for (int i = 0; i < 120; i++) {
            clock.advanceSeconds(5);
            counted += activity.sample("still", AFK, true);
        }
        assertEquals(600, counted);
    }
}
