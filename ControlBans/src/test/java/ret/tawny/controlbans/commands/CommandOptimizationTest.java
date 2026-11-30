package ret.tawny.controlbans.commands;

import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.commands.gui.OnlinePlayersGuiManager;
import ret.tawny.controlbans.services.PlayerResolver;
import ret.tawny.controlbans.util.UuidUtil;

import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.*;

class CommandOptimizationTest {

    @Test
    void testUuidUtilParsing() {
        UUID expected = UUID.fromString("12345678-1234-1234-1234-123456789abc");
        assertEquals(expected, UuidUtil.parseUuid("12345678-1234-1234-1234-123456789abc"));
        assertEquals(expected, UuidUtil.parseUuid("12345678123412341234123456789abc"));
        assertNull(UuidUtil.parseUuid("NotAUuid"));
        assertNull(UuidUtil.parseUuid(null));
        assertNull(UuidUtil.parseUuid(""));
    }

    @Test
    void testOnlinePlayersHolderPreservesState() {
        UUID viewer = UUID.randomUUID();
        OnlinePlayersGuiManager.OnlinePlayersHolder holderReporting =
                new OnlinePlayersGuiManager.OnlinePlayersHolder(viewer, 2, true);

        assertEquals(viewer, holderReporting.getViewerUuid());
        assertEquals(2, holderReporting.getPage());
        assertTrue(holderReporting.isReporting());

        PlayerResolver.TargetSnapshot target =
                new PlayerResolver.TargetSnapshot(UUID.randomUUID(), "Target");
        holderReporting.mapSlotToTarget(5, target);
        assertEquals(target, holderReporting.getTargetAt(5));
        assertNull(holderReporting.getTargetAt(6));

        OnlinePlayersGuiManager.OnlinePlayersHolder holderPunishing =
                new OnlinePlayersGuiManager.OnlinePlayersHolder(viewer, 1, false);
        assertFalse(holderPunishing.isReporting());
    }

    @Test
    void testExceptionUnwrapping() {
        IllegalArgumentException root = new IllegalArgumentException("Player not found");
        Throwable wrapped = new CompletionException(new ExecutionException(root));

        Throwable current = wrapped;
        while ((current instanceof CompletionException || current instanceof ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }

        assertSame(root, current);
        assertEquals("Player not found", current.getMessage());
    }
}
