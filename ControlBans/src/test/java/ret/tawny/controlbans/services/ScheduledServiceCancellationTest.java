package ret.tawny.controlbans.services;

import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.model.ScheduledPunishment;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScheduledServiceCancellationTest {

    @Test
    void preDeleteSnapshotCannotResurrectCancelledSchedule() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        StorageInterface storage = mock(StorageInterface.class);
        when(plugin.getStorage()).thenReturn(storage);
        when(plugin.getPunishmentService()).thenReturn(mock(PunishmentService.class));
        when(plugin.getSchedulerAdapter()).thenReturn(mock(SchedulerAdapter.class));
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        ScheduledService service = new ScheduledService(plugin);

        ScheduledPunishment scheduled = new ScheduledPunishment(
                "SCHED-CANCEL", ScheduledPunishment.ScheduledAction.WARN, PunishmentType.WARN,
                "Target", UUID.randomUUID().toString(), null, -1L, "reason",
                null, "Staff", System.currentTimeMillis() + 60_000L,
                System.currentTimeMillis(), false, "global");
        when(storage.saveScheduledPunishment(scheduled)).thenReturn(CompletableFuture.completedFuture(null));
        service.schedulePunishment(scheduled).join();

        CompletableFuture<Void> deletion = new CompletableFuture<>();
        when(storage.removeScheduledPunishment(scheduled.scheduleId())).thenReturn(deletion);
        CompletableFuture<Optional<ScheduledPunishment>> cancellation = service.cancelScheduled(scheduled.scheduleId());

        when(storage.getAllScheduledPunishments())
                .thenReturn(CompletableFuture.completedFuture(List.of(scheduled)));
        service.loadScheduledPunishments().join();

        assertTrue(service.getPendingPunishments().isEmpty(),
                "a pre-delete snapshot must not resurrect a cancelled schedule");
        deletion.complete(null);
        cancellation.join();
        assertTrue(service.getPendingPunishments().isEmpty());
    }
}
