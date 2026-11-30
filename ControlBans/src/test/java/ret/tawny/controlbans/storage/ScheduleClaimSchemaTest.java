package ret.tawny.controlbans.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduleClaimSchemaTest {

    private Connection connection;

    @BeforeEach
    void setUp() throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite::memory:");
    }

    @AfterEach
    void tearDown() throws SQLException {
        connection.close();
    }

    @Test
    void freshSchemaContainsClaimColumnsAndMigrationIsIdempotent() throws SQLException {
        SchemaMigrator migrator = new SchemaMigrator(connection, "sqlite");
        migrator.createLiteBansCompatibleSchema();
        migrator.createLiteBansCompatibleSchema();

        assertClaimColumns();
        assertEquals(1, ledgerRows());
    }

    @Test
    void legacyScheduleTableGainsClaimColumnsIdempotently() throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE controlbans_scheduled (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        schedule_id VARCHAR(64) NOT NULL,
                        action VARCHAR(20),
                        type VARCHAR(20),
                        target_name VARCHAR(32),
                        target_uuid VARCHAR(36),
                        target_ip VARCHAR(45),
                        duration_seconds BIGINT,
                        reason VARCHAR(2048),
                        staff_uuid VARCHAR(36),
                        staff_name VARCHAR(32),
                        execute_at BIGINT NOT NULL,
                        created_at BIGINT NOT NULL,
                        silent BOOLEAN NOT NULL DEFAULT FALSE,
                        server_origin VARCHAR(32)
                    )
                    """);
        }

        SchemaMigrator migrator = new SchemaMigrator(connection, "sqlite");
        migrator.createLiteBansCompatibleSchema();
        migrator.createLiteBansCompatibleSchema();

        assertClaimColumns();
        assertEquals(1, ledgerRows());
    }

    private void assertClaimColumns() throws SQLException {
        Set<String> columns = new HashSet<>();
        try (ResultSet rs = connection.getMetaData().getColumns(null, null, "controlbans_scheduled", null)) {
            while (rs.next()) {
                columns.add(rs.getString("COLUMN_NAME").toLowerCase(java.util.Locale.ROOT));
            }
        }
        assertTrue(columns.contains("claimed_by"));
        assertTrue(columns.contains("claim_until"));
    }

    private int ledgerRows() throws SQLException {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM controlbans_schema")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }
}
