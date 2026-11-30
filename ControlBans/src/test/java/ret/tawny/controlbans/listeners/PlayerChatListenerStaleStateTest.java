package ret.tawny.controlbans.listeners;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.services.PunishmentService;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlayerChatListenerStaleStateTest {

    private PunishmentService punishmentService;
    private PlayerChatListener listener;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        punishmentService = mock(PunishmentService.class);
        when(plugin.getPunishmentService()).thenReturn(punishmentService);
        listener = new PlayerChatListener(plugin);
    }

    @Test
    void olderNegativeLookupCannotOverwriteANewMute() {
        UUID player = UUID.randomUUID();
        CompletableFuture<Optional<Punishment>> lookup = new CompletableFuture<>();
        when(punishmentService.getActiveMuteForEnforcement(player)).thenReturn(lookup);
        when(punishmentService.getActiveIpMute("203.0.113.10"))
                .thenReturn(CompletableFuture.completedFuture(Optional.empty()));

        listener.preloadMuteState(player, "203.0.113.10");
        listener.cacheMuteState(player, mute(player));
        lookup.complete(Optional.empty());

        assertTrue(listener.isMuted(player));
    }

    @Test
    void olderPositiveLookupCannotRestoreAMuteAfterInvalidation() {
        UUID player = UUID.randomUUID();
        CompletableFuture<Optional<Punishment>> lookup = new CompletableFuture<>();
        when(punishmentService.getActiveMuteForEnforcement(player)).thenReturn(lookup);

        listener.preloadMuteState(player, null);
        listener.invalidateMuteCache(player);
        lookup.complete(Optional.of(mute(player)));

        assertFalse(listener.isMuted(player));
    }

    private Punishment mute(UUID player) {
        return Punishment.builder()
                .punishmentId("MUTE1234")
                .type(PunishmentType.MUTE)
                .targetUuid(player)
                .targetName("Target")
                .reason("test")
                .createdTime(System.currentTimeMillis())
                .expiryTime(-1L)
                .active(true)
                .build();
    }
}
