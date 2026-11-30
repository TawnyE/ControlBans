package ret.tawny.controlbans.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;

public class SchemaMigrator {

    private static final Logger LOGGER = Logger.getLogger("ControlBans-Schema");

    /**
     * Current schema version.
     *
     * <p>1 = the original LiteBans-compatible layout.
     * 2 = the offence taxonomy layout (offence_id / offence_category /
     * escalation_tier on every punishment table plus the missing
     * {@code template} column on kicks and voice mutes).</p>
     * 3 = distributed schedule claiming (claimed_by / claim_until).
     */
    public static final int CURRENT_SCHEMA_VERSION = 3;

    private final Connection connection;
    private final String databaseType;

    public SchemaMigrator(Connection connection, String databaseType) {
        this.connection = connection;
        this.databaseType = databaseType;
    }

    public void createLiteBansCompatibleSchema() throws SQLException {
        createBansTable();
        createMutesTable();
        createKicksTable();
        createWarningsTable();
        createHistoryTable();
        createConfigTable();
        createAppealsTable();
        createVoiceMutesTable();
        createReportsTable();
        createNotesTable();
        createScheduledPunishmentsTable();
        createSchemaLedgerTable();

        // Idempotent ALTER migrations for DBs created by older versions.
        ensureColumns();

        createIndexes();

        // Data migrations (back-fills). Idempotent — the ledger makes sure each
        // one runs at most once, and every statement is safe to repeat.
        applyDataMigrations();
    }

    /**
     * The schema version this database is currently at.
     * Returns {@code 0} for a brand new (or pre-ledger) database.
     */
    public int getCurrentSchemaVersion() {
        try {
            return readCurrentSchemaVersion();
        } catch (SQLException e) {
            // This diagnostic method also supports a fresh database where the
            // ledger does not exist yet. Initialization uses the strict reader.
            LOGGER.fine("[Schema] Could not read the schema ledger: " + e.getMessage());
            return 0;
        }
    }

    private int readCurrentSchemaVersion() throws SQLException {
        try (java.sql.Statement stmt = connection.createStatement();
             java.sql.ResultSet rs = stmt.executeQuery("SELECT MAX(version) FROM controlbans_schema")) {
            if (rs.next()) {
                int version = rs.getInt(1);
                return rs.wasNull() ? 0 : version;
            }
        }
        return 0;
    }

    private void applyDataMigrations() throws SQLException {
        if (readCurrentSchemaVersion() >= CURRENT_SCHEMA_VERSION) {
            return;
        }
        // v2: the legacy `template` column already stored the escalation
        // preset id. Copy it into the structured offence_id column so old
        // punishments keep counting towards the escalation ladder.
        backfillOffenceIdFromTemplate();
        recordSchemaVersion(CURRENT_SCHEMA_VERSION, "offence taxonomy columns and distributed schedule claims");
    }

    private void backfillOffenceIdFromTemplate() throws SQLException {
        String[] tables = {
                "controlbans_bans", "controlbans_mutes", "controlbans_warnings",
                "controlbans_kicks", "controlbans_voicemutes"
        };
        for (String table : tables) {
            try (java.sql.Statement stmt = connection.createStatement()) {
                int updated = stmt.executeUpdate("UPDATE " + table
                        + " SET offence_id = template"
                        + " WHERE offence_id IS NULL AND template IS NOT NULL AND template <> ''");
                if (updated > 0) {
                    LOGGER.info("[Schema] Back-filled " + updated + " offence id(s) from the legacy template column in " + table + ".");
                }
            } catch (SQLException e) {
                LOGGER.log(java.util.logging.Level.WARNING, "[Schema] Required back-fill of " + table + " failed", e);
                throw e;
            }
        }
    }

    private void recordSchemaVersion(int version, String description) throws SQLException {
        try (java.sql.PreparedStatement stmt = connection.prepareStatement(
                "INSERT INTO controlbans_schema (version, description, applied_at) VALUES (?, ?, ?)")) {
            stmt.setInt(1, version);
            stmt.setString(2, description);
            stmt.setLong(3, System.currentTimeMillis());
            stmt.executeUpdate();
        } catch (SQLException e) {
            LOGGER.log(java.util.logging.Level.WARNING, "[Schema] Could not record required schema version " + version, e);
            throw e;
        }
    }

