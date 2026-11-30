package ret.tawny.controlbans.model;

/**
 * The offence identity that is attached to a punishment row.
 *
 * <p>Before the offence taxonomy existed, the only trace of "what for" was the
 * free-form {@code template} column, which was missing on two of the five
 * punishment tables. That made it impossible to answer questions like
 * "how often has this player been punished for <em>chat.spamming</em>?" — and
 * without that number the escalation ladder could never be driven by the
 * player's own history.</p>
 *
 * <p>This record is the structured replacement. It travels with every
 * punishment issued through the offence UI and is persisted next to the
 * punishment so the history stays queryable.</p>
 *
 * @param offenceId       the stable offence id (e.g. {@code chat.spamming}), or {@code null}
 * @param offenceCategory the category the offence lives in (e.g. {@code chat}), or {@code null}
 * @param escalationTier  the zero-based tier of the ladder that was applied
 */
public record OffenceContext(String offenceId, String offenceCategory, int escalationTier) {

    /** The "no offence" context — used by every punishment issued outside the offence UI. */
    public static final OffenceContext NONE = new OffenceContext(null, null, 0);

    public OffenceContext {
        if (offenceId != null && offenceId.isBlank()) {
            offenceId = null;
        }
        if (offenceCategory != null && offenceCategory.isBlank()) {
            offenceCategory = null;
        }
        if (escalationTier < 0) {
            escalationTier = 0;
        }
    }

    public static OffenceContext of(String offenceId, String offenceCategory, int escalationTier) {
        return new OffenceContext(offenceId, offenceCategory, escalationTier);
    }

    /** {@code true} when this context carries a real offence id. */
    public boolean isPresent() {
        return offenceId != null && !offenceId.isEmpty();
    }
}
