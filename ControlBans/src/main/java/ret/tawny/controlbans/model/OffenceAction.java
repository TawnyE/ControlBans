package ret.tawny.controlbans.model;

import ret.tawny.controlbans.util.TimeUtil;

import java.util.Locale;

/**
 * A single punishment action inside an offence tier.
 *
 * <p>Self-contained on purpose: the model package must not depend on the
 * service package, so the legacy {@code EscalationService.ActionSpec} and this
 * record are two shapes for the same idea. {@code EscalationService} converts
 * between them.</p>
 *
 * @param type           the punishment to apply
 * @param durationSeconds the duration in seconds; {@code -1} when permanent
 * @param permanent      {@code true} for permanent punishments
 */
public record OffenceAction(PunishmentType type, long durationSeconds, boolean permanent) {

    public OffenceAction {
        if (type == null) {
            throw new IllegalArgumentException("OffenceAction type must not be null");
        }
        if (!permanent && durationSeconds <= 0) {
            throw new IllegalArgumentException("A temporary offence action needs a positive duration");
        }
    }

    /**
     * Parses the action format used in {@code offences.yml}:
     * {@code "MUTE"} for a permanent punishment and {@code "TEMPBAN 7d"} for a
     * temporary one.
     *
     * @throws IllegalArgumentException when the action is blank, uses an unknown
     *                                  punishment type, gives a permanent type a
     *                                  duration, gives a temporary type no duration,
     *                                  or carries an unparsable duration
     */
    public static OffenceAction parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("blank action");
        }
        String trimmed = raw.trim();
        String[] parts = trimmed.split("\\s+", 2);

        PunishmentType type;
        try {
            type = PunishmentType.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown punishment type '" + parts[0] + "'");
        }

        boolean permanentType = !type.isTemporary();
        if (parts.length == 1) {
            if (permanentType) {
                return permanent(type);
            }
            throw new IllegalArgumentException("'" + parts[0] + "' is a temporary type and needs a duration");
        }

        String durationPart = parts[1].trim();
        if (permanentType) {
            throw new IllegalArgumentException("'" + parts[0] + "' is permanent and must not have a duration");
        }
        long seconds;
        try {
            seconds = TimeUtil.parseDuration(durationPart);
        } catch (Exception e) {
            throw new IllegalArgumentException("could not parse duration '" + durationPart + "'");
        }
        return temporary(type, seconds);
    }

    /** Creates a permanent action of the given type. */
    public static OffenceAction permanent(PunishmentType type) {
        return new OffenceAction(type, -1L, true);
    }

    /** Creates a temporary action of the given type and duration. */
    public static OffenceAction temporary(PunishmentType type, long durationSeconds) {
        return new OffenceAction(type, durationSeconds, false);
    }

    /** {@code true} when this action only affects voice chat. */
    public boolean isVoiceAction() {
        return type.isVoiceMute();
    }

    /** {@code true} when this action only affects text chat. */
    public boolean isTextAction() {
        return type.isAnyMute() && !type.isVoiceMute();
    }

    /**
     * The duration in seconds, or {@code -1} for permanent.
     * A permanent action is "unbounded" for rank-capping purposes.
     */
    public long effectiveDurationSeconds() {
        return permanent ? -1L : durationSeconds;
    }
}
