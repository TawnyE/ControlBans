package ret.tawny.controlbans.services;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PunishmentServiceVoiceRollbackTest {

    private ControlBansPlugin plugin;
    private StorageInterface storage;
    private VoiceChatService voiceChatService;
    private PunishmentService service;

    @BeforeEach
    void setUp() {
        plugin = mock(ControlBansPlugin.class);
        storage = mock(StorageInterface.class);
        voiceChatService = mock(VoiceChatService.class);

        when(plugin.getConfigManager()).thenReturn(mock(ConfigManager.class));
        when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
        when(plugin.getSchedulerAdapter()).thenReturn(mock(SchedulerAdapter.class));
        when(plugin.getProxyService()).thenReturn(mock(ProxyService.class));
        when(plugin.getVoiceChatService()).thenReturn(voiceChatService);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());

        service = new PunishmentService(plugin, storage, mock(CacheService.class));
    }

    @Test
    void failedVoiceMuteInsertRollsBackInMemoryMute() {
        CompletableFuture<Void> failedInsert = new CompletableFuture<>();
        failedInsert.completeExceptionally(new SQLException("database unavailable"));
        when(storage.insertVoiceMute(any(Punishment.class))).thenReturn(failedInsert);

        Punishment punishment = voiceMute();
        CompletableFuture<Void> result = service.persistVoiceMute(punishment, true);

        assertThrows(CompletionException.class, result::join);
        verify(voiceChatService).unmutePlayer(punishment.getTargetUuid());
    }

    @Test
    void successfulVoiceMuteInsertDoesNotRollback() {
        when(storage.insertVoiceMute(any(Punishment.class)))
                .thenReturn(CompletableFuture.completedFuture(null));

        Punishment punishment = voiceMute();
        service.persistVoiceMute(punishment, true).join();

        verify(voiceChatService, never()).unmutePlayer(punishment.getTargetUuid());
    }

    private Punishment voiceMute() {
        return Punishment.builder()
                .punishmentId("VOICE001")
                .type(PunishmentType.VOICEMUTE)
                .targetUuid(UUID.randomUUID())
                .targetName("Target")
                .reason("test")
                .staffName("Staff")
                .createdTime(System.currentTimeMillis())
                .expiryTime(-1)
                .serverOrigin("global")
                .active(true)
                .build();
    }
}
