package ret.tawny.controlbans.services;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.model.OffenceAction;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.OffenceTierAccess;
import ret.tawny.controlbans.model.PunishmentType;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the tier access rules.
 *
 * <p>Two restrictions decide what a staff member may do with an offence tier:
 * the permission of every punishment it applies and the duration their rank
 * allows. Both are permission-driven, so a stubbed {@link Player} is enough —
 * no server is needed.</p>
 */
class OffenceAccessServiceTest {

    private final ControlBansPlugin plugin = mock(ControlBansPlugin.class);
    private final ConfigManager config = mock(ConfigManager.class);
    private final RankService rankService = mock(RankService.class);

    private OffenceAccessService service() {
        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getRankService()).thenReturn(rankService);
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("ControlBans-Test"));
        when(config.isActionPermissionRequired()).thenReturn(true);
        when(config.isRankEnabled()).thenReturn(true);
        when(config.getRankDefaultCapDays()).thenReturn(0);
        // No rank node at all -> no duration limit.
        when(rankService.limitFor(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(RankService.Limit.unlimited());
        return new OffenceAccessService(plugin);
    }

    /** A player whose effective permissions are exactly the given nodes. */
    private Player playerWith(String... nodes) {
        Player player = mock(Player.class);
        when(player.hasPermission(anyString())).thenReturn(false);
        for (String node : nodes) {
            when(player.hasPermission(node)).thenReturn(true);
        }
        return player;
    }

    private static OffenceTier tier(OffenceAction... actions) {
        return new OffenceTier(0, "First offence", List.of(actions));
    }

    private static OffenceAction temporary(PunishmentType type, String duration) {
        return OffenceAction.parse(type.name() + " " + duration);
    }

    // =========================================================================
    //  Action permissions
    // =========================================================================

    @Test
    void aStaffMemberWithoutTheNodeCannotUseTheTier() {
        OffenceAccessService service = service();
        Player player = playerWith("controlbans.punish");

        OffenceTierAccess access = service.accessFor(player, tier(OffenceAction.permanent(PunishmentType.BAN)));

        assertTrue(access.locked(), "the tier must be locked");
        assertTrue(access.isPermissionBlocked());
        assertEquals(List.of("controlbans.ban"), access.missingPermissions());
    }

    @Test
    void aStaffMemberWithTheNodeMayUseTheTier() {
        OffenceAccessService service = service();
        Player player = playerWith("controlbans.punish", "controlbans.ban");

        OffenceTierAccess access = service.accessFor(player, tier(OffenceAction.permanent(PunishmentType.BAN)));

        assertFalse(access.locked());
        assertFalse(access.isPermissionBlocked());
        assertFalse(access.hasSkippedActions());
    }

    @Test
    void theConsoleIsNeverRestricted() {
        OffenceAccessService service = service();
        CommandSender console = mock(CommandSender.class);

        OffenceTierAccess access = service.accessFor(console, tier(OffenceAction.permanent(PunishmentType.BAN)));

        assertFalse(access.locked());
    }

    @Test
    void aNullSenderIsNeverRestricted() {
        assertFalse(service().accessFor(null, tier(OffenceAction.permanent(PunishmentType.BAN))).locked());
    }

    @Test
    void theCheckCanBeSwitchedOff() {
        OffenceAccessService service = service();
        when(config.isActionPermissionRequired()).thenReturn(false);
        Player player = playerWith("controlbans.punish");

        OffenceTierAccess access = service.accessFor(player, tier(OffenceAction.permanent(PunishmentType.BAN)));

        assertFalse(access.locked(), "with the check off every tier stays usable");
        assertFalse(access.isPermissionBlocked());
    }

    @Test
    void aTierThatMixesAnAllowedAndAForbiddenActionStaysUsable() {
        OffenceAccessService service = service();
        Player player = playerWith("controlbans.warn");

        OffenceTierAccess access = service.accessFor(player, tier(
                OffenceAction.permanent(PunishmentType.WARN),
                OffenceAction.permanent(PunishmentType.BAN)));

        assertFalse(access.locked(), "the warning can still be applied");
        assertTrue(access.isPermissionBlocked(), "but the ban is reported as skipped");
        assertEquals(List.of("controlbans.ban"), access.missingPermissions());
        assertTrue(access.hasSkippedActions());
    }

    @Test
    void everyMissingNodeIsReported() {
        OffenceAccessService service = service();
        Player player = playerWith("controlbans.punish");

        OffenceTierAccess access = service.accessFor(player, tier(
                OffenceAction.permanent(PunishmentType.BAN),
                OffenceAction.permanent(PunishmentType.KICK)));

        assertTrue(access.locked());
        assertEquals(List.of("controlbans.ban", "controlbans.kick"), access.missingPermissions());
        assertEquals("controlbans.ban, controlbans.kick", access.missingPermissionsText());
    }

    @Test
    void theSameNodeIsOnlyReportedOnce() {
        OffenceAccessService service = service();
        Player player = playerWith("controlbans.punish");

        // An IP ban and a temporary IP ban share the node "controlbans.ban.ip".
        OffenceTierAccess access = service.accessFor(player, tier(
                OffenceAction.permanent(PunishmentType.IPBAN),
                temporary(PunishmentType.TEMPIPBAN, "7d")));

        assertEquals(List.of("controlbans.ban.ip"), access.missingPermissions());
    }

    // =========================================================================
    //  Rank limits
    // =========================================================================

    @Test
    void aTierAboveTheRankLimitIsLocked() {
        OffenceAccessService service = service();
        when(rankService.limitFor(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(PunishmentType.class)))
                .thenReturn(new RankService.Limit(7 * 24 * 60 * 60L, false));
        Player player = playerWith("controlbans.punish", "controlbans.tempban");

        OffenceTierAccess access = service.accessFor(player, tier(temporary(PunishmentType.TEMPBAN, "30d")));

        assertTrue(access.locked());
        assertTrue(access.rankLocked());
        assertFalse(access.isPermissionBlocked());
    }

    @Test
    void theRankLimitIsDescribed() {
        OffenceAccessService service = service();
        RankService.Limit limit = new RankService.Limit(7 * 24 * 60 * 60L, false);
        when(rankService.limitFor(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(PunishmentType.class)))
                .thenReturn(limit);
        when(rankService.describeLimit(limit)).thenReturn("7d");
        Player player = playerWith("controlbans.punish", "controlbans.tempban");

        OffenceTierAccess access = service.accessFor(player, tier(temporary(PunishmentType.TEMPBAN, "30d")));

        assertEquals("7d", access.rankLimit());
    }

    @Test
    void aRankLimitOnlyBlocksTheActionItAppliesTo() {
        OffenceAccessService service = service();
        // The ban is too long, the warning is not limited at all.
        when(rankService.limitFor(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(PunishmentType.TEMPBAN)))
                .thenReturn(new RankService.Limit(3600L, false));
        when(rankService.limitFor(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(PunishmentType.WARN)))
                .thenReturn(RankService.Limit.unlimited());
        Player player = playerWith("controlbans.punish", "controlbans.warn", "controlbans.tempban");

        OffenceTierAccess access = service.accessFor(player, tier(
                OffenceAction.permanent(PunishmentType.WARN),
                temporary(PunishmentType.TEMPBAN, "30d")));

        assertFalse(access.locked(), "the warning can still be applied");
        assertTrue(access.rankLocked());
        assertTrue(access.hasSkippedActions());
    }

    // =========================================================================
    //  The value object
    // =========================================================================

    @Test
    void anUnrestrictedTierHasNoRestrictions() {
        OffenceTierAccess access = OffenceTierAccess.unrestricted();
        assertFalse(access.locked());
        assertFalse(access.rankLocked());
        assertFalse(access.isPermissionBlocked());
        assertFalse(access.hasSkippedActions());
        assertTrue(access.missingPermissions().isEmpty());
    }
}
