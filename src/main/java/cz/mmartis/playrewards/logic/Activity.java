package cz.mmartis.playrewards.logic;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Active play time of one player, sampled every few seconds. Counts real clock time, not ticks, and at most
 * {@link #MAX_SAMPLE} per sample, so a lag spike or frozen ticks never add minutes at once.
 * Main thread, except {@link #active()}.
 */
public final class Activity {

    public static final Duration MAX_SAMPLE = Duration.ofSeconds(10);

    private final Clock clock;
    private Instant lastSample;
    private volatile Instant lastActive;
    private Object lastPosition;
    private long leftoverMillis;

    /** Starts active: joining counts as activity. */
    public Activity(Clock clock) {
        this.clock = clock;
        this.lastSample = clock.instant();
        this.lastActive = lastSample;
    }

    /** Chat or a command. Any thread (chat events are async). */
    public void active() {
        lastActive = clock.instant();
    }

    /** True after {@code timeout} without moving, turning, chat or a command. */
    public boolean afk(Duration timeout) {
        return Duration.between(lastActive, clock.instant()).compareTo(timeout) >= 0;
    }

    /**
     * @param position where the player stands and looks; any change from the previous sample is activity
     * @return whole seconds to add to the playtime (the rest carries over to the next sample)
     */
    public long sample(Object position, Duration afkTimeout, boolean countAfk) {
        Instant now = clock.instant();
        Duration elapsed = Duration.between(lastSample, now);
        lastSample = now;
        boolean counts = countAfk || !afk(afkTimeout); // decided before this sample's movement: the interval was AFK
        if (lastPosition != null && !lastPosition.equals(position)) {
            lastActive = now;
        }
        lastPosition = position;
        if (!counts || elapsed.isNegative()) {
            return 0;
        }
        long millis = leftoverMillis + Math.min(elapsed.toMillis(), MAX_SAMPLE.toMillis());
        leftoverMillis = millis % 1000;
        return millis / 1000;
    }
}
