package ret.tawny.controlbans.util;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UuidUtilTest {

    @Test
    void validatesMinecraftUsernamesBeforeRemoteLookup() {
        assertTrue(UuidUtil.isValidUsername("Notch_123"));
        assertFalse(UuidUtil.isValidUsername("x"));
        assertFalse(UuidUtil.isValidUsername("invalid-name"));
        assertFalse(UuidUtil.isValidUsername(null));
    }

    @Test
    void offlineUuidUsesTheExactNameSpelling() {
        UUID expected = UUID.nameUUIDFromBytes(
                "OfflinePlayer:Notch".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertEquals(expected, UuidUtil.offlineUuid("Notch"));
        assertNotEquals(expected, UuidUtil.offlineUuid("notch"));
    }
}
