package ret.tawny.controlbans;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.api.ApiPunishment;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.services.PlayerResolver;
import ret.tawny.controlbans.services.PunishmentService;
import ret.tawny.controlbans.services.ReportService;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApiProviderTest {

    private ControlBansPlugin plugin;
    private PunishmentService punishmentService;
    private PlayerResolver playerResolver;
    private StorageInterface storage;
    private ApiProvider provider;

    @BeforeEach
    void setUp() {
        plugin = mock(ControlBansPlugin.class);
        punishmentService = mock(PunishmentService.class);
        playerResolver = mock(PlayerResolver.class);
        storage = mock(StorageInterface.class);
        when(plugin.getPunishmentService()).thenReturn(punishmentService);
        when(plugin.getReportService()).thenReturn(mock(ReportService.class));
        when(plugin.getStorage()).thenReturn(storage);
        when(punishmentService.getPlayerResolver()).thenReturn(playerResolver);
        provider = new ApiProvider(plugin);
    }

    @Test
    void mismatchIsRejectedBeforeAnyPunishmentCanBeInserted() {
        UUID requested = UUID.randomUUID();
        UUID resolved = UUID.randomUUID();
        when(playerResolver.getPlayerUuid("DifferentPlayer"))
                .thenReturn(CompletableFuture.completedFuture(resolved));

        CompletableFuture<ApiPunishment> result = provider.ban(
                requested, "DifferentPlayer", "reason", null, "operator");

        CompletionException error = assertThrows(CompletionException.class, result::join);
        assertInstanceOf(IllegalArgumentException.class, error.getCause());
        verify(punishmentService, never()).banPlayer(anyString(), anyString(), isNull(),
                anyString(), anyBoolean(), anyBoolean());
    }

    @Test
    void matchingIdentityIsAppliedAndReturned() {
        UUID target = UUID.randomUUID();
        Punishment punishment = Punishment.builder()
                .punishmentId("ABC12345")
                .type(PunishmentType.BAN)
                .targetUuid(target)
                .targetName("Target")
                .reason("reason")
                .createdTime(1L)
                .expiryTime(-1L)
                .active(true)
                .build();
        when(playerResolver.getPlayerUuid("Target"))
                .thenReturn(CompletableFuture.completedFuture(target));
        when(punishmentService.banPlayer(eq("Target"), eq("reason"), isNull(),
                eq("operator"), eq(false), eq(false)))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(punishmentService.getActiveBan(target))
                .thenReturn(CompletableFuture.completedFuture(Optional.of(punishment)));

        ApiPunishment result = provider.ban(target, "Target", "reason", null, "operator").join();

        assertEquals("ABC12345", result.id());
        assertEquals(target, result.targetUuid());
    }

    @Test
    void expiredHistoryEntryIsNotReportedActive() {
        UUID target = UUID.randomUUID();
        Punishment expired = Punishment.builder()
                .punishmentId("OLD12345")
                .type(PunishmentType.TEMPBAN)
                .targetUuid(target)
                .targetName("Target")
                .createdTime(1L)
                .expiryTime(2L)
                .active(true)
                .build();
        when(punishmentService.getPunishmentHistory(target, 1000))
                .thenReturn(CompletableFuture.completedFuture(List.of(expired)));

        assertFalse(provider.getHistory(target).join().get(0).active());
    }

    @Test
    void emptyUuidUnbanFallbackReturnsFalseWithoutDeleting() {
        UUID target = UUID.randomUUID();
        when(storage.getLastKnownName(target)).thenReturn(CompletableFuture.completedFuture(null));
        when(punishmentService.getActiveBan(target))
                .thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        SchedulerAdapter scheduler = mock(SchedulerAdapter.class);
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        when(scheduler.callSync(any())).thenReturn(CompletableFuture.completedFuture(null));

        assertFalse(provider.unban(target).join());
        verify(storage, never()).removeBan(any(), isNull(), anyString());
    }
}
