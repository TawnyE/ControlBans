package ret.tawny.controlbans.services;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.OffenceAction;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.OffenceTierAccess;

import java.util.ArrayList;
import java.util.List;

/**
 * Decides what a staff member may do with an offence tier.
 *
 * <p>Two independent restrictions are checked here, and both of them are
 * permission-driven so that they work with every permission plugin:</p>
 * <ul>
 *   <li><b>Action permissions</b> — the tier may contain a ban while the staff
 *       member only holds {@code controlbans.mute}. The permission needed is
 *       the same node the dedicated command uses ({@code /ban} →
 *       {@code controlbans.ban}), so the punish UI can never hand out a
 *       punishment the staff member would not be allowed to issue with the
 *       command. It can be switched off with
 *       {@code punish.require-action-permission}.</li>
 *   <li><b>Rank limits</b> — the duration may exceed what the staff member's
 *       rank allows (see {@link RankService}).</li>
 * </ul>
 *
 * <p>The tier is locked only when <em>all</em> of its actions are blocked.
 * A tier that mixes an allowed and a blocked action stays usable — the
 * blocked action is skipped when the tier is applied, and the UI says so.</p>
 */
public class OffenceAccessService {

    private final ControlBansPlugin plugin;

    public OffenceAccessService(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Whether the staff member may apply this punishment at all.
     *
     * <p>The console is never restricted, and the check can be switched off
     * with {@code punish.require-action-permission}.</p>
     */
    public boolean isActionPermitted(CommandSender staff, OffenceAction action) {
        if (staff == null) return true;
        // The console and command blocks are the server operator — exactly like
        // the rank limits, which never restrict them either.
        if (!(staff instanceof Player)) return true;
        if (action == null || action.type() == null) return true;
        if (!plugin.getConfigManager().isActionPermissionRequired()) return true;
        String node = action.type().permissionNode();
        if (node == null || node.isBlank()) return true;
        return staff.hasPermission(node);
    }

    /**
     * What the staff member may do with the given tier.
     *
     * @param staff the staff member looking at the tier; {@code null} is the console
     */
    public OffenceTierAccess accessFor(CommandSender staff, OffenceTier tier) {
        if (tier == null || tier.actions().isEmpty()) {
            return OffenceTierAccess.unrestricted();
        }

        List<String> missing = new ArrayList<>();
        boolean rankLocked = false;
        String rankLimit = null;
        int blocked = 0;

        for (OffenceAction action : tier.actions()) {
            boolean permitted = isActionPermitted(staff, action);
            boolean withinRank = isWithinRankLimit(staff, action);

            if (!permitted) {
                String node = action.type().permissionNode();
                if (node != null && !node.isBlank() && !missing.contains(node)) {
                    missing.add(node);
                }
            }
            if (!withinRank) {
                rankLocked = true;
                if (rankLimit == null) {
                    rankLimit = describeRankLimit(staff, action);
                }
            }
            if (!permitted || !withinRank) {
                blocked++;
            }
        }

        boolean locked = blocked == tier.actions().size();
        return new OffenceTierAccess(locked, rankLocked, rankLimit, missing);
    }

    /** Whether the staff member's rank allows this punishment. */
    private boolean isWithinRankLimit(CommandSender staff, OffenceAction action) {
        RankService rankService = plugin.getRankService();
        if (rankService == null) return true;
        if (!RankService.isDurationLimited(action.type())) return true;
        RankService.Limit limit = rankService.limitFor(staff, action.type());
        return limit.permits(action.effectiveDurationSeconds());
    }

    /** The rank limit that blocks the action, as a readable string. */
    private String describeRankLimit(CommandSender staff, OffenceAction action) {
        RankService rankService = plugin.getRankService();
        if (rankService == null) return "unknown";
        RankService.Limit limit = rankService.limitFor(staff, action.type());
        String described = rankService.describeLimit(limit);
        return described != null ? described : "unknown";
    }
}
