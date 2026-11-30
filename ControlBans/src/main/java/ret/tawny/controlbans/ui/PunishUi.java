package ret.tawny.controlbans.ui;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.services.PlayerResolver;

/**
 * Abstraction over the /punish UI. Two implementations exist:
 * {@link ret.tawny.controlbans.commands.gui.PunishGuiManager} (inventory,
 * works everywhere) and {@code ret.tawny.controlbans.ui.dialog.DialogPunishUi}
 * (Paper 1.21.6+ dialogs, loaded only when the dialog API is present).
 *
 * <p>The flow has three screens:</p>
 * <ol>
 *   <li><b>Category</b> — the offence categories (chat, voice, game, …)</li>
 *   <li><b>Offence</b> — the offences of the chosen category</li>
 *   <li><b>Tier</b> — the escalation ladder of the chosen offence. The tier
 *       that fits the player's history is highlighted; tiers beyond the
 *       staff member's rank limit are locked.</li>
 * </ol>
 */
public interface PunishUi {

    /** Screen 1: pick the category. */
    void openCategorySelect(Player staff, PlayerResolver.TargetSnapshot target);

    /** Screen 2: pick an offence inside a category. */
    void openOffenceSelect(Player staff, PlayerResolver.TargetSnapshot target, String categoryId);

    /** Screen 3: pick the escalation tier (and therefore the duration). */
    void openTierSelect(Player staff, PlayerResolver.TargetSnapshot target, String offenceId);

    /**
     * Temporary compatibility path for callers that have not yet moved to an
     * immutable snapshot. Implementations must not retain the supplied
     * OfflinePlayer after this call.
     */
    @Deprecated
    default void openCategorySelect(Player staff, OfflinePlayer target) {
        openCategorySelect(staff, snapshot(target));
    }

    /** Temporary compatibility path for the command-layer migration. */
    @Deprecated
    default void openOffenceSelect(Player staff, OfflinePlayer target, String categoryId) {
        openOffenceSelect(staff, snapshot(target), categoryId);
    }

    /** Temporary compatibility path for the command-layer migration. */
    @Deprecated
    default void openTierSelect(Player staff, OfflinePlayer target, String offenceId) {
        openTierSelect(staff, snapshot(target), offenceId);
    }

    private static PlayerResolver.TargetSnapshot snapshot(OfflinePlayer target) {
        if (target == null) return null;
        return new PlayerResolver.TargetSnapshot(target.getUniqueId(), target.getName());
    }
}
