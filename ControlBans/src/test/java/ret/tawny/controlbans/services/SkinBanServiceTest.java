package ret.tawny.controlbans.services;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SkinBanServiceTest {

    @TempDir
    Path temporaryDirectory;

    private SchedulerAdapter scheduler;
    private SkinBanService service;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        scheduler = mock(SchedulerAdapter.class);
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        service = new SkinBanService(plugin);
    }

    @Test
    void applyingADefaultSkinDoesNotMutateCrossRegionVisibility() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        PlayerProfile profile = mock(PlayerProfile.class);
        ProfileProperty texture = mock(ProfileProperty.class);
        when(texture.getName()).thenReturn("textures");
        when(profile.getProperties()).thenReturn(Set.of(texture));
        when(player.getPlayerProfile()).thenReturn(profile);
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Consumer<Player> callback = invocation.getArgument(1);
            callback.accept(player);
            return null;
        }).when(scheduler).runTaskForPlayer(eq(uuid), org.mockito.ArgumentMatchers.<Consumer<Player>>any());

        service.applyDefaultSkin(uuid);

        verify(profile).removeProperty("textures");
        verify(player).setPlayerProfile(profile);
        verify(player, never()).canSee(any(Player.class));
        verify(player, never()).hidePlayer(any(ControlBansPlugin.class), any(Player.class));
        verify(player, never()).showPlayer(any(ControlBansPlugin.class), any(Player.class));
    }

    @Test
    void restoringFromALivePlayerDoesNotReadItsNameOutsideTheOwnerRegion() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(uuid);
        when(scheduler.runTaskForPlayer(eq(uuid), org.mockito.ArgumentMatchers.<Consumer<Player>>any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        service.restoreSkin(player);

        verify(player, never()).getName();
        verify(player).getUniqueId();
        verify(scheduler).runTaskForPlayer(eq(uuid), org.mockito.ArgumentMatchers.<Consumer<Player>>any());
    }
}
