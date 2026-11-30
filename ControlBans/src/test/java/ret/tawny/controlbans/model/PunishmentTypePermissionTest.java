package ret.tawny.controlbans.model;

import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.util.PunishmentActions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The permission node of a punishment type must be the very same node the
 * dedicated commands use — otherwise the punish UI would hand out a punishment
 * the staff member is not allowed to issue with {@code /ban} or {@code /mute}.
 */
class PunishmentTypePermissionTest {

    @Test
    void everyTypeKnowsItsPermissionNode() {
        for (PunishmentType type : PunishmentType.values()) {
            assertFalse(type.permissionNode() == null || type.permissionNode().isBlank(),
                    type + " must have a permission node");
            assertTrue(type.permissionNode().startsWith("controlbans."),
                    type + " must use a controlbans.* node, got " + type.permissionNode());
        }
    }

    @Test
    void theNodesMatchTheOnesTheCommandsUse() {
        for (PunishmentType type : PunishmentType.values()) {
            String fromCommand = PunishmentActions.mapActionToPermission(type.name().toLowerCase(java.util.Locale.ROOT));
            assertEquals(fromCommand, type.permissionNode(),
                    "the permission of " + type + " drifted away from the command mapping");
        }
    }

    @Test
    void bansAndMutesUseTheirOwnNodes() {
        assertEquals("controlbans.ban", PunishmentType.BAN.permissionNode());
        assertEquals("controlbans.tempban", PunishmentType.TEMPBAN.permissionNode());
        assertEquals("controlbans.mute", PunishmentType.MUTE.permissionNode());
        assertEquals("controlbans.tempmute", PunishmentType.TEMPMUTE.permissionNode());
        assertEquals("controlbans.kick", PunishmentType.KICK.permissionNode());
        assertEquals("controlbans.warn", PunishmentType.WARN.permissionNode());
    }

    @Test
    void ipPunishmentsShareTheIpNodes() {
        assertEquals("controlbans.ban.ip", PunishmentType.IPBAN.permissionNode());
        assertEquals("controlbans.ban.ip", PunishmentType.TEMPIPBAN.permissionNode());
        assertEquals("controlbans.mute.ip", PunishmentType.IPMUTE.permissionNode());
        assertEquals("controlbans.mute.ip", PunishmentType.TEMPIPMUTE.permissionNode());
    }
}
