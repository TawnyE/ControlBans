package ret.tawny.controlbans.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that the schema migration is idempotent.
 *
 * <p>The migrator runs on every boot, so it has to be safe to run twice on the
 * same database — and it also has to survive a database that was created by an
 * older version of the plugin (missing columns). Both paths are covered here
 * against a real in-memory SQLite database.</p>
 */
class SchemaMigratorTest {

    private Connection conn;
    private SchemaMigrator migrator;

    @BeforeEach
    void setUp() throws SQLException {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        migrator = new SchemaMigrator(conn, "sqlite");
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    private List<String> columnsOf(String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (ResultSet rs = conn.getMetaData().getColumns(null, null, table, null)) {
            while (rs.next()) {
                columns.add(rs.getString("COLUMN_NAME").toLowerCase(java.util.Locale.ROOT));
            }
        }
        return columns;
    }

    private boolean tableExists(String table) throws SQLException {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, table, null)) {
            return rs.next();
        }
    }

    // =========================================================================
    //  Idempotency
    // =========================================================================

    @Test
    void runningTheMigrationTwiceDoesNotFail() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        migrator.createLiteBansCompatibleSchema();
        assertTrue(tableExists("controlbans_bans"));
    }

    @Test
    void runningTheMigrationTwiceDoesNotDuplicateTheLedgerRows() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        migrator.createLiteBansCompatibleSchema();

        int rows = 0;
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM controlbans_schema")) {
            assertTrue(rs.next());
            rows = rs.getInt(1);
        }
        assertEquals(1, rows, "the schema version must only be recorded once");
    }

    @Test
    void theSchemaVersionIsRecorded() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        assertEquals(SchemaMigrator.CURRENT_SCHEMA_VERSION, migrator.getCurrentSchemaVersion());
    }

    @Test
    void theSchemaVersionIsZeroForAFreshDatabase() {
        assertEquals(0, migrator.getCurrentSchemaVersion());
    }

    // =========================================================================
    //  Offence columns
    // =========================================================================

    @Test
    void everyPunishmentTableHasTheOffenceColumns() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        for (String table : new String[] {
                "controlbans_bans", "controlbans_mutes", "controlbans_warnings",
                "controlbans_kicks", "controlbans_voicemutes"}) {
            List<String> columns = columnsOf(table);
            assertTrue(columns.contains("offence_id"), table + " is missing offence_id");
            assertTrue(columns.contains("offence_category"), table + " is missing offence_category");
            assertTrue(columns.contains("escalation_tier"), table + " is missing escalation_tier");
        }
    }

    @Test
    void everyPunishmentTableHasATemplateColumn() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        for (String table : new String[] {
                "controlbans_bans", "controlbans_mutes", "controlbans_warnings",
                "controlbans_kicks", "controlbans_voicemutes"}) {
            assertTrue(columnsOf(table).contains("template"), table + " is missing template");
        }
    }

    @Test
    void theOffenceLookupIndexExists() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        List<String> indexes = new ArrayList<>();
        try (ResultSet rs = conn.getMetaData().getIndexInfo(null, null, "controlbans_bans", false, false)) {
            while (rs.next()) {
                String name = rs.getString("INDEX_NAME");
                if (name != null) indexes.add(name.toLowerCase(java.util.Locale.ROOT));
            }
        }
        assertTrue(indexes.contains("idx_bans_uuid_offence"),
                "expected the (uuid, offence_id) index, got: " + indexes);
    }

    // =========================================================================
    //  Legacy database upgrade
    // =========================================================================

    @Test
    void anOldDatabaseGetsTheMissingOffenceColumns() throws SQLException {
        // Simulate a v1 database: the punishment tables exist but without the
        // offence columns and without the schema ledger.
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE controlbans_bans (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        punishment_id VARCHAR(8),
                        uuid VARCHAR(36) NOT NULL,
                        ip VARCHAR(45),
                        reason VARCHAR(2048),
                        banned_by_uuid VARCHAR(36),
                        banned_by_name VARCHAR(32),
                        removed_by_uuid VARCHAR(36),
                        removed_by_name VARCHAR(32),
                        removed_by_date BIGINT,
                        time BIGINT NOT NULL,
                        until BIGINT NOT NULL,
                        template VARCHAR(64),
                        server_scope VARCHAR(32),
                        server_origin VARCHAR(32),
                        silent BOOLEAN NOT NULL DEFAULT FALSE,
                        ipban BOOLEAN NOT NULL DEFAULT FALSE,
                        active BOOLEAN NOT NULL DEFAULT TRUE
                    )
                    """);
            stmt.execute("INSERT INTO controlbans_bans (punishment_id, uuid, time, until, template) "
                    + "VALUES ('BAN001', '11111111-1111-1111-1111-111111111111', 1000, -1, 'chat.spam')");
        }

        migrator.createLiteBansCompatibleSchema();

        List<String> columns = columnsOf("controlbans_bans");
        assertTrue(columns.contains("offence_id"), "offence_id was not added");
        assertTrue(columns.contains("offence_category"), "offence_category was not added");
        assertTrue(columns.contains("escalation_tier"), "escalation_tier was not added");

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT offence_id FROM controlbans_bans WHERE punishment_id = 'BAN001'")) {
            assertTrue(rs.next());
            assertEquals("chat.spam", rs.getString("offence_id"),
                    "the legacy template column must be copied into offence_id");
        }
    }

    @Test
    void theBackFillDoesNotOverwriteAnExistingOffenceId() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("INSERT INTO controlbans_bans (punishment_id, uuid, time, until, template, offence_id) "
                    + "VALUES ('BAN002', '22222222-2222-2222-2222-222222222222', 1000, -1, 'legacy.preset', 'chat.spam')");
        }

        // Force the data migration to run again by clearing the ledger.
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM controlbans_schema");
        }
        migrator.createLiteBansCompatibleSchema();

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT offence_id FROM controlbans_bans WHERE punishment_id = 'BAN002'")) {
            assertTrue(rs.next());
            assertEquals("chat.spam", rs.getString("offence_id"));
        }
    }

    @Test
    void theOldTemplateColumnIsKeptForCompatibility() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("INSERT INTO controlbans_bans (punishment_id, uuid, time, until, template) "
                    + "VALUES ('BAN003', '33333333-3333-3333-3333-333333333333', 1000, -1, 'chat.spam')");
        }
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT template FROM controlbans_bans WHERE punishment_id = 'BAN003'")) {
            assertTrue(rs.next());
            assertEquals("chat.spam", rs.getString("template"));
        }
    }

    @Test
    void theSchemaLedgerTableExists() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        assertTrue(tableExists("controlbans_schema"));
    }

    @Test
    void theOffenceColumnsAreNullableSoOldRowsStayValid() throws SQLException {
        migrator.createLiteBansCompatibleSchema();
        try (Statement stmt = conn.createStatement()) {
            // No offence_id at all — the row must still be insertable.
            stmt.execute("INSERT INTO controlbans_bans (punishment_id, uuid, time, until) "
                    + "VALUES ('BAN004', '44444444-4444-4444-4444-444444444444', 1000, -1)");
        }
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT offence_id, escalation_tier FROM controlbans_bans "
                     + "WHERE punishment_id = 'BAN004'")) {
            assertTrue(rs.next());
            assertEquals(null, rs.getString("offence_id"));
            assertEquals(0, rs.getInt("escalation_tier"));
        }
        assertFalse(false);
    }
}
