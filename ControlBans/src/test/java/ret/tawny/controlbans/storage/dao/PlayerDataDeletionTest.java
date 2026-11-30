package ret.tawny.controlbans.storage.dao;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.model.ScheduledPunishment;
import ret.tawny.controlbans.storage.SchemaMigrator;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerDataDeletionTest {

    private Connection connection;
    private PunishmentDao dao;

    @BeforeEach
    void setUp() throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        new SchemaMigrator(connection, "sqlite").createLiteBansCompatibleSchema();
        dao = new PunishmentDao();
    }

    @AfterEach
    void tearDown() throws SQLException {
        connection.close();
    }

    @Test
    void clearPlayerDataDeletesSchedulesAndAllCurrentAndLegacyReports() throws SQLException {
        UUID target = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID reporter = UUID.randomUUID();
        dao.recordHistory(connection, target, "OldName", "192.0.2.1");
        dao.recordHistory(connection, target, "LatestName", "192.0.2.2");
        dao.recordHistory(connection, other, "OtherPlayer", "192.0.2.3");

        insertSchedule("SCHED-UUID", "LatestName", target.toString(), reporter);
        insertSchedule("SCHED-OLD", "OldName", null, reporter);
        insertSchedule("SCHED-LATEST", "LatestName", null, reporter);
        insertSchedule("SCHED-OTHER", "OldName", other.toString(), reporter);
        // Being the staff issuer does not make somebody else's schedule the target's data.
        insertSchedule("SCHED-ISSUED", "SomeoneElse", null, target);

        insertReport("R-UUID", reporter, "LatestName", target);
        insertReport("R-OLD", reporter, "OldName", null);
        insertReport("R-LATEST", reporter, "LatestName", null);
        insertReport("R-OTHER-UUID", reporter, "OldName", other);
        insertReport("R-REPORTER", target, "SomeoneElse", null);
        insertReport("R-UNRELATED", reporter, "OtherPlayer", other);

        dao.addAppeal(connection, null, target, "appeal", 1);
        dao.addNote(connection, target, "Staff", "note", 1);
        dao.clearPlayerData(connection, target);

        Set<String> schedules = dao.getAllScheduled(connection).stream()
                .map(ScheduledPunishment::scheduleId).collect(Collectors.toSet());
        assertEquals(Set.of("SCHED-OTHER", "SCHED-ISSUED"), schedules);

        Set<String> reports = dao.getReports(connection).stream()
                .map(ret.tawny.controlbans.services.ReportService.Report::id)
                .collect(Collectors.toSet());
        assertEquals(Set.of("R-OTHER-UUID", "R-UNRELATED"), reports);
        assertEquals(0, countForUuid("controlbans_history", "uuid", target));
        assertEquals(0, countForUuid("controlbans_appeals", "target_uuid", target));
        assertEquals(0, countForUuid("controlbans_notes", "uuid", target));
        assertEquals(1, countForUuid("controlbans_history", "uuid", other));
    }

    @Test
    void reportFailureRollsBackScheduleAndHistoryDeletion() throws SQLException {
        UUID target = UUID.randomUUID();
        dao.recordHistory(connection, target, "OldName", "192.0.2.10");
        insertSchedule("SCHED-ROLLBACK", "OldName", null, UUID.randomUUID());
        insertReport("R-ROLLBACK", UUID.randomUUID(), "OldName", null);
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("CREATE TRIGGER fail_report_delete BEFORE DELETE ON controlbans_reports "
                    + "BEGIN SELECT RAISE(FAIL, 'forced report deletion failure'); END");
        }

        assertThrows(SQLException.class, () -> dao.clearPlayerData(connection, target));

        assertEquals(1, countForUuid("controlbans_history", "uuid", target));
        assertTrue(dao.getScheduled(connection, "SCHED-ROLLBACK").isPresent());
        assertTrue(dao.getReport(connection, "R-ROLLBACK").isPresent());
    }

    private void insertSchedule(String id, String targetName, String targetUuid, UUID staffUuid) throws SQLException {
        dao.insertScheduled(connection, new ScheduledPunishment(
                id, ScheduledPunishment.ScheduledAction.BAN, PunishmentType.BAN,
                targetName, targetUuid, null, -1, "reason", staffUuid.toString(), "Staff",
                10_000, 1_000, false, "global"));
    }

    private void insertReport(String id, UUID reporter, String targetName, UUID targetUuid) throws SQLException {
        dao.insertReport(connection, id, reporter, "Reporter", targetName, targetUuid,
                "reason", "category", 1_000, "PENDING");
    }

    private int countForUuid(String table, String column, UUID uuid) throws SQLException {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?")) {
            stmt.setString(1, uuid.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }
}
