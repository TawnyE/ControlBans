package ret.tawny.controlbans.services;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImportSemanticsTest {

    @TempDir
    Path temporaryDirectory;

    private StorageInterface storage;
    private ImportService service;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        storage = mock(StorageInterface.class);
        when(plugin.getSchedulerAdapter()).thenReturn(mock(SchedulerAdapter.class));
        when(storage.importPunishment(any())).thenReturn(CompletableFuture.completedFuture(null));
        service = new ImportService(plugin, storage, mock(LocaleManager.class));
    }

    @Test
    void expiredEssentialsMuteIsNotResurrectedAsPermanent() throws Exception {
        UUID target = UUID.randomUUID();
        File file = temporaryDirectory.resolve(target + ".yml").toFile();
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("muted", true);
        yaml.set("mute-timeout", System.currentTimeMillis() - 60_000L);
        yaml.set("mute-reason", "expired");
        yaml.save(file);

        Method method = ImportService.class.getDeclaredMethod("processEssentialsFile", File.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        CompletableFuture<Boolean> result = (CompletableFuture<Boolean>) method.invoke(service, file);

        assertFalse(result.join());
        verify(storage, never()).importPunishment(any());
    }

    @Test
    void liteBansIpBanRetainsItsTypeMarkerAndAddress() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE litebans_bans (uuid TEXT, until LONG, ip TEXT, reason TEXT, banned_by_name TEXT, time LONG, active BOOLEAN, ipban BOOLEAN)");
                statement.execute("INSERT INTO litebans_bans VALUES ('11111111-1111-1111-1111-111111111111', 4102444800000, '203.0.113.42', 'test', 'Staff', 1, 1, 1)");
            }

            int imported = importLiteBansTable(connection, "bans");

            assertEquals(1, imported);
            Punishment punishment = capturedPunishment();
            assertEquals(PunishmentType.TEMPIPBAN, punishment.getType());
            assertEquals("203.0.113.42", punishment.getTargetIp());
            assertTrue(punishment.isIpBan());
        }
    }

    @Test
    void advancedBanIpTargetIsNotParsedAsAnAccountUuid() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE Punishments (uuid TEXT, name TEXT, reason TEXT, operator TEXT, punishmentType TEXT, start LONG, end LONG)");
                statement.execute("INSERT INTO Punishments VALUES ('2001:db8::42', '', 'test', 'Staff', 'IP_BAN', 1, 4102444800000)");
            }

            Method method = ImportService.class.getDeclaredMethod("importAdvancedBanTable",
                    Connection.class, ImportService.FeedbackTarget.class, ImportService.ImportMessages.class);
            method.setAccessible(true);
            int imported = (int) method.invoke(service, connection,
                    new ImportService.FeedbackTarget(null, null), new ImportService.ImportMessages(Map.of()));

            assertEquals(1, imported);
            Punishment punishment = capturedPunishment();
            assertEquals(PunishmentType.TEMPIPBAN, punishment.getType());
            assertEquals("2001:db8::42", punishment.getTargetIp());
            assertTrue(punishment.isIpBan());
        }
    }

    private int importLiteBansTable(Connection connection, String table) throws Exception {
        Method method = ImportService.class.getDeclaredMethod("importTable",
                Connection.class, String.class, ImportService.FeedbackTarget.class, ImportService.ImportMessages.class);
        method.setAccessible(true);
        return (int) method.invoke(service, connection, table,
                new ImportService.FeedbackTarget(null, null), new ImportService.ImportMessages(Map.of()));
    }

    private Punishment capturedPunishment() {
        ArgumentCaptor<Punishment> captor = ArgumentCaptor.forClass(Punishment.class);
        verify(storage).importPunishment(captor.capture());
        return captor.getValue();
    }
}
