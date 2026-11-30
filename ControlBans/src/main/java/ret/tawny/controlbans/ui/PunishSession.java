package ret.tawny.controlbans.ui;

import java.util.UUID;

/**
 * Tracks which target a staff member is currently punishing and which step of
 * the flow they are on.
 *
 * <p>Needed because the dialog callbacks fire later (possibly minutes after
 * the dialog was opened) and must re-derive the context.</p>
 *
 * @param targetUuid the player being punished
 * @param targetName the name of the player being punished
 * @param categoryId the category the staff member picked, or {@code null}
 * @param offenceId  the offence the staff member picked, or {@code null}
 * @param createdAt  when the session was created
 */
public record PunishSession(UUID targetUuid, String targetName, String categoryId, String offenceId, long createdAt) {

    public static final long TTL_MILLIS = 5 * 60 * 1000L;

    public boolean isExpired(long now) {
        return now - createdAt > TTL_MILLIS;
    }
}
