package ret.tawny.controlbans.storage.dao;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.model.ScheduledPunishment;
import ret.tawny.controlbans.storage.SchemaMigrator;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduledPunishmentClaimDaoTest {

    private final List<Connection> connections = new ArrayList<>();
    private Connection connection;
    private PunishmentDao dao;
    private String jdbcUrl;

    @BeforeEach
    void setUp() throws SQLException {
        jdbcUrl = "jdbc:sqlite:file:schedule-claims-" + UUID.randomUUID() + "?mode=memory&cache=shared";
        connection = openConnection();
        new SchemaMigrator(connection, "sqlite").createLiteBansCompatibleSchema();
        dao = new PunishmentDao();
    }

    @AfterEach
    void tearDown() throws SQLException {
        SQLException failure = null;
        for (int i = connections.size() - 1; i >= 0; i--) {
            try {
                connections.get(i).close();
            } catch (SQLException e) {
                failure = e;
            }
        }
        if (failure != null) throw failure;
    }

    private Connection openConnection() throws SQLException {
        Connection opened = DriverManager.getConnection(jdbcUrl);
        try (Statement stmt = opened.createStatement()) {
            stmt.execute("PRAGMA busy_timeout = 5000");
        }
        connections.add(opened);
        return opened;
    }

    private ScheduledPunishment schedule(String id, long executeAt) {
        return new ScheduledPunishment(
                id, ScheduledPunishment.ScheduledAction.BAN, PunishmentType.BAN,
                "Target", UUID.randomUUID().toString(), null, -1, "reason",
                UUID.randomUUID().toString(), "Staff", executeAt, 0, false, "global");
    }

    @Test
    void competingBackendsAtomicallyProduceExactlyOneClaimant() throws Exception {
        dao.insertScheduled(connection, schedule("SCHED-COMPETE", 1_000));
        Connection first = openConnection();
        Connection second = openConnection();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> firstClaim = executor.submit(() -> {
                ready.countDown();
                start.await();
                return claimWithLockRetry(first, "backend-a");
            });
            Future<Boolean> secondClaim = executor.submit(() -> {
                ready.countDown();
                start.await();
                return claimWithLockRetry(second, "backend-b");
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            boolean firstWon = firstClaim.get(10, TimeUnit.SECONDS);
            boolean secondWon = secondClaim.get(10, TimeUnit.SECONDS);
            assertTrue(firstWon ^ secondWon, "exactly one competing UPDATE may claim the row");

            try (Statement stmt = connection.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT claimed_by FROM controlbans_scheduled WHERE schedule_id = 'SCHED-COMPETE'")) {
                assertTrue(rs.next());
                assertEquals(firstWon ? "backend-a" : "backend-b", rs.getString(1));
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private boolean claimWithLockRetry(Connection claimant, String owner) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        SQLException lastLockFailure = null;
        while (System.nanoTime() < deadline) {
            try {
                return dao.claimScheduled(claimant, "SCHED-COMPETE", owner, 1_000, 2_000);
            } catch (SQLException e) {
                String message = e.getMessage();
                if (message == null || (!message.toLowerCase(java.util.Locale.ROOT).contains("lock")
                        && !message.toLowerCase(java.util.Locale.ROOT).contains("busy"))) {
                    throw e;
                }
                lastLockFailure = e;
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
        }
        throw lastLockFailure != null ? lastLockFailure : new SQLException("Timed out attempting claim");
    }

    @Test
    void expiredClaimCanBeReclaimedAndOnlyCurrentOwnerCanReleaseOrDelete() throws SQLException {
        dao.insertScheduled(connection, schedule("SCHED-LEASE", 1_000));

        assertTrue(dao.claimScheduled(connection, "SCHED-LEASE", "backend-a", 1_000, 2_000));
        assertFalse(dao.claimScheduled(connection, "SCHED-LEASE", "backend-b", 1_999, 3_000));
        assertTrue(dao.claimScheduled(connection, "SCHED-LEASE", "backend-b", 2_000, 3_000));

        assertFalse(dao.releaseScheduled(connection, "SCHED-LEASE", "backend-a", 5_000));
        assertFalse(dao.removeClaimedScheduled(connection, "SCHED-LEASE", "backend-a"));
        assertTrue(dao.releaseScheduled(connection, "SCHED-LEASE", "backend-b", 5_000));
        assertTrue(dao.getDueScheduled(connection, 4_999).isEmpty());
        assertEquals(1, dao.getDueScheduled(connection, 5_000).size());

        assertTrue(dao.claimScheduled(connection, "SCHED-LEASE", "backend-b", 5_000, 6_000));
        assertTrue(dao.removeClaimedScheduled(connection, "SCHED-LEASE", "backend-b"));
        assertTrue(dao.getScheduled(connection, "SCHED-LEASE").isEmpty());
    }
}
