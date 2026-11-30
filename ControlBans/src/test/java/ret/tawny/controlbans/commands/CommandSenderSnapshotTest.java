package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.services.PunishmentService;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommandSenderSnapshotTest {

    private SchedulerAdapter scheduler;
    private TestCommand command;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        scheduler = mock(SchedulerAdapter.class);
        when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
        when(plugin.getPunishmentService()).thenReturn(mock(PunishmentService.class));
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        command = new TestCommand(plugin);
    }

    @Test
    void playerSnapshotKeepsOnlyUuidAndName() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getName()).thenReturn("StaffPlayer");

        CommandBase.SenderSnapshot snapshot = command.capture(player);

        assertEquals(uuid, snapshot.playerUuid());
        assertEquals("StaffPlayer", snapshot.name());
        assertNull(snapshot.globalSender());
    }

    @Test
    void playerFeedbackIsScheduledIntoThatPlayersRegion() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getName()).thenReturn("StaffPlayer");
        CommandBase.SenderSnapshot snapshot = command.capture(player);

        command.dispatch(snapshot, ignored -> { });

        verify(scheduler).runTaskForPlayer(eq(uuid), org.mockito.ArgumentMatchers.<Consumer<Player>>any());
        verify(scheduler, never()).runTask(any(Runnable.class));
    }

    @Test
    void consoleFeedbackUsesTheGlobalRegion() {
        CommandSender console = mock(CommandSender.class);
        when(console.getName()).thenReturn("Console");
        CommandBase.SenderSnapshot snapshot = command.capture(console);
        AtomicReference<CommandSender> received = new AtomicReference<>();

        command.dispatch(snapshot, received::set);

        verify(scheduler).runTask(any(Runnable.class));
        assertSame(console, snapshot.globalSender());

        org.mockito.ArgumentCaptor<Runnable> captor = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTask(captor.capture());
        captor.getValue().run();
        assertSame(console, received.get());
    }

    private static final class TestCommand extends CommandBase {
        private TestCommand(ControlBansPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean execute(CommandSender sender, String[] args) {
            return true;
        }

        private SenderSnapshot capture(CommandSender sender) {
            return snapshotSender(sender);
        }

        private void dispatch(SenderSnapshot sender, Consumer<CommandSender> task) {
            runForSender(sender, task);
        }
    }
}