    private void ensureColumns() throws SQLException {
        ensureColumn("controlbans_bans", "name", columnDef("VARCHAR(32)", "VARCHAR(32)"));
        ensureColumn("controlbans_bans", "template", columnDef("VARCHAR(64)", "VARCHAR(64)"));
        ensureColumn("controlbans_bans", "server_origin", columnDef("VARCHAR(32)", "VARCHAR(32)"));
        ensureColumn("controlbans_bans", "ipban", columnDef("BOOLEAN DEFAULT FALSE", "BOOLEAN DEFAULT FALSE"));
        ensureColumn("controlbans_bans", "silent", columnDef("BOOLEAN DEFAULT FALSE", "BOOLEAN DEFAULT FALSE"));
        ensureColumn("controlbans_mutes", "name", columnDef("VARCHAR(32)", "VARCHAR(32)"));
        ensureColumn("controlbans_mutes", "template", columnDef("VARCHAR(64)", "VARCHAR(64)"));
        ensureColumn("controlbans_mutes", "server_origin", columnDef("VARCHAR(32)", "VARCHAR(32)"));
        ensureColumn("controlbans_mutes", "ipban", columnDef("BOOLEAN DEFAULT FALSE", "BOOLEAN DEFAULT FALSE"));
        ensureColumn("controlbans_mutes", "silent", columnDef("BOOLEAN DEFAULT FALSE", "BOOLEAN DEFAULT FALSE"));
        ensureColumn("controlbans_voicemutes", "silent", columnDef("BOOLEAN DEFAULT FALSE", "BOOLEAN DEFAULT FALSE"));
        ensureColumn("controlbans_warnings", "silent", columnDef("BOOLEAN DEFAULT FALSE", "BOOLEAN DEFAULT FALSE"));
        ensureColumn("controlbans_kicks", "silent", columnDef("BOOLEAN DEFAULT FALSE", "BOOLEAN DEFAULT FALSE"));
        ensureColumn("controlbans_reports", "category", columnDef("VARCHAR(64)", "VARCHAR(64)"));
        ensureColumn("controlbans_reports", "target_uuid", columnDef("VARCHAR(36)", "VARCHAR(36)"));
        ensureColumn("controlbans_appeals", "status", columnDef("VARCHAR(16) DEFAULT 'PENDING'", "VARCHAR(16) DEFAULT 'PENDING'"));
        ensureColumn("controlbans_scheduled", "target_uuid", columnDef("VARCHAR(36)", "VARCHAR(36)"));
        // v3 — leases are nullable so existing schedules remain unclaimed.
        ensureColumn("controlbans_scheduled", "claimed_by", columnDef("VARCHAR(64)", "VARCHAR(64)"));
        ensureColumn("controlbans_scheduled", "claim_until", columnDef("BIGINT", "BIGINT"));

        // v2 — the offence identity. Every punishment table gets the same three
        // columns so the union queries can project them without per-table
        // special-casing.
        for (String table : PUNISHMENT_TABLES) {
            ensureColumn(table, "template", columnDef("VARCHAR(128)", "VARCHAR(128)"));
            ensureColumn(table, "offence_id", columnDef("VARCHAR(64)", "VARCHAR(64)"));
            ensureColumn(table, "offence_category", columnDef("VARCHAR(32)", "VARCHAR(32)"));
            ensureColumn(table, "escalation_tier", columnDef("INTEGER DEFAULT 0", "INTEGER DEFAULT 0"));
        }
    }

    /** All tables that hold punishment rows. */
    private static final String[] PUNISHMENT_TABLES = {
            "controlbans_bans", "controlbans_mutes", "controlbans_warnings",
            "controlbans_kicks", "controlbans_voicemutes"
    };


    private String columnDef(String sqliteDef, String mysqlDef) {
        return ("mysql".equals(databaseType) || "mariadb".equals(databaseType)) ? mysqlDef : sqliteDef;
    }

