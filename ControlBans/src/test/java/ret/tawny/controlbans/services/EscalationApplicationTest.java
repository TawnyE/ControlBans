package ret.tawny.controlbans.services;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceAction;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceContext;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.ui.MenuManager;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Final-authorization and asynchronous tier-assignment regressions for offence application. */
class EscalationApplicationTest {

    @TempDir
    Path tempDir;

    private ControlBansPlugin plugin;
    private ConfigManager config;
    private StorageInterface storage;
    private OffenceRegistry registry;
    private PunishmentService punishmentService;
    private PlayerResolver playerResolver;
    private SchedulerAdapter scheduler;
    private MenuManager menuManager;
    private Player staff;
    private UUID targetUuid;

    @BeforeEach
    void setUp() {
        try {
            Files.writeString(tempDir.resolve("escalation.yml"), "presets: {}\n");
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }

        plugin = mock(ControlBansPlugin.class);
        config = mock(ConfigManager.class);
        storage = mock(StorageInterface.class);
        registry = mock(OffenceRegistry.class);
        punishmentService = mock(PunishmentService.class);
        playerResolver = mock(PlayerResolver.class);
        scheduler = mock(SchedulerAdapter.class);
        menuManager = mock(MenuManager.class);
        LocaleManager locale = mock(LocaleManager.class);
        staff = mock(Player.class);
        targetUuid = UUID.randomUUID();

        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getStorage()).thenReturn(storage);
        when(plugin.getOffenceRegistry()).thenReturn(registry);
        when(plugin.getPunishmentService()).thenReturn(punishmentService);
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        when(plugin.getMenuManager()).thenReturn(menuManager);
        when(plugin.getLocaleManager()).thenReturn(locale);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("EscalationApplicationTest"));
        when(punishmentService.getPlayerResolver()).thenReturn(playerResolver);
        when(playerResolver.getPlayerUuid(anyString())).thenReturn(CompletableFuture.completedFuture(targetUuid));
        when(storage.countOffences(any(), any(), anyLong())).thenReturn(CompletableFuture.completedFuture(0));
        when(locale.getRawMessage(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(config.isActionPermissionRequired()).thenReturn(false);
        when(config.isEscalationCrossOffence()).thenReturn(false);
        when(config.getEscalationReasonTemplate()).thenReturn("{offence}: {reason}");

        when(registry.categoryById("chat")).thenReturn(Optional.of(category("", true)));
        when(menuManager.categoryPermission(any())).thenAnswer(invocation -> {
            OffenceCategory value = invocation.getArgument(0);
            return value == null ? null : value.permission();
        });
        when(menuManager.offencePermission(any())).thenAnswer(invocation -> {
            Offence value = invocation.getArgument(0);
            return value == null ? null : value.permission();
        });

        when(staff.getUniqueId()).thenReturn(UUID.randomUUID());
        when(staff.getName()).thenReturn("Staff");
        when(staff.hasPermission(anyString())).thenReturn(false);
        when(scheduler.callSyncForPlayer(eq(staff), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Supplier<Object> supplier = (Supplier<Object>) invocation.getArgument(1);
            return CompletableFuture.completedFuture(supplier.get());
        });
        when(scheduler.callSync(any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Supplier<Object> supplier = (Supplier<Object>) invocation.getArgument(0);
            return CompletableFuture.completedFuture(supplier.get());
        });
        when(punishmentService.warnPlayer(any(), any(), any(), any(), anyBoolean(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));
    }

    private EscalationService service() {
        return new EscalationService(plugin);
    }

    private static OffenceCategory category(String permission, boolean enabled) {
        return new OffenceCategory("chat", "Chat", "", org.bukkit.Material.PAPER,
                null, null, permission, enabled, false, 0);
    }

    private static Offence offence(String id, String permission) {
        return offence(id, permission, true, true);
    }

    private static Offence offence(String id, String permission, boolean counts, boolean enabled) {
        List<OffenceTier> tiers = List.of(
                new OffenceTier(0, null, List.of(OffenceAction.permanent(PunishmentType.WARN))),
                new OffenceTier(1, null, List.of(OffenceAction.permanent(PunishmentType.WARN))),
                new OffenceTier(2, null, List.of(OffenceAction.permanent(PunishmentType.WARN))));
        return new Offence(id, "chat", id, "", org.bukkit.Material.PAPER, null, null, permission, id,
                null, tiers, -1, counts, enabled, false, 0);
    }

    private static void assertDenied(CompletableFuture<EscalationService.OffenceApplyResult> future) {
        CompletionException exception = assertThrows(CompletionException.class, future::join);
        assertInstanceOf(IllegalStateException.class, exception.getCause());
    }

    @Test
    void missingCategoryIsRejectedAtFinalApplication() {
        when(registry.categoryById("chat")).thenReturn(Optional.empty());

        assertDenied(service().applyOffence(null, "Target", offence("chat.spam", ""), -1, null, false));
        verify(playerResolver, never()).getPlayerUuid(anyString());
    }

    @Test
    void disabledCategoryIsRejectedAtFinalApplication() {
        when(registry.categoryById("chat")).thenReturn(Optional.of(category("", false)));

        assertDenied(service().applyOffence(null, "Target", offence("chat.spam", ""), -1, null, false));
        verify(playerResolver, never()).getPlayerUuid(anyString());
    }

    @Test
    void disabledOffenceIsRejectedAtFinalApplication() {
        assertDenied(service().applyOffence(null, "Target",
                offence("chat.spam", "", true, false), -1, null, false));
        verify(playerResolver, never()).getPlayerUuid(anyString());
    }

    @Test
    void taxonomyCategoryPermissionIsCapturedAndEnforced() {
        when(registry.categoryById("chat")).thenReturn(Optional.of(category("category.required", true)));

        assertDenied(service().applyOffence(staff, "Target", offence("chat.spam", ""), -1, null, false));

        verify(staff).hasPermission("category.required");
        verify(playerResolver, never()).getPlayerUuid(anyString());
    }

    @Test
    void menuCategoryPermissionReplacesTaxonomyAtFinalApplication() {
        when(registry.categoryById("chat")).thenReturn(Optional.of(category("taxonomy.category", true)));
        when(menuManager.categoryPermission(any())).thenReturn("menu.category");
        when(staff.hasPermission("menu.category")).thenReturn(true);

        EscalationService.OffenceApplyResult result = service()
                .applyOffence(staff, "Target", offence("chat.spam", ""), -1, null, false).join();

        assertTrue(result.succeeded());
        verify(staff, never()).hasPermission("taxonomy.category");
    }

    @Test
    void emptyMenuCategoryPermissionRemovesTaxonomyRequirementAtFinalApplication() {
        when(registry.categoryById("chat")).thenReturn(Optional.of(category("taxonomy.category", true)));
        when(menuManager.categoryPermission(any())).thenReturn("");

        EscalationService.OffenceApplyResult result = service()
                .applyOffence(staff, "Target", offence("chat.spam", ""), -1, null, false).join();

        assertTrue(result.succeeded());
        verify(staff, never()).hasPermission("taxonomy.category");
    }

    @Test
    void emptyMenuOffencePermissionRemovesTaxonomyRequirementAtFinalApplication() {
        Offence offence = offence("chat.spam", "taxonomy.offence");
        when(menuManager.offencePermission(offence)).thenReturn("");

        EscalationService.OffenceApplyResult result = service()
                .applyOffence(staff, "Target", offence, -1, null, false).join();

        assertTrue(result.succeeded());
        verify(staff, never()).hasPermission("taxonomy.offence");
    }

    @Test
    void menuOffencePermissionCanAddAFinalRequirement() {
        Offence offence = offence("chat.spam", "");
        when(menuManager.offencePermission(offence)).thenReturn("menu.offence");

        assertDenied(service().applyOffence(staff, "Target", offence, -1, null, false));
        verify(staff).hasPermission("menu.offence");
        verify(playerResolver, never()).getPlayerUuid(anyString());
    }

    @Test
    void consoleIgnoresCategoryAndOffenceRequirements() {
        when(registry.categoryById("chat")).thenReturn(Optional.of(category("category.required", true)));
        CommandSender console = mock(CommandSender.class);
        when(console.getName()).thenReturn("Console");
        when(console.hasPermission(anyString())).thenReturn(false);

        EscalationService.OffenceApplyResult result = service()
                .applyOffence(console, "Target", offence("chat.spam", "offence.required"), -1, null, false).join();

        assertTrue(result.succeeded());
    }

    @Test
    void nonCountingOffenceStillAppliesTierZeroAndWritesItsAction() {
        Offence offence = offence("chat.spam", "", false, true);
        List<OffenceContext> contexts = new CopyOnWriteArrayList<>();
        when(punishmentService.warnPlayer(any(), any(), any(), any(), anyBoolean(), any(), any()))
                .thenAnswer(invocation -> {
                    contexts.add(invocation.getArgument(6));
                    return CompletableFuture.completedFuture(null);
                });

        EscalationService.OffenceApplyResult result = service()
                .applyOffence(null, "Target", offence, -1, null, false).join();

        assertTrue(result.succeeded());
        assertEquals(1, contexts.size());
        assertEquals(0, contexts.get(0).escalationTier());
        verify(storage, never()).countOffences(any(), any(), anyLong());
    }

    @Test
    void catalogueEntriesUseTheSameEffectivePermissionAsInventoryPrechecks() {
        when(config.isOffencesEnabled()).thenReturn(true);
        OffenceCategory category = category("taxonomy.category", true);
        Offence registered = offence("chat.spam", "taxonomy.offence");
        when(registry.getCategories()).thenReturn(List.of(category));
        when(registry.getOffences()).thenReturn(List.of(registered));
        when(menuManager.offencePermission(registered)).thenReturn("");

        Offence catalogueEntry = service().getCatalogue().byId("chat.spam").orElseThrow();

        assertEquals("", catalogueEntry.permission());
        assertTrue(catalogueEntry.isPermitted(false));
    }

    @Test
    void concurrentApplicationsResolveAndInsertBeforeTheNextTierIsChosen() throws Exception {
        AtomicInteger countCalls = new AtomicInteger();
        AtomicInteger writeCalls = new AtomicInteger();
        CompletableFuture<Integer> firstCount = new CompletableFuture<>();
        CompletableFuture<Void> firstWrite = new CompletableFuture<>();
        List<OffenceContext> contexts = new CopyOnWriteArrayList<>();
        when(storage.countOffences(any(), any(), anyLong())).thenAnswer(invocation -> {
            if (countCalls.incrementAndGet() == 1) return firstCount;
            return CompletableFuture.completedFuture(writeCalls.get());
        });
        when(punishmentService.warnPlayer(any(), any(), any(), any(), anyBoolean(), any(), any()))
                .thenAnswer(invocation -> {
                    contexts.add(invocation.getArgument(6));
                    writeCalls.incrementAndGet();
                    return writeCalls.get() == 1 ? firstWrite : CompletableFuture.completedFuture(null);
                });
        EscalationService service = service();
        Offence offence = offence("chat.spam", "");

        CompletableFuture<EscalationService.OffenceApplyResult> first =
                service.applyOffence(null, "Target", offence, -1, null, false);
        CompletableFuture<EscalationService.OffenceApplyResult> second =
                service.applyOffence(null, "Target", offence, -1, null, false);
        assertEquals(1, countCalls.get(), "the second history read must wait for the first application");

        firstCount.complete(0);
        assertEquals(1, writeCalls.get());
        assertEquals(1, countCalls.get(), "the second history read must also wait for the first insert");
        assertFalse(second.isDone());

        firstWrite.complete(null);
        assertTrue(first.join().succeeded());
        assertTrue(second.join().succeeded());
        assertEquals(2, countCalls.get());
        assertEquals(List.of(0, 1), contexts.stream().map(OffenceContext::escalationTier).toList());
        assertStripeMapCleanedUp(service);
    }

    @Test
    void crossOffenceApplicationsShareTheirCategoryStripe() {
        when(config.isEscalationCrossOffence()).thenReturn(true);
        AtomicInteger countCalls = new AtomicInteger();
        AtomicInteger writeCalls = new AtomicInteger();
        CompletableFuture<Integer> firstCount = new CompletableFuture<>();
        CompletableFuture<Void> firstWrite = new CompletableFuture<>();
        List<OffenceContext> contexts = new CopyOnWriteArrayList<>();
        Offence firstOffence = offence("chat.spam", "");
        Offence secondOffence = offence("chat.caps", "");
        when(registry.getOffences("chat")).thenReturn(List.of(firstOffence, secondOffence));
        when(storage.countOffences(any(), any(), anyLong())).thenAnswer(invocation -> {
            if (countCalls.incrementAndGet() == 1) return firstCount;
            return CompletableFuture.completedFuture(writeCalls.get());
        });
        when(punishmentService.warnPlayer(any(), any(), any(), any(), anyBoolean(), any(), any()))
                .thenAnswer(invocation -> {
                    contexts.add(invocation.getArgument(6));
                    writeCalls.incrementAndGet();
                    return writeCalls.get() == 1 ? firstWrite : CompletableFuture.completedFuture(null);
                });
        EscalationService service = service();

        service.applyOffence(null, "Target", firstOffence, -1, null, false);
        CompletableFuture<EscalationService.OffenceApplyResult> second =
                service.applyOffence(null, "Target", secondOffence, -1, null, false);
        assertEquals(1, countCalls.get());

        firstCount.complete(0);
        assertEquals(1, countCalls.get());
        firstWrite.complete(null);

        assertTrue(second.join().succeeded());
        assertEquals(List.of(0, 1), contexts.stream().map(OffenceContext::escalationTier).toList());
    }

    @Test
    void differentOffencesDoNotShareAStripeWhenCrossOffenceIsDisabled() {
        CompletableFuture<Integer> firstCount = new CompletableFuture<>();
        AtomicInteger countCalls = new AtomicInteger();
        when(storage.countOffences(any(), any(), anyLong())).thenAnswer(invocation ->
                countCalls.incrementAndGet() == 1
                        ? firstCount
                        : CompletableFuture.completedFuture(0));
        EscalationService service = service();

        service.applyOffence(null, "Target", offence("chat.spam", ""), -1, null, false);
        service.applyOffence(null, "Target", offence("chat.caps", ""), -1, null, false);

        assertEquals(2, countCalls.get(), "independent offence ladders need not block each other");
        firstCount.complete(0);
    }

    @SuppressWarnings("unchecked")
    private static void assertStripeMapCleanedUp(EscalationService service) throws Exception {
        Field field = EscalationService.class.getDeclaredField("applicationStripes");
        field.setAccessible(true);
        assertTrue(((Map<Object, Object>) field.get(service)).isEmpty());
    }
}
