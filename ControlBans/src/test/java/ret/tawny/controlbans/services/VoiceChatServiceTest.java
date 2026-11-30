package ret.tawny.controlbans.services;

import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VoiceChatServiceTest {

    private SchedulerAdapter scheduler;
    private VoiceChatService service;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        scheduler = mock(SchedulerAdapter.class);
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        service = new VoiceChatService(plugin);
    }

    @Test
    void microphoneFeedbackUsesOnlyTheVoicePlayerUuid() throws Exception {
        UUID playerId = UUID.randomUUID();
        service.mutePlayer(playerId, System.currentTimeMillis() + 60_000L);

        ServerPlayer voicePlayer = mock(ServerPlayer.class);
        when(voicePlayer.getUuid()).thenReturn(playerId);

        VoicechatConnection connection = mock(VoicechatConnection.class);
        when(connection.getPlayer()).thenReturn(voicePlayer);

        MicrophonePacketEvent event = mock(MicrophonePacketEvent.class);
        when(event.getSenderConnection()).thenReturn(connection);

        Method handler = VoiceChatService.class.getDeclaredMethod(
                "onMicrophonePacket", MicrophonePacketEvent.class);
        handler.setAccessible(true);
        assertDoesNotThrow(() -> handler.invoke(service, event));

        verify(event).cancel();
        verify(voicePlayer, never()).getPlayer();
        verify(scheduler).runTaskForPlayer(eq(playerId), org.mockito.ArgumentMatchers.<Consumer<Player>>any());
    }
}
