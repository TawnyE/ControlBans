package ret.tawny.controlbans.commands.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.services.ReportService;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StaffReportsGuiManagerTest {

    private ControlBansPlugin plugin;
    private ReportService reportService;
    private SchedulerAdapter scheduler;
    private LocaleManager locale;
    private Player viewer;
    private UUID viewerId;

    @BeforeEach
    void setUp() {
        plugin = mock(ControlBansPlugin.class);
        reportService = mock(ReportService.class);
        scheduler = mock(SchedulerAdapter.class);
        locale = mock(LocaleManager.class);
        viewer = mock(Player.class);

        when(plugin.getReportService()).thenReturn(reportService);
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        when(plugin.getLocaleManager()).thenReturn(locale);
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        viewerId = UUID.randomUUID();
        when(viewer.getUniqueId()).thenReturn(viewerId);
    }

    @Test
    void reportLoadFailureIsDeliveredInTheViewersRegion() {
        Component error = Component.text("database error");
        when(reportService.getReports()).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("db")));
        when(locale.getMessage("errors.database-error")).thenReturn(error);
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Consumer<Player> callback = invocation.getArgument(1);
            callback.accept(viewer);
            return null;
        }).when(scheduler).runTaskForPlayer(eq(viewerId),
                org.mockito.ArgumentMatchers.<Consumer<Player>>any());

        new StaffReportsGuiManager(plugin).openReportsGui(viewer, 0, StaffReportsGuiManager.Filter.ALL);

        verify(scheduler).runTaskForPlayer(eq(viewerId),
                org.mockito.ArgumentMatchers.<Consumer<Player>>any());
        verify(viewer).sendMessage(error);
    }
}
