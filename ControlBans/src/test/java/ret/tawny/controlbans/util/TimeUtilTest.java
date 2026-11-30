package ret.tawny.controlbans.util;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimeUtilTest {

    @Test
    void relativeScheduleTimesAreInTheFuture() {
        long now = System.currentTimeMillis();
        long parsed = TimeUtil.parseScheduleTime("2h");
        assertTrue(parsed > now, "relative schedule must be in the future");
        assertTrue(Math.abs(parsed - (now + 7200_000L)) < 5000L, "2h should be ~7200s from now");
    }

    @Test
    void explicitPlusPrefixIsRelative() {
        long now = System.currentTimeMillis();
        long parsed = TimeUtil.parseScheduleTime("+30m");
        assertTrue(Math.abs(parsed - (now + 1800_000L)) < 5000L);
    }

    @Test
    void bareNumbersAreSeconds() {
        long now = System.currentTimeMillis();
        long parsed = TimeUtil.parseScheduleTime("600");
        assertTrue(Math.abs(parsed - (now + 600_000L)) < 5000L);
    }

    @Test
    void nowIsImmediate() {
        long now = System.currentTimeMillis();
        long parsed = TimeUtil.parseScheduleTime("now");
        assertTrue(Math.abs(parsed - now) < 5000L);
    }

    @Test
    void absoluteDateTimeIsParsed() {
        TimeUtil.configure("yyyy-MM-dd HH:mm:ss", "UTC");
        long parsed = TimeUtil.parseScheduleTime("2030-06-15 12:30");
        LocalDateTime expected = LocalDateTime.of(2030, 6, 15, 12, 30);
        assertEquals(expected.atZone(ZoneId.of("UTC")).toInstant().toEpochMilli(), parsed);
    }

    @Test
    void absoluteIsoDateTimeIsParsed() {
        TimeUtil.configure("yyyy-MM-dd HH:mm:ss", "UTC");
        long parsed = TimeUtil.parseScheduleTime("2030-06-15T12:30:15");
        LocalDateTime expected = LocalDateTime.of(2030, 6, 15, 12, 30, 15);
        assertEquals(expected.atZone(ZoneId.of("UTC")).toInstant().toEpochMilli(), parsed);
    }

    @Test
    void timeOnlyRollsToTomorrowWhenAlreadyPast() {
        TimeUtil.configure("yyyy-MM-dd HH:mm:ss", "UTC");
        LocalDateTime now = LocalDateTime.now(ZoneId.of("UTC"));
        int hour = (now.getHour() + 2) % 24;
        String raw = String.format("%02d:30", hour);
        long parsed = TimeUtil.parseScheduleTime(raw);
        LocalDateTime parsedTime = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(parsed), ZoneId.of("UTC"));
        assertEquals(hour, parsedTime.getHour());
        assertTrue(parsedTime.isAfter(now), "time-only schedule must resolve to a future moment");
    }

    @Test
    void invalidScheduleTimesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> TimeUtil.parseScheduleTime(""));
        assertThrows(IllegalArgumentException.class, () -> TimeUtil.parseScheduleTime(null));
        assertThrows(IllegalArgumentException.class, () -> TimeUtil.parseScheduleTime("not-a-time"));
        assertThrows(IllegalArgumentException.class, () -> TimeUtil.parseScheduleTime("2030-13-45 99:99"));
        assertThrows(IllegalArgumentException.class, () -> TimeUtil.parseScheduleTime("-5m"));
    }

    @Test
    void durationParsingStillWorks() {
        assertEquals(86400L, TimeUtil.parseDuration("1d"));
        assertEquals(3600L, TimeUtil.parseDuration("1h"));
        assertEquals(31536000L, TimeUtil.parseDuration("1y"));
        assertEquals(90L, TimeUtil.parseDuration("1m30s"));
        assertEquals(60L, TimeUtil.parseDuration("60"));
        assertThrows(IllegalArgumentException.class, () -> TimeUtil.parseDuration("0s"));
        assertThrows(IllegalArgumentException.class, () -> TimeUtil.parseDuration("-1h"));
    }

    @Test
    void formatDurationIsReadable() {
        assertEquals("1d 1h 1m 1s", TimeUtil.formatDuration(Duration.ofDays(1).toSeconds() + 3661));
        assertEquals("permanent", TimeUtil.formatDuration(0));
    }

    @Test
    void dateAndTimeTokensAreDetected() {
        assertTrue(TimeUtil.looksLikeDate("2030-01-01"));
        assertTrue(TimeUtil.looksLikeDate("11-02"));
        assertTrue(TimeUtil.looksLikeTime("12:00"));
        assertTrue(TimeUtil.looksLikeTime("12:00:30"));
        assertTrue(TimeUtil.looksLikeTime("9:05"));
    }

    @Test
    void nonDateAndTimeTokensAreRejected() {
        assertFalse(TimeUtil.looksLikeDate("12:00"));
        assertFalse(TimeUtil.looksLikeDate("2h"));
        assertFalse(TimeUtil.looksLikeDate(null));
        assertFalse(TimeUtil.looksLikeTime("2030-01-01"));
        assertFalse(TimeUtil.looksLikeTime("now"));
        assertFalse(TimeUtil.looksLikeTime(null));
    }

    @Test
    void joinedAbsoluteScheduleTimeIsParsed() {
        TimeUtil.configure("yyyy-MM-dd HH:mm:ss", "UTC");
        long parsed = TimeUtil.parseScheduleTime("2030-01-01" + " " + "12:00");
        LocalDateTime expected = LocalDateTime.of(2030, 1, 1, 12, 0);
        assertEquals(expected.atZone(ZoneId.of("UTC")).toInstant().toEpochMilli(), parsed);
    }

    @Test
    void durationToMillisecondsRejectsOverflow() {
        assertThrows(IllegalArgumentException.class,
                () -> TimeUtil.durationToMillis(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class,
                () -> TimeUtil.addDuration(Long.MAX_VALUE, 1L));
    }

    @Test
    void relativeScheduleRejectsMillisecondOverflow() {
        assertThrows(IllegalArgumentException.class,
                () -> TimeUtil.parseScheduleTime(String.valueOf(Long.MAX_VALUE)));
    }
}
