package ret.tawny.controlbans.services;

import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.model.PunishmentType;

import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Regression tests for negated rank-limit permission attachments. */
class RankServiceNegatedPermissionTest {

    private final ControlBansPlugin plugin = mock(ControlBansPlugin.class);
    private final ConfigManager config = mock(ConfigManager.class);

    private RankService service() {
        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("ControlBans-Test"));
        when(config.isRankEnabled()).thenReturn(true);
        when(config.getRankDefaultCapDays()).thenReturn(0);
        return new RankService(plugin);
    }

    private Player playerWith(String grantedNode, String negatedNode) {
        Player player = mock(Player.class);
        Set<PermissionAttachmentInfo> permissions = new LinkedHashSet<>();
        permissions.add(new PermissionAttachmentInfo(player, grantedNode, null, true));
        permissions.add(new PermissionAttachmentInfo(player, negatedNode, null, false));
        when(player.getEffectivePermissions()).thenReturn(permissions);
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }

    @Test
    void negatedPermanentBucketDoesNotGrantPermanentOrUnlimitedDurations() {
        Player player = playerWith(
                "controlbans.rank.duration.ban.7d",
                "controlbans.rank.duration.ban.permanent");

        RankService.Limit limit = service().limitFor(player, PunishmentType.TEMPBAN);

        assertEquals(7 * 24 * 60 * 60L, limit.maxSeconds());
        assertFalse(limit.allowsPermanent());
        assertFalse(limit.permits(0));
    }

    @Test
    void negatedDurationBucketDoesNotRaiseTheDurationLimit() {
        Player player = playerWith(
                "controlbans.rank.duration.ban.7d",
                "controlbans.rank.duration.ban.30d");

        RankService.Limit limit = service().limitFor(player, PunishmentType.TEMPBAN);

        assertEquals(7 * 24 * 60 * 60L, limit.maxSeconds());
        assertFalse(limit.permits(8 * 24 * 60 * 60L));
    }
}
