package ret.tawny.controlbans.util;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TimeUtil {

    private static final Pattern DURATION_PATTERN = Pattern.compile(
            "(?:(\\d+)\\s*y)?\\s*" +
                    "(?:(\\d+)\\s*mo)?\\s*" +
                    "(?:(\\d+)\\s*w)?\\s*" +
                    "(?:(\\d+)\\s*d)?\\s*" +
                    "(?:(\\d+)\\s*h)?\\s*" +
                    "(?:(\\d+)\\s*m)?\\s*" +
                    "(?:(\\d+)\\s*s)?",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern INVALID_CHARS = Pattern.compile("[^a-z0-9\\s]", Pattern.CASE_INSENSITIVE);

    /** Absolute date/time formats accepted by {@link #parseScheduleTime(String)}. */
    private static final List<DateTimeFormatter> ABSOLUTE_FORMATTERS = List.of(
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    );

    /** "23:30" — today (or tomorrow if already past) at that wall-clock time. */
    private static final Pattern TIME_ONLY_PATTERN = Pattern.compile("^(\\d{1,2}):(\\d{2})$");

    /** "11-02 23:30" — this year, month and day. */
    private static final Pattern MONTH_DAY_PATTERN = Pattern.compile("^(\\d{1,2})-(\\d{1,2}) (\\d{1,2}):(\\d{2})$");

    /** A calendar date without a time part: "2030-01-01" or "11-02". */
    private static final Pattern DATE_ONLY_PATTERN = Pattern.compile("^\\d{4}-\\d{1,2}-\\d{1,2}$|^\\d{1,2}-\\d{1,2}$");

    /** A wall-clock time without a date part: "12:00" or "12:00:30". */
    private static final Pattern TIME_TOKEN_PATTERN = Pattern.compile("^\\d{1,2}:\\d{2}(:\\d{2})?$");

    // Configurable formatter — defaults to UTC and config.yml default pattern, updated by ConfigManager
    private static volatile ZoneId configuredZone = ZoneId.of("UTC");
    private static volatile String configuredPattern = "yyyy-MM-dd HH:mm:ss";
    private static volatile DateTimeFormatter configuredFormatter = DateTimeFormatter
            .ofPattern(configuredPattern)
            .withZone(configuredZone);

    private static final DateTimeFormatter FALLBACK_FORMATTER = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.of("UTC"));

    /**
     * Called by ConfigManager after loading config.yml to keep timestamps consistent across the network.
     */
    public static void configure(String datePattern, String timezoneId) {
        try {
            ZoneId zone = (timezoneId == null || timezoneId.isBlank()) ? ZoneId.of("UTC") : ZoneId.of(timezoneId.trim());
            String pattern = (datePattern == null || datePattern.isBlank()) ? "yyyy-MM-dd HH:mm:ss" : datePattern.trim();
            DateTimeFormatter fmt = DateTimeFormatter.ofPattern(pattern).withZone(zone);
            configuredZone = zone;
            configuredPattern = pattern;
            configuredFormatter = fmt;
        } catch (Exception ignored) {
            configuredZone = ZoneId.of("UTC");
            configuredPattern = "yyyy-MM-dd HH:mm:ss";
            configuredFormatter = FALLBACK_FORMATTER;
        }
    }

    public static long parseDuration(String input) {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("Duration cannot be empty");
        }

        String trimmed = input.trim();

        // Fast reject: contains character that can never be part of a duration token
        if (INVALID_CHARS.matcher(trimmed).find()) {
            throw new IllegalArgumentException("Invalid duration format: " + input);
        }

        String cleanInput = trimmed.replaceAll("\\s+", "");
        if (cleanInput.isEmpty()) {
            throw new IllegalArgumentException("Invalid duration format: " + input);
        }

        // Bare number like "3600" — treat as seconds (must precede regex which requires a suffix).
        if (cleanInput.matches("\\d+")) {
            try {
                long bare = Long.parseLong(cleanInput);
                if (bare <= 0) throw new IllegalArgumentException("Duration must be greater than 0");
                return bare;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Duration overflow: " + input);
            }
        }

        Matcher matcher = DURATION_PATTERN.matcher(cleanInput);

        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid duration format: " + input);
        }

        long totalSeconds = 0;
        boolean found = false;

        try {
            if (matcher.group(1) != null) { totalSeconds = Math.addExact(totalSeconds, Math.multiplyExact(Long.parseLong(matcher.group(1)), 31536000L)); found = true; }
            if (matcher.group(2) != null) { totalSeconds = Math.addExact(totalSeconds, Math.multiplyExact(Long.parseLong(matcher.group(2)), 2592000L)); found = true; }
            if (matcher.group(3) != null) { totalSeconds = Math.addExact(totalSeconds, Math.multiplyExact(Long.parseLong(matcher.group(3)), 604800L)); found = true; }
            if (matcher.group(4) != null) { totalSeconds = Math.addExact(totalSeconds, Math.multiplyExact(Long.parseLong(matcher.group(4)), 86400L)); found = true; }
            if (matcher.group(5) != null) { totalSeconds = Math.addExact(totalSeconds, Math.multiplyExact(Long.parseLong(matcher.group(5)), 3600L)); found = true; }
            if (matcher.group(6) != null) { totalSeconds = Math.addExact(totalSeconds, Math.multiplyExact(Long.parseLong(matcher.group(6)), 60L)); found = true; }
            if (matcher.group(7) != null) { totalSeconds = Math.addExact(totalSeconds, Long.parseLong(matcher.group(7))); found = true; }
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Duration overflow: " + input);
        }

        if (!found) {
            throw new IllegalArgumentException("Invalid duration format: " + input);
        }

        if (totalSeconds <= 0) throw new IllegalArgumentException("Duration must be greater than 0");
        return totalSeconds;
    }

    /** Converts seconds to milliseconds without allowing long overflow. */
    public static long durationToMillis(long seconds) {
        try {
            return Math.multiplyExact(seconds, 1000L);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Duration overflow", exception);
        }
    }

    /** Adds a duration in seconds to an epoch-millisecond timestamp safely. */
    public static long addDuration(long epochMillis, long seconds) {
        try {
            return Math.addExact(epochMillis, durationToMillis(seconds));
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Duration overflow", exception);
        }
    }

    /**
     * Parses a scheduled execution time into an epoch-millisecond timestamp.
     *
     * <p>Accepted forms:</p>
     * <ul>
     *     <li>{@code now} — execute immediately</li>
     *     <li>{@code +2h} / {@code 2h} / {@code 3600} — relative to now</li>
     *     <li>{@code 2026-11-02 23:30} / {@code 2026-11-02T23:30:15} — absolute</li>
     *     <li>{@code 23:30} — today at that time (tomorrow if already passed)</li>
     *     <li>{@code 11-02 23:30} — this year at that date/time</li>
     * </ul>
     *
     * <p>Absolute times are interpreted in the configured server timezone.</p>
     *
     * @throws IllegalArgumentException when the input cannot be understood
     */
    public static long parseScheduleTime(String input) {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("Schedule time cannot be empty");
        }

        String trimmed = input.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if (lower.equals("now") || lower.equals("immediate")) {
            return System.currentTimeMillis();
        }

        // Explicit relative form: "+2h"
        if (lower.startsWith("+")) {
            long seconds = parseDuration(trimmed.substring(1));
            return addDuration(System.currentTimeMillis(), seconds);
        }

        // Wall-clock only: "23:30"
        Matcher timeOnly = TIME_ONLY_PATTERN.matcher(trimmed);
        if (timeOnly.matches()) {
            return resolveTimeOnly(Integer.parseInt(timeOnly.group(1)), Integer.parseInt(timeOnly.group(2)));
        }

        // Month-day + time: "11-02 23:30"
        Matcher monthDay = MONTH_DAY_PATTERN.matcher(trimmed);
        if (monthDay.matches()) {
            try {
                int month = Integer.parseInt(monthDay.group(1));
                int day = Integer.parseInt(monthDay.group(2));
                int hour = Integer.parseInt(monthDay.group(3));
                int minute = Integer.parseInt(monthDay.group(4));
                LocalDateTime dateTime = LocalDate.of(LocalDate.now(configuredZone).getYear(), month, day)
                        .atTime(hour, minute);
                return dateTime.atZone(configuredZone).toInstant().toEpochMilli();
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid schedule time: " + input);
            }
        }

        // Absolute date + time: "2026-11-02 23:30"
        if (trimmed.contains("-") || trimmed.contains("/")) {
            for (DateTimeFormatter formatter : ABSOLUTE_FORMATTERS) {
                try {
                    TemporalAccessor parsed = formatter.parse(trimmed);
                    LocalDateTime dateTime = LocalDateTime.from(parsed);
                    return dateTime.atZone(configuredZone).toInstant().toEpochMilli();
                } catch (Exception ignored) {
                    // Try the next supported format.
                }
            }
            throw new IllegalArgumentException("Invalid absolute schedule time: " + input
                    + " (expected yyyy-MM-dd HH:mm)");
        }

        // Everything else is relative to now ("2h", "30m", "3600").
        long seconds = parseDuration(trimmed);
        return addDuration(System.currentTimeMillis(), seconds);
    }

    /**
     * Returns {@code true} when the token is a calendar date without a time
     * part, e.g. {@code 2030-01-01} or {@code 11-02}.
     *
     * <p>Used to join an absolute date and time that arrived as two separate
     * command arguments ({@code 2030-01-01 12:00}) back into one value.</p>
     */
    public static boolean looksLikeDate(String token) {
        return token != null && DATE_ONLY_PATTERN.matcher(token.trim()).matches();
    }

    /**
     * Returns {@code true} when the token is a wall-clock time without a date
     * part, e.g. {@code 12:00} or {@code 12:00:30}.
     */
    public static boolean looksLikeTime(String token) {
        return token != null && TIME_TOKEN_PATTERN.matcher(token.trim()).matches();
    }

    /** Resolves "HH:mm" to today in the configured zone, rolling to tomorrow when already past. */
    private static long resolveTimeOnly(int hour, int minute) {
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            throw new IllegalArgumentException("Invalid time of day: " + hour + ":" + minute);
        }
        LocalDateTime now = LocalDateTime.now(configuredZone);
        LocalDateTime target = now.toLocalDate().atTime(hour, minute);
        if (!target.isAfter(now)) {
            target = target.plusDays(1);
        }
        return target.atZone(configuredZone).toInstant().toEpochMilli();
    }

    public static String formatDuration(long seconds) {        if (seconds <= 0) return "permanent";
        // Preserve exact display for large durations: keep days as primary unit for readability,
        // but avoid Duration overflow for extreme values ( > 1e9 days still safe with Duration)
        try {
            Duration duration = Duration.ofSeconds(seconds);
            StringBuilder sb = new StringBuilder();
            long days = duration.toDays();
            if (days > 0) { sb.append(days).append("d "); duration = duration.minusDays(days); }
            long hours = duration.toHours();
            if (hours > 0) { sb.append(hours).append("h "); duration = duration.minusHours(hours); }
            long minutes = duration.toMinutes();
            if (minutes > 0) { sb.append(minutes).append("m "); duration = duration.minusMinutes(minutes); }
            long secs = duration.getSeconds();
            if (secs > 0 || sb.length() == 0) sb.append(secs).append("s");
            return sb.toString().trim();
        } catch (Exception e) {
            // Fallback for overflow edge: manual calculation
            long days = seconds / 86400;
            long rem = seconds % 86400;
            long hours = rem / 3600; rem %= 3600;
            long mins = rem / 60; long secs = rem % 60;
            StringBuilder sb = new StringBuilder();
            if (days > 0) sb.append(days).append("d ");
            if (hours > 0) sb.append(hours).append("h ");
            if (mins > 0) sb.append(mins).append("m ");
            if (secs > 0 || sb.length() == 0) sb.append(secs).append("s");
            return sb.toString().trim();
        }
    }

    public static String formatDate(long timestamp) {
        try {
            return configuredFormatter.format(Instant.ofEpochMilli(timestamp));
        } catch (Exception e) {
            return FALLBACK_FORMATTER.format(Instant.ofEpochMilli(timestamp));
        }
    }

    /**
     * Explicit formatting with custom zone/pattern — used by exports where config may be overridden.
     */
    public static String formatDate(long timestamp, String pattern, String timezoneId) {
        try {
            ZoneId zone = (timezoneId == null || timezoneId.isBlank()) ? configuredZone : ZoneId.of(timezoneId.trim());
            String pat = (pattern == null || pattern.isBlank()) ? configuredPattern : pattern.trim();
            DateTimeFormatter fmt = DateTimeFormatter.ofPattern(pat).withZone(zone);
            return fmt.format(Instant.ofEpochMilli(timestamp));
        } catch (Exception e) {
            return FALLBACK_FORMATTER.format(Instant.ofEpochMilli(timestamp));
        }
    }
}