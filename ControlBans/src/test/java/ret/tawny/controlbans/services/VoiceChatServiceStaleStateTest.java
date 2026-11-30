package ret.tawny.controlbans.services;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VoiceChatServiceStaleStateTest {

    private PunishmentService punishmentService;
    private VoiceChatService service;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        ConfigManager config = mock(ConfigManager.class);
        punishmentService = mock(PunishmentService.class);
        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getPunishmentService()).thenReturn(punishmentService);
        when(config.isGeyserEnabled()).thenReturn(false);
        service = new VoiceChatService(plugin);
    }

    @Test
    void olderNegativeLookupCannotOverwriteANewVoiceMute() throws Exception {
        UUID player = UUID.randomUUID();
        CompletableFuture<Optional<Punishment>> lookup = new CompletableFuture<>();
        when(punishmentService.getActiveVoiceMute(player)).thenReturn(lookup);

        service.updateStatus(player);
        service.mutePlayer(player, 123_456L);
        lookup.complete(Optional.empty());

        assertEquals(123_456L, states().get(player));
    }

    @Test
    void olderPositiveLookupCannotRestoreAVoiceMuteAfterUnmute() throws Exception {
        UUID player = UUID.randomUUID();
        CompletableFuture<Optional<Punishment>> lookup = new CompletableFuture<>();
        when(punishmentService.getActiveVoiceMute(player)).thenReturn(lookup);

        service.updateStatus(player);
        service.unmutePlayer(player);
        lookup.complete(Optional.of(voiceMute(player)));

        assertEquals(Long.MIN_VALUE, states().get(player));
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, Long> states() throws Exception {
        Field field = VoiceChatService.class.getDeclaredField("mutedPlayers");
        field.setAccessible(true);
        return (Map<UUID, Long>) field.get(service);
    }

    private Punishment voiceMute(UUID player) {
        return Punishment.builder()
                .punishmentId("VOICE123")
                .type(PunishmentType.VOICEMUTE)
                .targetUuid(player)
                .targetName("Target")
                .createdTime(System.currentTimeMillis())
                .expiryTime(-1L)
                .active(true)
                .build();
    }
}
