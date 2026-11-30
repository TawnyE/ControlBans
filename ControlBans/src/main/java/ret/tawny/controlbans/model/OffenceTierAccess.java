package ret.tawny.controlbans.model;

import java.util.List;

/**
 * What a staff member is allowed to do with one offence tier.
 *
 * <p>Two things can stand in the way of a tier:</p>
 * <ul>
 *   <li>the staff member lacks the <b>permission</b> for one of the
 *       punishments the tier applies (for example {@code controlbans.ban}),</li>
 *   <li>the punishment is <b>longer</b> than the staff member's rank allows.</li>
 * </ul>
 *
 * <p>A tier is only <b>locked</b> when <em>every</em> action of it is blocked —
 * then the tier cannot be used at all. When only some actions are blocked the
 * tier stays usable and the blocked actions are skipped when it is applied, so
 * a tier that mixes a warning and a ban still warns a moderator who may not
 * ban.</p>
 *
 * @param locked             {@code true} when no action of the tier may be applied
 * @param rankLocked         {@code true} when at least one action exceeds the rank limit
 * @param rankLimit          the rank limit as a readable string, or {@code null}
 * @param missingPermissions the permission nodes the staff member lacks
 */
public record OffenceTierAccess(
        boolean locked,
        boolean rankLocked,
        String rankLimit,
        List<String> missingPermissions) {

    public OffenceTierAccess {
        missingPermissions = missingPermissions == null ? List.of() : List.copyOf(missingPermissions);
    }

    /** Nothing stands in the way of this tier. */
    public static OffenceTierAccess unrestricted() {
        return new OffenceTierAccess(false, false, null, List.of());
    }

    /** Whether at least one action of the tier is skipped. */
    public boolean hasSkippedActions() {
        return locked || rankLocked || !missingPermissions.isEmpty();
    }

    /** Whether the staff member lacks the permission for an action. */
    public boolean isPermissionBlocked() {
        return !missingPermissions.isEmpty();
    }

    /** The missing permission nodes as one readable string. */
    public String missingPermissionsText() {
        return String.join(", ", missingPermissions);
    }
}
