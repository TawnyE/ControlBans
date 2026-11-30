package ret.tawny.controlbans.model;

import java.util.List;

/**
 * One step of an offence's escalation ladder.
 *
 * <p>An offence declares an ordered list of tiers. The tier that gets applied is
 * derived from how often the player committed that offence before (see the
 * escalation service), so a first-time spammer gets a short mute while a
 * serial offender gets a long ban.</p>
 *
 * @param tier    the zero-based tier index
 * @param label   an optional label shown in the UI, e.g. "First offence"
 * @param actions the punishments applied when this tier is selected
 */
public record OffenceTier(int tier, String label, List<OffenceAction> actions) {

    public OffenceTier {
        // Compact canonical constructor: the field is assigned after this block
        // runs, so the local parameter is what has to be validated here.
        actions = actions == null ? List.of() : List.copyOf(actions);
        if (actions.isEmpty()) {
            throw new IllegalArgumentException("An offence tier needs at least one action");
        }
    }

    /**
     * The longest duration in this tier, in seconds.
     * Returns {@code -1} when the tier contains a permanent action, because a
     * permanent punishment is not bounded by a duration limit.
     */
    public long maxDurationSeconds() {
        long max = 0L;
        for (OffenceAction action : actions) {
            if (action.permanent()) {
                return -1L;
            }
            max = Math.max(max, action.durationSeconds());
        }
        return max;
    }

    /** {@code true} when this tier can issue a permanent punishment. */
    public boolean containsPermanent() {
        for (OffenceAction action : actions) {
            if (action.permanent()) return true;
        }
        return false;
    }

    /** A short, human readable description of what this tier does. */
    public String describe() {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < actions.size(); i++) {
            if (i > 0) builder.append(", ");
            OffenceAction action = actions.get(i);
            builder.append(action.type().getDisplayName());
            if (!action.permanent()) {
                builder.append(" (")
                        .append(ret.tawny.controlbans.util.TimeUtil.formatDuration(action.durationSeconds()))
                        .append(")");
            }
        }
        return builder.toString();
    }
}
