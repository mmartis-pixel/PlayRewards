package cz.mmartis.playrewards.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TimeFormatTest {

    @Test
    void parsesSingleUnits() {
        assertEquals(Duration.ofHours(10), TimeFormat.parse("10h"));
        assertEquals(Duration.ofMinutes(30), TimeFormat.parse("30m"));
        assertEquals(Duration.ofSeconds(45), TimeFormat.parse("45s"));
        assertEquals(Duration.ofDays(2), TimeFormat.parse("2d"));
    }

    @Test
    void parsesCombinationsCaseAndSpaces() {
        assertEquals(Duration.ofMinutes(90), TimeFormat.parse("1h30m"));
        assertEquals(Duration.ofDays(1).plusHours(2).plusMinutes(3).plusSeconds(4), TimeFormat.parse(" 1D2H3M4S "));
        assertEquals(Duration.ZERO, TimeFormat.parse("0m"));
    }

    @Test
    void rejectsInvalid() {
        assertNull(TimeFormat.parse(null));
        assertNull(TimeFormat.parse(""));
        assertNull(TimeFormat.parse("10"));      // no unit: hours or minutes?
        assertNull(TimeFormat.parse("h"));
        assertNull(TimeFormat.parse("10x"));
        assertNull(TimeFormat.parse("1h 30m")); // one word only, like in a command argument
        assertNull(TimeFormat.parse("-5m"));
        assertNull(TimeFormat.parse("1.5h"));
        assertNull(TimeFormat.parse("9999999999d"));
    }

    @Test
    void formatsPlaytime() {
        assertEquals("0m", TimeFormat.format(0));
        assertEquals("0m", TimeFormat.format(59));
        assertEquals("1m", TimeFormat.format(60));
        assertEquals("1h 0m", TimeFormat.format(3600));
        assertEquals("23h 59m", TimeFormat.format(86_399));
        assertEquals("1d 0h 0m", TimeFormat.format(86_400));
        assertEquals("12d 3h 4m", TimeFormat.format(12 * 86_400 + 3 * 3600 + 4 * 60 + 5));
        assertEquals("0m", TimeFormat.format(-10));
    }
}
