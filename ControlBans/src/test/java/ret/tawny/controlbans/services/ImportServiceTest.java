package ret.tawny.controlbans.services;

import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImportServiceTest {

    private ControlBansPlugin plugin;
    private LocaleManager locale;
    private SchedulerAdapter scheduler;
    private ImportService service;

    @BeforeEach
    void setUp() {
        plugin = mock(ControlBansPlugin.class);
        locale = mock(LocaleManager.class);
        scheduler = mock(SchedulerAdapter.class);
        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        service = new ImportService(plugin, mock(StorageInterface.class), locale);
    }

    @Test
    void playerImportFeedbackUsesThePlayersEntityRegion() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(uuid);
        Component message = Component.text("import complete");

        ImportService.FeedbackTarget target = ImportService.FeedbackTarget.capture(player);
        service.tell(target, message);

        verify(scheduler).runTaskForPlayer(eq(uuid), org.mockito.ArgumentMatchers.<Consumer<Player>>any());
        verify(scheduler, never()).runTask(any(Runnable.class));
    }

    @Test
    void consoleImportFeedbackUsesTheGlobalRegion() {
        CommandSender console = mock(CommandSender.class);
        Component message = Component.text("import complete");

        ImportService.FeedbackTarget target = ImportService.FeedbackTarget.capture(console);
        service.tell(target, message);

        org.mockito.ArgumentCaptor<Runnable> captor = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTask(captor.capture());
        captor.getValue().run();
        verify(console).sendMessage(message);
    }

    @Test
    void databaseAndLocaleStateAreCapturedBeforeTheAsyncImport() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("import.sources.test.type", "mysql");
        config.set("import.sources.test.host", "db.example");
        config.set("import.sources.test.port", 3307);
        config.set("import.sources.test.database", "records");
        config.set("import.sources.test.username", "staff");
        config.set("import.sources.test.password", "secret");
        when(plugin.getConfig()).thenReturn(config);
        when(locale.getRawMessage(anyString())).thenAnswer(invocation -> "message:" + invocation.getArgument(0));
        when(scheduler.callSync(any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Supplier<Object> supplier = (Supplier<Object>) invocation.getArgument(0);
            return CompletableFuture.completedFuture(supplier.get());
        });

        ImportService.DatabaseSnapshot snapshot = service
                .captureDatabaseSnapshot("import.sources.test", "mysql", "records.db").join();

        assertEquals("mysql", snapshot.settings().type());
        assertEquals("db.example", snapshot.settings().host());
        assertEquals(3307, snapshot.settings().port());
        assertEquals("records", snapshot.settings().database());
        assertEquals("staff", snapshot.settings().username());
        assertEquals("secret", snapshot.settings().password());
        assertEquals("records", snapshot.settings().file());
        assertEquals("message:import.essentials-success",
                snapshot.messages().templates().get("import.essentials-success"));
    }

    @Test
    void capturedLocaleTemplatesAreImmutableAndRenderable() {
        Map<String, String> templates = new HashMap<>();
        templates.put("import.essentials-success", "Imported <count> records");

        ImportService.ImportMessages messages = new ImportService.ImportMessages(templates);
        templates.put("import.essentials-success", "changed");

        assertEquals(Component.text("Imported 7 records"), messages.render("import.essentials-success",
                net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("count", "7")));
        assertThrows(UnsupportedOperationException.class,
                () -> messages.templates().put("new", "value"));
    }
}
