package ret.tawny.controlbans.services;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceAction;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.storage.StorageInterface;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Tests for counts-towards-history and enabled-state filtering of escalation reads. */
class EscalationHistoryFilterTest {

    @TempDir
    Path tempDir;

    private ControlBansPlugin plugin;
    private ConfigManager config;
    private StorageInterface storage;
    private OffenceRegistry registry;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(tempDir.resolve("escalation.yml"), "presets: {}\n");
        plugin = mock(ControlBansPlugin.class);
        config = mock(ConfigManager.class);
        storage = mock(StorageInterface.class);
        registry = mock(OffenceRegistry.class);
        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getStorage()).thenReturn(storage);
        when(plugin.getOffenceRegistry()).thenReturn(registry);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("EscalationHistoryFilterTest"));
    }

    private EscalationService service() {
        return new EscalationService(plugin);
    }

    private static Offence offence(String id, boolean counts, boolean enabled) {
        List<OffenceTier> tiers = List.of(
                new OffenceTier(0, null, List.of(OffenceAction.permanent(PunishmentType.WARN))),
                new OffenceTier(1, null, List.of(OffenceAction.permanent(PunishmentType.WARN))),
                new OffenceTier(2, null, List.of(OffenceAction.permanent(PunishmentType.WARN))));
        return new Offence(id, "chat", id, "", org.bukkit.Material.PAPER, null, null, "", id,
                null, tiers, -1, counts, enabled, false, 0);
    }

    private static OffenceCategory category(boolean enabled) {
        return new OffenceCategory("chat", "Chat", "", org.bukkit.Material.PAPER,
                null, null, "", enabled, false, 0);
    }

    @Test
    void nonCountingOffenceGetsTierZeroWithoutReadingItsHistory() {
        when(config.isEscalationCrossOffence()).thenReturn(false);
        Offence offence = offence("chat.spam", false, true);

        EscalationService.TierResolution resolution = service()
                .resolveTier(UUID.randomUUID(), offence).join();

        assertEquals(0, resolution.historyCount());
        assertEquals(0, resolution.tierIndex());
        assertFalse(resolution.hasHistory());
        verify(storage, never()).countOffences(any(), any(), anyLong());
    }

    @Test
    void crossOffenceHistoryExcludesDisabledAndNonCountingOffences() {
        when(config.isEscalationCrossOffence()).thenReturn(true);
        when(registry.categoryById("chat")).thenReturn(Optional.of(category(true)));
        Offence active = offence("chat.spam", true, true);
        Offence otherActive = offence("chat.caps", true, true);
        when(registry.getOffences("chat")).thenReturn(List.of(
                active,
                otherActive,
                offence("chat.flood", false, true),
                offence("chat.removed", true, false)));

        assertEquals(List.of("chat.spam", "chat.caps"), service().countedOffenceIds(active));
    }

    @Test
    void crossOffenceHistoryExcludesADisabledCategory() {
        when(config.isEscalationCrossOffence()).thenReturn(true);
        when(registry.categoryById("chat")).thenReturn(Optional.of(category(false)));
        Offence active = offence("chat.spam", true, true);
        EscalationService service = service();

        assertEquals(List.of(), service.countedOffenceIds(active));
        assertEquals(0, service.resolveTier(UUID.randomUUID(), active).join().tierIndex());
        verify(storage, never()).countOffences(any(), any(), anyLong());
    }

    @Test
    void nonCountingCurrentOffenceStillUsesCountingPeersInCrossOffenceMode() {
        when(config.isEscalationCrossOffence()).thenReturn(true);
        when(registry.categoryById("chat")).thenReturn(Optional.of(category(true)));
        Offence current = offence("chat.spam", false, true);
        Offence peer = offence("chat.caps", true, true);
        when(registry.getOffences("chat")).thenReturn(List.of(current, peer));

        assertEquals(List.of("chat.caps"), service().countedOffenceIds(current));
    }
}
