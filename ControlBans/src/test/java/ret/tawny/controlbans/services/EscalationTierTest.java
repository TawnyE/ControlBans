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

import java.io.File;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the history-driven escalation tier resolution.
 *
 * <p>The tier that is applied to an offence is the number of times the player
 * committed that offence inside the decay window. These tests pin down the
 * window maths, the clamping to the ladder and the cross-offence counting,
 * because a mistake here silently hands out the wrong punishment duration.</p>
 */
class EscalationTierTest {

    @TempDir
    Path tempDir;

    private ControlBansPlugin plugin;
    private ConfigManager config;
    private StorageInterface storage;
    private OffenceRegistry registry;

    @BeforeEach
    void setUp() {
        plugin = mock(ControlBansPlugin.class);
        config = mock(ConfigManager.class);
        storage = mock(StorageInterface.class);

        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getStorage()).thenReturn(storage);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ControlBans-Test"));
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());

        registry = mock(OffenceRegistry.class);
        when(plugin.getOffenceRegistry()).thenReturn(registry);
    }

    private EscalationService service() {
        return new EscalationService(plugin);
    }

    private void enableCategory(String id) {
        when(registry.categoryById(id)).thenReturn(Optional.of(new OffenceCategory(
                id, id, "", org.bukkit.Material.PAPER, null, null, "", true, false, 0)));
    }

    private static Offence offence(String id, String category, int tierCount) {
        List<OffenceTier> tiers = new java.util.ArrayList<>();
        for (int i = 0; i < tierCount; i++) {
            tiers.add(new OffenceTier(i, "Tier " + i,
                    List.of(OffenceAction.temporary(PunishmentType.TEMPMUTE, 3600L * (i + 1)))));
        }
        return new Offence(id, category, "Spam", "", org.bukkit.Material.PAPER,
                null, null, "", "Spam", null, tiers, -1, true, true, false, 0);
    }

    // =========================================================================
    //  Decay window
    // =========================================================================

    @Test
    void theWindowIsZeroWhenNoDecayIsConfigured() {
        when(config.getEscalationDecayDays()).thenReturn(0);
        assertEquals(0L, service().decayWindowStart(offence("chat.spam", "chat", 3)));
    }

    @Test
    void theWindowIsZeroForANegativeDecay() {
        when(config.getEscalationDecayDays()).thenReturn(-5);
        assertEquals(0L, service().decayWindowStart(offence("chat.spam", "chat", 3)));
    }

    @Test
    void theWindowStartsBeforeNowByTheConfiguredNumberOfDays() {
        when(config.getEscalationDecayDays()).thenReturn(30);
        long before = System.currentTimeMillis();
        long window = service().decayWindowStart(offence("chat.spam", "chat", 3));
        long expected = before - 30L * 24L * 60L * 60L * 1000L;
        // The window is computed from "now", so allow a small drift.
        assertTrue(Math.abs(window - expected) < 5000L,
                "window " + window + " should be close to " + expected);
    }

    @Test
    void anOffenceLevelDecayOverridesTheGlobalOne() {
        when(config.getEscalationDecayDays()).thenReturn(30);
        List<OffenceTier> tiers = List.of(new OffenceTier(0, null,
                List.of(OffenceAction.temporary(PunishmentType.TEMPMUTE, 3600L))));
        Offence sevenDay = new Offence("chat.spam", "chat", "Spam", "", org.bukkit.Material.PAPER,
                null, null, "", "Spam", null, tiers, 7, true, true, false, 0);

        long before = System.currentTimeMillis();
        long window = service().decayWindowStart(sevenDay);
        long expected = before - 7L * 24L * 60L * 60L * 1000L;
        assertTrue(Math.abs(window - expected) < 5000L,
                "window " + window + " should be close to " + expected);
    }

    @Test
    void anOffenceLevelDecayOfZeroDisablesTheWindow() {
        when(config.getEscalationDecayDays()).thenReturn(30);
        List<OffenceTier> tiers = List.of(new OffenceTier(0, null,
                List.of(OffenceAction.temporary(PunishmentType.TEMPMUTE, 3600L))));
        Offence noDecay = new Offence("chat.spam", "chat", "Spam", "", org.bukkit.Material.PAPER,
                null, null, "", "Spam", null, tiers, 0, true, true, false, 0);
        assertEquals(0L, service().decayWindowStart(noDecay));
    }

    // =========================================================================
    //  Counted offence ids
    // =========================================================================

    @Test
    void onlyTheOffenceItselfCountsWhenCrossOffenceEscalationIsOff() {
        when(config.isEscalationCrossOffence()).thenReturn(false);
        assertEquals(List.of("chat.spam"), service().countedOffenceIds(offence("chat.spam", "chat", 3)));
    }

    @Test
    void theWholeCategoryCountsWhenCrossOffenceEscalationIsOn() {
        when(config.isEscalationCrossOffence()).thenReturn(true);
        enableCategory("chat");
        when(registry.getOffences("chat")).thenReturn(List.of(
                offence("chat.spam", "chat", 1),
                offence("chat.caps", "chat", 1)));

        assertEquals(List.of("chat.spam", "chat.caps"),
                service().countedOffenceIds(offence("chat.spam", "chat", 3)));
    }

    @Test
    void theOffenceItselfCountsWhenTheCategoryIsEmpty() {
        when(config.isEscalationCrossOffence()).thenReturn(true);
        enableCategory("chat");
        when(registry.getOffences("chat")).thenReturn(List.of());
        assertEquals(List.of("chat.spam"), service().countedOffenceIds(offence("chat.spam", "chat", 3)));
    }

    // =========================================================================
    //  Tier resolution
    // =========================================================================

    @Test
    void theTierIsTheNumberOfPriorOffences() {
        when(config.getEscalationDecayDays()).thenReturn(30);
        when(config.isEscalationCrossOffence()).thenReturn(false);
        when(storage.countOffences(any(), any(), anyLong())).thenReturn(CompletableFuture.completedFuture(2));

        Offence target = offence("chat.spam", "chat", 3);
        EscalationService.TierResolution resolution = service()
                .resolveTier(UUID.randomUUID(), target).join();

        assertEquals(2, resolution.tierIndex());
        assertEquals(2, resolution.historyCount());
        assertTrue(resolution.hasHistory());
        assertEquals(target.tierAt(2), resolution.tier());
    }

    @Test
    void aPlayerWithoutHistoryGetsTheFirstTier() {
        when(config.getEscalationDecayDays()).thenReturn(30);
        when(storage.countOffences(any(), any(), anyLong())).thenReturn(CompletableFuture.completedFuture(0));

        Offence target = offence("chat.spam", "chat", 3);
        EscalationService.TierResolution resolution = service()
                .resolveTier(UUID.randomUUID(), target).join();

        assertEquals(0, resolution.tierIndex());
        assertFalse(resolution.hasHistory());
    }

    @Test
    void theTierIsClampedToTheTopOfTheLadder() {
        when(config.getEscalationDecayDays()).thenReturn(30);
        when(storage.countOffences(any(), any(), anyLong())).thenReturn(CompletableFuture.completedFuture(99));

        Offence target = offence("chat.spam", "chat", 3);
        EscalationService.TierResolution resolution = service()
                .resolveTier(UUID.randomUUID(), target).join();

        assertEquals(2, resolution.tierIndex());
        assertEquals(99, resolution.historyCount());
    }

    @Test
    void theCountedIdsAndTheWindowArePassedToTheStorage() {
        when(config.getEscalationDecayDays()).thenReturn(0);
        when(config.isEscalationCrossOffence()).thenReturn(false);
        when(storage.countOffences(any(), any(), anyLong())).thenReturn(CompletableFuture.completedFuture(0));

        UUID uuid = UUID.randomUUID();
        service().resolveTier(uuid, offence("chat.spam", "chat", 3)).join();

        org.mockito.ArgumentCaptor<Collection<String>> ids = org.mockito.ArgumentCaptor.forClass(Collection.class);
        org.mockito.ArgumentCaptor<Long> since = org.mockito.ArgumentCaptor.forClass(Long.class);
        org.mockito.Mockito.verify(storage).countOffences(eq(uuid), ids.capture(), since.capture());
        assertEquals(List.of("chat.spam"), List.copyOf(ids.getValue()));
        assertEquals(0L, since.getValue());
    }

    @Test
    void resolvingWithoutAnOffenceFails() {
        EscalationService service = service();
        try {
            service.resolveTier(UUID.randomUUID(), null).join();
            org.junit.jupiter.api.Assertions.fail("expected a failure");
        } catch (java.util.concurrent.CompletionException e) {
            assertTrue(e.getCause() instanceof IllegalArgumentException);
        }
    }

    @Test
    void resolvingWithoutATargetFails() {
        EscalationService service = service();
        try {
            service.resolveTier(null, offence("chat.spam", "chat", 3)).join();
            org.junit.jupiter.api.Assertions.fail("expected a failure");
        } catch (java.util.concurrent.CompletionException e) {
            assertTrue(e.getCause() instanceof IllegalArgumentException);
        }
    }

    // =========================================================================
    //  Reason template
    // =========================================================================

    @Test
    void theReasonTemplateIsFilledIn() {
        when(config.getEscalationReasonTemplate()).thenReturn("{offence} | {category} | tier {tier} | {reason} | {notes}");
        Offence target = offence("chat.spam", "chat", 3);
        OffenceTier tier = target.tierAt(1);

        String reason = service().buildOffenceReason(target, tier, 1, 4, "was very rude");
        assertEquals("Spam | chat | tier 1 | Spam | was very rude", reason);
    }

    @Test
    void anEmptyNotesSectionIsCleanedUp() {
        when(config.getEscalationReasonTemplate()).thenReturn("{offence} - {reason} | {notes}");
        Offence target = offence("chat.spam", "chat", 3);
        OffenceTier tier = target.tierAt(0);

        String reason = service().buildOffenceReason(target, tier, 0, 0, null);
        assertEquals("Spam - Spam", reason);
    }

    @Test
    void anOffenceReasonTemplateOverridesTheGlobalOne() {
        when(config.getEscalationReasonTemplate()).thenReturn("global");
        List<OffenceTier> tiers = List.of(new OffenceTier(0, null,
                List.of(OffenceAction.temporary(PunishmentType.TEMPMUTE, 3600L))));
        Offence target = new Offence("chat.spam", "chat", "Spam", "", org.bukkit.Material.PAPER,
                null, null, "", "Spam", "offence {offence}", tiers, -1, true, true, false, 0);

        String reason = service().buildOffenceReason(target, target.tierAt(0), 0, 0, "");
        assertEquals("offence Spam", reason);
    }

    @Test
    void theTierLabelIsUsedWhenTheTemplateAsksForIt() {
        when(config.getEscalationReasonTemplate()).thenReturn("{tier_label}");
        List<OffenceTier> tiers = List.of(new OffenceTier(0, "<text>First offence</text>",
                List.of(OffenceAction.temporary(PunishmentType.TEMPMUTE, 3600L))));
        Offence target = new Offence("chat.spam", "chat", "Spam", "", org.bukkit.Material.PAPER,
                null, null, "", "Spam", null, tiers, -1, true, true, false, 0);

        String reason = service().buildOffenceReason(target, target.tierAt(0), 0, 0, "");
        assertEquals("First offence", reason);
    }

    @Test
    void aMissingTemplateFallsBackToAUsableReason() {
        when(config.getEscalationReasonTemplate()).thenReturn("");
        Offence target = offence("chat.spam", "chat", 3);
        String reason = service().buildOffenceReason(target, target.tierAt(0), 0, 0, "");
        assertEquals("Spam: Spam", reason);
    }
}
