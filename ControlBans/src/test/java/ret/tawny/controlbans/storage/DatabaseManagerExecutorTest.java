package ret.tawny.controlbans.storage;

import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;

import java.lang.reflect.Field;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DatabaseManagerExecutorTest {

    @Test
    void submissionsAfterShutdownFailInsteadOfHanging() {
        DatabaseManager manager = manager();
        manager.shutdown();

        CompletableFuture<Void> result = manager.executeAsync(connection -> { });

        assertThrows(CancellationException.class, result::join);
    }

    @Test
    void shutdownCompletesTrackedPendingFuturesExceptionally() throws Exception {
        DatabaseManager manager = manager();
        CompletableFuture<Void> pending = new CompletableFuture<>();
        pendingOperations(manager).add(pending);

        manager.shutdown();

        assertTrue(pending.isCompletedExceptionally());
        assertThrows(CancellationException.class, pending::join);
    }

    private DatabaseManager manager() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        when(plugin.getConfigManager()).thenReturn(mock(ConfigManager.class));
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        return new DatabaseManager(plugin, plugin.getConfigManager());
    }

    @SuppressWarnings("unchecked")
    private Set<CompletableFuture<?>> pendingOperations(DatabaseManager manager) throws Exception {
        Field field = DatabaseManager.class.getDeclaredField("pendingOperations");
        field.setAccessible(true);
        return (Set<CompletableFuture<?>>) field.get(manager);
    }
}
