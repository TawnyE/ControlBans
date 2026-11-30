package ret.tawny.controlbans.commands;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.services.PunishmentService;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StaffCommandTest {

    private SchedulerAdapter scheduler;
    private LocaleManager locale;
    private StaffCommand command;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        scheduler = mock(SchedulerAdapter.class);
        locale = mock(LocaleManager.class);

        when(plugin.getLocaleManager()).thenReturn(locale);
        when(plugin.getPunishmentService()).thenReturn(mock(PunishmentService.class));
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        when(locale.getMessage(anyString(), any(TagResolver[].class)))
                .thenAnswer(invocation -> Component.text(invocation.getArgument(0, String.class)));

        command = new StaffCommand(plugin);
    }

    @Test
    void staffStateIsCapturedInTheTargetRegionAndFeedbackInTheSenderRegion() {
        UUID senderId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();

        Player sender = mock(Player.class);
        when(sender.getUniqueId()).thenReturn(senderId);
        when(sender.getName()).thenReturn("Sender");
        when(sender.isOnline()).thenReturn(true);
        when(sender.hasPermission("controlbans.staff")).thenReturn(true);

        Player target = mock(Player.class);
        when(target.getUniqueId()).thenReturn(targetId);
        when(target.getName()).thenReturn("TargetStaff");
        when(target.hasPermission("controlbans.admin")).thenReturn(true);
        when(target.hasPermission("controlbans.ban")).thenReturn(true);

        when(scheduler.<List<UUID>>callSync(any(Supplier.class)))
                .thenReturn(CompletableFuture.completedFuture(List.of(targetId)));
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Function<Player, Object> capture = invocation.getArgument(1);
            return CompletableFuture.completedFuture(capture.apply(target));
        }).when(scheduler).callSyncForPlayer(eq(targetId), any(Function.class));

        ArgumentCaptor<Consumer<Player>> feedbackCaptor = ArgumentCaptor.forClass(Consumer.class);
        doAnswer(invocation -> CompletableFuture.completedFuture(null))
                .when(scheduler).runTaskForPlayer(eq(senderId), feedbackCaptor.capture());

        command.execute(sender, new String[0]);

        verify(scheduler).callSyncForPlayer(eq(targetId), any(Function.class));
        verify(target).hasPermission("controlbans.admin");
        verify(target).hasPermission("controlbans.ban");
        verify(target).getName();

        // Feedback is not sent directly from the asynchronous capture. It is
        // first routed to the sender's entity region.
        verify(sender, never()).sendMessage(any(Component.class));
        verify(scheduler).runTaskForPlayer(eq(senderId), feedbackCaptor.capture());
        feedbackCaptor.getValue().accept(sender);
        verify(sender, times(2)).sendMessage(any(Component.class));
    }
}
