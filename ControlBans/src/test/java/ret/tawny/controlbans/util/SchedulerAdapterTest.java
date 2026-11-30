package ret.tawny.controlbans.util;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;

import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SchedulerAdapterTest {

    @Test
    void playerWorkUsesTheEntitySchedulerOnFolia() throws Exception {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        Player player = mock(Player.class);
        EntityScheduler entityScheduler = mock(EntityScheduler.class);
        SchedulerAdapter adapter = foliaAdapter(plugin);

        when(player.getScheduler()).thenReturn(entityScheduler);
        when(entityScheduler.execute(eq(plugin), any(Runnable.class), nullable(Runnable.class), eq(1L)))
                .thenAnswer(invocation -> {
                    invocation.<Runnable>getArgument(1).run();
                    return true;
                });

        String result = adapter.callSyncForPlayer(player, () -> "region-result").join();

        assertEquals("region-result", result);
        verify(entityScheduler).execute(eq(plugin), any(Runnable.class), nullable(Runnable.class), eq(1L));
    }

    @Test
    void retiredPlayerSchedulerCompletesTheFutureExceptionally() throws Exception {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        Player player = mock(Player.class);
        EntityScheduler entityScheduler = mock(EntityScheduler.class);
        SchedulerAdapter adapter = foliaAdapter(plugin);

        when(player.getScheduler()).thenReturn(entityScheduler);
        when(entityScheduler.execute(eq(plugin), any(Runnable.class), nullable(Runnable.class), eq(1L)))
                .thenReturn(false);

        CompletableFuture<String> future = adapter.callSyncForPlayer(player, () -> "never");

        CompletionException exception = assertThrows(CompletionException.class, future::join);
        assertInstanceOf(IllegalStateException.class, exception.getCause());
    }

    @Test
    void retiredPlayerCompletesUuidDispatchExceptionally() throws Exception {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        Player player = mock(Player.class);
        EntityScheduler entityScheduler = mock(EntityScheduler.class);
        GlobalRegionScheduler globalScheduler = mock(GlobalRegionScheduler.class);
        SchedulerAdapter adapter = foliaAdapter(plugin);
        UUID playerId = UUID.randomUUID();

        when(player.getScheduler()).thenReturn(entityScheduler);
        when(entityScheduler.execute(eq(plugin), any(Runnable.class), nullable(Runnable.class), eq(1L)))
                .thenReturn(false);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getGlobalRegionScheduler).thenReturn(globalScheduler);
            bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(player);
            org.mockito.Mockito.doAnswer(invocation -> {
                invocation.<Runnable>getArgument(1).run();
                return null;
            }).when(globalScheduler).execute(eq(plugin), any(Runnable.class));

            CompletableFuture<String> future = adapter.callSyncForPlayer(playerId, () -> "never");

            CompletionException exception = assertThrows(CompletionException.class, future::join);
            assertInstanceOf(IllegalStateException.class, exception.getCause());
        }
    }

    private static SchedulerAdapter foliaAdapter(ControlBansPlugin plugin) throws Exception {
        SchedulerAdapter adapter = new SchedulerAdapter(plugin);
        Field folia = SchedulerAdapter.class.getDeclaredField("isFolia");
        folia.setAccessible(true);
        folia.setBoolean(adapter, true);
        return adapter;
    }
}
