package ret.tawny.controlbans.listeners;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.audience.Audience;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.services.PunishmentService;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlayerChatListenerTest {

    private ControlBansPlugin plugin;
    private SchedulerAdapter scheduler;
    private Player player;
    private AsyncChatEvent event;
    private Set<Audience> viewers;

    @BeforeEach
    void setUp() {
        plugin = mock(ControlBansPlugin.class);
        scheduler = mock(SchedulerAdapter.class);
        PunishmentService punishmentService = mock(PunishmentService.class);

        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        when(plugin.getPunishmentService()).thenReturn(punishmentService);
        when(plugin.getLogger()).thenReturn(mock(Logger.class));

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());

        viewers = new HashSet<>();
        viewers.add(mock(Audience.class));
        event = mock(AsyncChatEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.viewers()).thenReturn(viewers);
    }

    @Test
    void failedRegionSnapshotCancelsChatAndRemovesEveryViewer() {
        when(scheduler.callSyncForPlayer(eq(player), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("region unavailable")));

        new PlayerChatListener(plugin).onPlayerChat(event);

        verify(event).setCancelled(true);
        assertTrue(viewers.isEmpty());
    }
}
