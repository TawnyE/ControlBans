package ret.tawny.controlbans.services;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.model.PunishmentType;

import java.util.Collections;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the staff rank duration limits.
 *
 * <p>The rank model is deliberately permission-driven: a staff member may hold
 * several buckets and the largest one wins. These tests pin that behaviour
 * down, because a mistake here silently over- or under-restricts a moderator.
 * No server is needed — the permission source is a stubbed {@link Player}.</p>
 */
class RankServiceTest {

    private final ControlBansPlugin plugin = mock(ControlBansPlugin.class);
    private final ConfigManager config = mock(ConfigManager.class);

    private RankService service() {
        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("ControlBans-Test"));
        when(config.isRankEnabled()).thenReturn(true);
        when(config.getRankDefaultCapDays()).thenReturn(0);
        when(config.isRankDisplayEnabled()).thenReturn(false);
        return new RankService(plugin);
    }

    /**
     * A player whose effective permissions are exactly the given nodes.
     * {@code org.bukkit.permissions.PermissionAttachmentInfo} is a plain value
     * object, so it can be built directly instead of mocking it.
     */
    private Player playerWith(String... nodes) {
        Player player = mock(Player.class);
        Set<org.bukkit.permissions.PermissionAttachmentInfo> permissions =
                java.util.Arrays.stream(nodes)
                        .map(node -> new org.bukkit.permissions.PermissionAttachmentInfo(player, node, null, true))
                        .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        when(player.getEffectivePermissions()).thenReturn(permissions);
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }

    // =========================================================================
    //  Families
    // =========================================================================

    @Test
    void everyBanFlavourSharesTheBanFamily() {
        assertEquals("ban", RankService.family(PunishmentType.BAN));
        assertEquals("ban", RankService.family(PunishmentType.TEMPBAN));
        assertEquals("ban", RankService.family(PunishmentType.IPBAN));
        assertEquals("ban", RankService.family(PunishmentType.TEMPIPBAN));
    }

    @Test
    void voiceMutesHaveTheirOwnFamily() {
        assertEquals("voicemute", RankService.family(PunishmentType.VOICEMUTE));
        assertEquals("voicemute", RankService.family(PunishmentType.TEMPVOICEMUTE));
    }

    @Test
    void textMutesUseTheMuteFamily() {
        assertEquals("mute", RankService.family(PunishmentType.MUTE));
        assertEquals("mute", RankService.family(PunishmentType.TEMPMUTE));
        assertEquals("mute", RankService.family(PunishmentType.IPMUTE));
        assertEquals("mute", RankService.family(PunishmentType.TEMPIPMUTE));
    }

    @Test
    void warningsAndKicksHaveTheirOwnFamilies() {
        assertEquals("warn", RankService.family(PunishmentType.WARN));
        assertEquals("kick", RankService.family(PunishmentType.KICK));
    }

    @Test
    void warningsAndKicksAreNotDurationLimited() {
        assertFalse(RankService.isDurationLimited(PunishmentType.WARN));
        assertFalse(RankService.isDurationLimited(PunishmentType.KICK));
        assertTrue(RankService.isDurationLimited(PunishmentType.TEMPBAN));
        assertTrue(RankService.isDurationLimited(PunishmentType.TEMPMUTE));
    }

    // =========================================================================
    //  Limits
    // =========================================================================

    @Test
    void consoleIsNeverLimited() {
        RankService service = service();
        CommandSender console = mock(CommandSender.class);
        RankService.Limit limit = service.limitFor(console, PunishmentType.TEMPBAN);
        assertTrue(limit.isUnlimited());
    }

    @Test
    void nullSenderIsNeverLimited() {
        assertTrue(service().limitFor(null, PunishmentType.TEMPBAN).isUnlimited());
    }

    @Test
    void disabledRankFeatureMeansNoLimit() {
        when(plugin.getConfigManager()).thenReturn(config);
        when(config.isRankEnabled()).thenReturn(false);
        RankService service = new RankService(plugin);
        Player player = playerWith("controlbans.rank.duration.ban.1d");
        assertTrue(service.limitFor(player, PunishmentType.TEMPBAN).isUnlimited());
    }

    @Test
    void unlimitedPermissionBypassesEveryLimit() {
        RankService service = service();
        Player player = mock(Player.class);
        when(player.hasPermission(anyString())).thenReturn(false);
        when(player.hasPermission(RankService.UNLIMITED_PERMISSION)).thenReturn(true);
        when(player.getEffectivePermissions()).thenReturn(Collections.emptySet());
        assertTrue(service.limitFor(player, PunishmentType.TEMPBAN).isUnlimited());
    }

    @Test
    void adminPermissionBypassesEveryLimit() {
        RankService service = service();
        Player player = mock(Player.class);
        when(player.hasPermission(anyString())).thenReturn(false);
        when(player.hasPermission("controlbans.admin")).thenReturn(true);
        when(player.getEffectivePermissions()).thenReturn(Collections.emptySet());
        assertTrue(service.limitFor(player, PunishmentType.TEMPBAN).isUnlimited());
    }

    @Test
    void aSingleBucketBecomesTheLimit() {
        RankService service = service();
        Player player = playerWith("controlbans.rank.duration.ban.7d");
        RankService.Limit limit = service.limitFor(player, PunishmentType.TEMPBAN);
        assertEquals(7 * 24 * 60 * 60L, limit.maxSeconds());
        assertFalse(limit.allowsPermanent());
        assertTrue(limit.permits(7 * 24 * 60 * 60L));
        assertFalse(limit.permits(8 * 24 * 60 * 60L));
    }

    @Test
    void theLargestBucketWins() {
        RankService service = service();
        Player player = playerWith(
                "controlbans.rank.duration.ban.1d",
                "controlbans.rank.duration.ban.30d",
                "controlbans.rank.duration.ban.7d");
        RankService.Limit limit = service.limitFor(player, PunishmentType.TEMPBAN);
        assertEquals(30 * 24 * 60 * 60L, limit.maxSeconds());
    }

    @Test
    void thePermanentBucketAllowsPermanentPunishments() {
        RankService service = service();
        Player player = playerWith("controlbans.rank.duration.ban.permanent");
        RankService.Limit limit = service.limitFor(player, PunishmentType.BAN);
        assertTrue(limit.allowsPermanent());
        assertTrue(limit.permits(-1L));
    }

    @Test
    void thePermanentBucketAlsoUnboundsTheDuration() {
        RankService service = service();
        Player player = playerWith("controlbans.rank.duration.ban.permanent");
        RankService.Limit limit = service.limitFor(player, PunishmentType.TEMPBAN);
        // A permanent ban implies the biggest temporary ban is fine too.
        assertTrue(limit.permits(3650 * 24 * 60 * 60L));
    }

    @Test
    void bucketsOfAnotherFamilyDoNotApply() {
        RankService service = service();
        Player player = playerWith(
                "controlbans.rank.duration.mute.1h",
                "controlbans.rank.duration.voicemute.2h");
        // No ban bucket at all -> the configured default applies (0 = no cap).
        RankService.Limit limit = service.limitFor(player, PunishmentType.TEMPBAN);
        assertTrue(limit.isUnlimited());
    }

    @Test
    void anUnknownBucketIsIgnored() {
        RankService service = service();
        Player player = playerWith("controlbans.rank.duration.ban.not-a-duration");
        RankService.Limit limit = service.limitFor(player, PunishmentType.TEMPBAN);
        // The node exists but is unusable: the default cap still applies.
        assertTrue(limit.isUnlimited());
    }

    @Test
    void theDefaultCapAppliesWhenNoBucketIsPresent() {
        when(plugin.getConfigManager()).thenReturn(config);
        when(config.isRankEnabled()).thenReturn(true);
        when(config.getRankDefaultCapDays()).thenReturn(3);
        RankService service = new RankService(plugin);
        Player player = playerWith("controlbans.rank.duration.mute.1h");
        RankService.Limit limit = service.limitFor(player, PunishmentType.TEMPBAN);
        assertEquals(3 * 24 * 60 * 60L, limit.maxSeconds());
        assertFalse(limit.allowsPermanent());
    }

    @Test
    void aZeroDefaultCapMeansNoRestriction() {
        when(plugin.getConfigManager()).thenReturn(config);
        when(config.isRankEnabled()).thenReturn(true);
        when(config.getRankDefaultCapDays()).thenReturn(0);
        RankService service = new RankService(plugin);
        Player player = playerWith();
        assertTrue(service.limitFor(player, PunishmentType.TEMPBAN).isUnlimited());
    }

    // =========================================================================
    //  Limit value object
    // =========================================================================

    @Test
    void anUnlimitedLimitPermitsEverything() {
        RankService.Limit limit = RankService.Limit.unlimited();
        assertTrue(limit.isUnlimited());
        assertTrue(limit.permits(-1L));
        assertTrue(limit.permits(1L));
        assertTrue(limit.permits(Long.MAX_VALUE));
    }

    @Test
    void aBoundedLimitRefusesLongerPunishments() {
        RankService.Limit limit = new RankService.Limit(3600L, false);
        assertFalse(limit.isUnlimited());
        assertTrue(limit.permits(3600L));
        assertFalse(limit.permits(3601L));
        assertFalse(limit.permits(-1L));
    }

    // =========================================================================
    //  Description
    // =========================================================================

    @Test
    void unlimitedLimitsHaveNoDescription() {
        assertEquals(null, service().describeLimit(RankService.Limit.unlimited()));
        assertEquals(null, service().describeLimit(null));
    }

    @Test
    void aBoundedLimitIsDescribedWithItsDuration() {
        RankService service = service();
        String description = service.describeLimit(new RankService.Limit(7 * 24 * 60 * 60L, false));
        assertTrue(description != null && description.contains("7d"), "unexpected: " + description);
    }

    @Test
    void aPermanentCapIsMentionedInTheDescription() {
        RankService service = service();
        String description = service.describeLimit(new RankService.Limit(3600L, true));
        assertTrue(description != null && description.toLowerCase(java.util.Locale.ROOT).contains("permanent"),
                "unexpected: " + description);
    }

    // =========================================================================
    //  Rank name
    // =========================================================================

    @Test
    void theRankNameIsEmptyWithoutLuckPerms() {
        assertEquals("", service().rankName(mock(Player.class)));
    }

    @Test
    void theRankNameIsEmptyForTheConsole() {
        assertEquals("", service().rankName(mock(CommandSender.class)));
    }

    @Test
    void noRankLabelIsRenderedWhenTheRankIsUnknown() {
        assertTrue(service().rankLabel(mock(Player.class)).isEmpty());
    }
}
