package ret.tawny.controlbans.commands;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.bukkit.command.CommandSender;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.services.CacheService;
import ret.tawny.controlbans.services.OnlinePlayerRegistry;
import ret.tawny.controlbans.services.PunishmentService;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OnlinePlayerRegistryTest {

    private OnlinePlayerRegistry registry;
    private TestCommand command;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        registry = new OnlinePlayerRegistry();

        when(plugin.getLocaleManager()).thenReturn(mock(LocaleManager.class));
        when(plugin.getPunishmentService()).thenReturn(mock(PunishmentService.class));
        when(plugin.getSchedulerAdapter()).thenReturn(mock(SchedulerAdapter.class));
        CacheService cacheService = mock(CacheService.class);
        when(cacheService.getOfflineSuggestions(anyString())).thenReturn(List.of());
        when(plugin.getCacheService()).thenReturn(cacheService);
        when(plugin.getOnlinePlayerRegistry()).thenReturn(registry);

        command = new TestCommand(plugin);
    }

    @Test
    void registryTracksNamesAndRemovesDisconnectedPlayers() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        registry.track(first, "Bravo");
        registry.track(second, "alpha");

        assertEquals(List.of("alpha", "Bravo"), registry.names());
        assertEquals(List.of("Bravo"), registry.namesStartingWith("b"));

        registry.untrack(second);
        assertEquals(List.of("Bravo"), registry.names());
    }

    @Test
    void tabCompletionUsesTheRegionMaintainedRegistry() {
        registry.track(UUID.randomUUID(), "OnlineOne");
        registry.track(UUID.randomUUID(), "OnlineTwo");

        assertEquals(List.of("OnlineOne", "OnlineTwo"), command.suggestions(""));
        assertEquals(List.of("OnlineTwo"), command.suggestions("onlinet"));
    }

    private static final class TestCommand extends CommandBase {
        private TestCommand(ControlBansPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean execute(CommandSender sender, String[] args) {
            return true;
        }

        private List<String> suggestions(String argument) {
            return getPlayerSuggestions(argument);
        }
    }
}