    private void ensureColumn(String table, String column, String definition) throws SQLException {
        try {
            java.sql.DatabaseMetaData meta = connection.getMetaData();
            try (java.sql.ResultSet rs = meta.getColumns(null, null, table, column)) {
                if (rs.next()) return;
            }
            // Fallback case-insensitive scan for drivers with case quirks.
            try (java.sql.ResultSet rs = meta.getColumns(null, null, table, null)) {
                while (rs.next()) {
                    String found = rs.getString("COLUMN_NAME");
                    if (found != null && found.equalsIgnoreCase(column)) return;
                }
            }
            try (Statement stmt = connection.createStatement()) {
                stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
                LOGGER.info("[Schema] Added missing column " + table + "." + column);
            }
        } catch (SQLException e) {
            LOGGER.log(java.util.logging.Level.WARNING,
                    "[Schema] Required column " + table + "." + column + " could not be ensured", e);
            throw e;
        }
    }

    /**
     * The schema version ledger. One row per applied migration, so a database
     * can be inspected to find out which layout it is on and which migrations
     * have already run.
     */
    private void createSchemaLedgerTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_schema (
                        id INTEGER %s,
                        version INTEGER NOT NULL,
                        description VARCHAR(128),
                        applied_at BIGINT NOT NULL
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createScheduledPunishmentsTable() throws SQLException {    String sql = """
                CREATE TABLE IF NOT EXISTS controlbans_scheduled (
                    id INTEGER %s,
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
                    server_origin VARCHAR(32),
                    claimed_by VARCHAR(64),
                    claim_until BIGINT
                )
            """.formatted(getPrimaryKeyDefinition());

    try (Statement stmt = connection.createStatement()) {
        stmt.execute(sql);
    }

    boolean ifNotExists = "sqlite".equals(databaseType);
    String uniquePrefix = ifNotExists ? "CREATE UNIQUE INDEX IF NOT EXISTS " : "CREATE UNIQUE INDEX ";
    String prefix = ifNotExists ? "CREATE INDEX IF NOT EXISTS " : "CREATE INDEX ";

    try (Statement stmt = connection.createStatement()) {
        try { stmt.execute(uniquePrefix + "idx_scheduled_schedule_id ON controlbans_scheduled(schedule_id)"); } catch (SQLException e) { LOGGER.fine("Index not created: idx_scheduled_schedule_id ON controlbans_scheduled(schedule_id) — " + e.getMessage()); }
        try { stmt.execute(prefix + "idx_scheduled_execute_at ON controlbans_scheduled(execute_at)"); } catch (SQLException e) { LOGGER.fine("Index not created: idx_scheduled_execute_at ON controlbans_scheduled(execute_at) — " + e.getMessage()); }
    }
}

    private void createBansTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_bans (
                        id INTEGER %s,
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
                        template VARCHAR(128),
                        offence_id VARCHAR(64),
                        offence_category VARCHAR(32),
                        escalation_tier INTEGER DEFAULT 0,
                        server_scope VARCHAR(32),
                        server_origin VARCHAR(32),
                        silent BOOLEAN NOT NULL DEFAULT FALSE,
                        ipban BOOLEAN NOT NULL DEFAULT FALSE,
                        active BOOLEAN NOT NULL DEFAULT TRUE
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createVoiceMutesTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_voicemutes (
                        id INTEGER %s,
                        punishment_id VARCHAR(8),
                        uuid VARCHAR(36) NOT NULL,
                        reason VARCHAR(2048),
                        banned_by_uuid VARCHAR(36),
                        banned_by_name VARCHAR(32),
                        removed_by_uuid VARCHAR(36),
                        removed_by_name VARCHAR(32),
                        removed_by_date BIGINT,
                        time BIGINT NOT NULL,
                        until BIGINT NOT NULL,
                        template VARCHAR(128),
                        offence_id VARCHAR(64),
                        offence_category VARCHAR(32),
                        escalation_tier INTEGER DEFAULT 0,
                        server_origin VARCHAR(32),
                        silent BOOLEAN NOT NULL DEFAULT FALSE,
                        active BOOLEAN NOT NULL DEFAULT TRUE
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createMutesTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_mutes (
                        id INTEGER %s,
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
                        template VARCHAR(128),
                        offence_id VARCHAR(64),
                        offence_category VARCHAR(32),
                        escalation_tier INTEGER DEFAULT 0,
                        server_scope VARCHAR(32),
                        server_origin VARCHAR(32),
                        silent BOOLEAN NOT NULL DEFAULT FALSE,
                        ipban BOOLEAN NOT NULL DEFAULT FALSE,
                        active BOOLEAN NOT NULL DEFAULT TRUE
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createWarningsTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_warnings (
                        id INTEGER %s,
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
                        template VARCHAR(128),
                        offence_id VARCHAR(64),
                        offence_category VARCHAR(32),
                        escalation_tier INTEGER DEFAULT 0,
                        server_scope VARCHAR(32),
                        server_origin VARCHAR(32),
                        silent BOOLEAN NOT NULL DEFAULT FALSE,
                        ipban BOOLEAN NOT NULL DEFAULT FALSE,
                        active BOOLEAN NOT NULL DEFAULT TRUE,
                        warned BOOLEAN NOT NULL DEFAULT FALSE
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createKicksTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_kicks (
                        id INTEGER %s,
                        punishment_id VARCHAR(8),
                        uuid VARCHAR(36) NOT NULL,
                        ip VARCHAR(45),
                        reason VARCHAR(2048),
                        banned_by_uuid VARCHAR(36),
                        banned_by_name VARCHAR(32),
                        time BIGINT NOT NULL,
                        template VARCHAR(128),
                        offence_id VARCHAR(64),
                        offence_category VARCHAR(32),
                        escalation_tier INTEGER DEFAULT 0,
                        server_origin VARCHAR(32),
                        silent BOOLEAN NOT NULL DEFAULT FALSE
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createHistoryTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_history (
                        id INTEGER %s,
                        date BIGINT NOT NULL,
                        name VARCHAR(32),
                        uuid VARCHAR(36) NOT NULL,
                        ip VARCHAR(45)
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createConfigTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_config (
                        id INTEGER %s,
                        version INTEGER NOT NULL,
                        build VARCHAR(64),
                        date BIGINT NOT NULL
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }

        String insertSql;
        if ("mysql".equals(databaseType) || "mariadb".equals(databaseType)) {
            insertSql = "INSERT IGNORE INTO controlbans_config (version, build, date) VALUES (?, ?, ?)";
        } else {
            insertSql = "INSERT INTO controlbans_config (version, build, date) VALUES (?, ?, ?) ON CONFLICT DO NOTHING";
        }

        try (var stmt = connection.prepareStatement(insertSql)) {
            stmt.setInt(1, 1);
            stmt.setString(2, "ControlBans-6.4");
            stmt.setLong(3, System.currentTimeMillis());
            stmt.executeUpdate();
        }
    }

    private void createReportsTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_reports (
                        id VARCHAR(36) PRIMARY KEY,
                        reporter_uuid VARCHAR(36) NOT NULL,
                        reporter_name VARCHAR(32),
                        target_name VARCHAR(32) NOT NULL,
                        reason VARCHAR(2048),
                        category VARCHAR(64),
                        target_uuid VARCHAR(36),
                        time BIGINT NOT NULL,
                        status VARCHAR(32) NOT NULL DEFAULT 'PENDING'
                    )
                """;
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createNotesTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_notes (
                        id INTEGER %s,
                        uuid VARCHAR(36) NOT NULL,
                        staff_name VARCHAR(32),
                        note_text TEXT NOT NULL,
                        time BIGINT NOT NULL
                    )
                """.formatted(getPrimaryKeyDefinition());
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createAppealsTable() throws SQLException {
        String sql = """
                    CREATE TABLE IF NOT EXISTS controlbans_appeals (
                        id INTEGER %s,
                        punishment_id VARCHAR(8),
                        target_uuid VARCHAR(36) NOT NULL,
                        message TEXT NOT NULL,
                        status VARCHAR(16) DEFAULT 'PENDING',
                        created_at BIGINT NOT NULL
                    )
                """.formatted(getPrimaryKeyDefinition());

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void createIndexes() throws SQLException {
        boolean ifNotExists = "sqlite".equals(databaseType);
        String prefix = ifNotExists ? "CREATE INDEX IF NOT EXISTS " : "CREATE INDEX ";
        String uniquePrefix = ifNotExists ? "CREATE UNIQUE INDEX IF NOT EXISTS " : "CREATE UNIQUE INDEX ";

        String[] indexes = {
                uniquePrefix + "idx_bans_punishment_id ON controlbans_bans(punishment_id)",
                prefix + "idx_bans_uuid ON controlbans_bans(uuid)",
                prefix + "idx_bans_active ON controlbans_bans(active)",
                // Elite: index on until for janitor purge & active-ban expiry check (fixes full table scan)
                prefix + "idx_bans_until ON controlbans_bans(until)",
                prefix + "idx_bans_ip ON controlbans_bans(ip)",

                uniquePrefix + "idx_mutes_punishment_id ON controlbans_mutes(punishment_id)",
                prefix + "idx_mutes_uuid ON controlbans_mutes(uuid)",
                prefix + "idx_mutes_active ON controlbans_mutes(active)",
                prefix + "idx_mutes_until ON controlbans_mutes(until)",
                prefix + "idx_mutes_ip ON controlbans_mutes(ip)",

                uniquePrefix + "idx_warnings_punishment_id ON controlbans_warnings(punishment_id)",
                prefix + "idx_warnings_uuid ON controlbans_warnings(uuid)",
                prefix + "idx_warnings_until ON controlbans_warnings(until)",

                uniquePrefix + "idx_kicks_punishment_id ON controlbans_kicks(punishment_id)",
                prefix + "idx_kicks_uuid ON controlbans_kicks(uuid)",
                prefix + "idx_kicks_time ON controlbans_kicks(time)",

                prefix + "idx_history_uuid ON controlbans_history(uuid)",
                prefix + "idx_history_ip ON controlbans_history(ip)",
                prefix + "idx_history_name ON controlbans_history(name)",
                uniquePrefix + "idx_history_uuid_ip ON controlbans_history(uuid, ip)",

                prefix + "idx_appeals_target ON controlbans_appeals(target_uuid)",
                prefix + "idx_appeals_created ON controlbans_appeals(created_at)",

                uniquePrefix + "idx_voicemutes_punishment_id ON controlbans_voicemutes(punishment_id)",
                prefix + "idx_voicemutes_uuid ON controlbans_voicemutes(uuid)",
                prefix + "idx_voicemutes_active ON controlbans_voicemutes(active)",
                prefix + "idx_voicemutes_until ON controlbans_voicemutes(until)",

                prefix + "idx_reports_reporter ON controlbans_reports(reporter_uuid)",
                prefix + "idx_reports_target ON controlbans_reports(target_name)",
                prefix + "idx_reports_status_time ON controlbans_reports(status, time)",
                prefix + "idx_notes_uuid ON controlbans_notes(uuid)"
        };

        try (Statement stmt = connection.createStatement()) {
            for (String index : indexes) {
                try {
                    stmt.execute(index);
                } catch (SQLException e) {
                    // Failures are usually "index already exists" on MySQL (no IF NOT EXISTS) — not fatal
                    LOGGER.fine("Index statement skipped/failed: " + index + " — " + e.getMessage());
                }
            }
        }

        // v2: composite index for the escalation look-up ("how often did this
        // player commit THIS offence"). One per punishment table because the
        // count query fans out over all five.
        for (String table : PUNISHMENT_TABLES) {
            String index = prefix + "idx_" + table.replace("controlbans_", "") + "_uuid_offence ON " + table + "(uuid, offence_id)";
            try (Statement stmt = connection.createStatement()) {
                stmt.execute(index);
            } catch (SQLException e) {
                LOGGER.fine("Index statement skipped/failed: " + index + " — " + e.getMessage());
            }
        }
    }

    private String getPrimaryKeyDefinition() {
        return switch (databaseType) {
            case "mysql", "mariadb" -> "PRIMARY KEY AUTO_INCREMENT";
            case "sqlite" -> "PRIMARY KEY AUTOINCREMENT";
            default -> "PRIMARY KEY AUTO_INCREMENT";
        };
    }
}