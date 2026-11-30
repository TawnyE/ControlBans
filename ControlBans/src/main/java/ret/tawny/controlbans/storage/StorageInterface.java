package ret.tawny.controlbans.storage;

import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.ScheduledPunishment;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface StorageInterface {

    void initialize();
    void shutdown();

    CompletableFuture<Void> insertBan(Punishment punishment);
    CompletableFuture<Void> insertMute(Punishment punishment);
    CompletableFuture<Void> insertWarning(Punishment punishment);
    CompletableFuture<Void> insertKick(Punishment punishment);
    CompletableFuture<Void> insertVoiceMute(Punishment punishment);

    CompletableFuture<Optional<Punishment>> getActiveBan(UUID uuid);
    CompletableFuture<Optional<Punishment>> getActiveBanByName(String name);
    CompletableFuture<Optional<Punishment>> getActiveMute(UUID uuid);
    CompletableFuture<Optional<Punishment>> getActiveVoiceMute(UUID uuid);
    CompletableFuture<Optional<Punishment>> getActiveIpBan(String ip);
    CompletableFuture<Optional<Punishment>> getActiveIpBanById(String punishmentId);
    CompletableFuture<Optional<Punishment>> getActiveIpMute(String ip);
    CompletableFuture<Optional<Punishment>> getPunishmentById(String id);

    CompletableFuture<List<Punishment>> getActiveBans();
    CompletableFuture<List<Punishment>> getActiveMutes();
    CompletableFuture<List<Punishment>> getPunishmentHistory(UUID uuid, int limit);
    CompletableFuture<List<Punishment>> getRecentPunishments(int limit);
    CompletableFuture<List<Punishment>> getAllPunishments();

    /**
     * Counts how often the player committed an offence.
     *
     * <p>Drives the escalation ladder: the tier applied to an offence is the
     * number of previous occurrences of that offence (or of its category, when
     * cross-offence escalation is enabled).</p>
     *
     * @param uuid       the target player
     * @param offenceIds the offence ids to count
     * @param sinceMs    only punishments created at or after this timestamp count
     * @return the number of matching punishments
     */
    CompletableFuture<Integer> countOffences(UUID uuid, java.util.Collection<String> offenceIds, long sinceMs);

    CompletableFuture<Void> removeBan(UUID uuid, UUID removedBy, String removedByName);
    CompletableFuture<Void> removeMute(UUID uuid, UUID removedBy, String removedByName);
    CompletableFuture<Void> removeVoiceMute(UUID uuid, UUID removedBy, String removedByName);
    CompletableFuture<Void> removeIpBan(String ip, UUID removedBy, String removedByName);
    CompletableFuture<Void> removeIpMute(String ip, UUID removedBy, String removedByName);

    CompletableFuture<Void> recordHistory(UUID uuid, String name, String ip);
    CompletableFuture<Void> clearAllData();
    CompletableFuture<Void> clearPlayerData(UUID uuid);

    CompletableFuture<String> getLastIpForUuid(UUID uuid);
    CompletableFuture<String> getLastKnownName(UUID uuid);
    CompletableFuture<UUID> getUuidByName(String name);

    /** Case-insensitive variant of {@link #getUuidByName(String)}. */
    CompletableFuture<UUID> getUuidByNameIgnoreCase(String name);

    CompletableFuture<List<String>> getNamesStartingWith(String prefix);

    CompletableFuture<Set<String>> getIpsForUuid(UUID uuid);
    CompletableFuture<Set<UUID>> getUuidsOnIp(String ip);
    CompletableFuture<Integer> getUserCountOnIp(String ip);

    CompletableFuture<Void> addAppeal(String punishmentId, UUID uuid, String message, long timestamp);
    CompletableFuture<Long> getLastAppealTime(UUID uuid);
    CompletableFuture<Integer> getAppealCount(UUID uuid, long sinceTimestamp);
    CompletableFuture<Long> getOldestAppealTime(UUID uuid, long sinceTimestamp);
    CompletableFuture<List<ret.tawny.controlbans.services.AppealService.Appeal>> getAppeals();
    CompletableFuture<Boolean> updateAppealStatus(int appealId, String status);

    CompletableFuture<Void> insertReport(String id, UUID reporterUuid, String reporterName, String targetName, UUID targetUuid, String reason, String category, long timestamp, String status);
    CompletableFuture<List<ret.tawny.controlbans.services.ReportService.Report>> getReports();
    CompletableFuture<List<ret.tawny.controlbans.services.ReportService.Report>> getReportsByReporter(UUID reporterUuid);
    CompletableFuture<Optional<ret.tawny.controlbans.services.ReportService.Report>> getReport(String id);
    CompletableFuture<Boolean> deleteReport(String id);
    CompletableFuture<Boolean> updateReportStatus(String id, String status);

    CompletableFuture<Void> addNote(UUID targetUuid, String staffName, String noteText, long timestamp);
    CompletableFuture<Boolean> removeNote(UUID targetUuid, int index);
    CompletableFuture<List<ret.tawny.controlbans.services.NoteService.PlayerNote>> getNotes(UUID targetUuid);

    CompletableFuture<Void> importPunishment(Punishment punishment);

    CompletableFuture<Void> saveScheduledPunishment(ScheduledPunishment scheduled);
    CompletableFuture<Optional<ScheduledPunishment>> getScheduledPunishment(String scheduleId);
    CompletableFuture<List<ScheduledPunishment>> getAllScheduledPunishments();
    CompletableFuture<List<ScheduledPunishment>> getDueScheduledPunishments(long atOrBefore);

    /**
     * Atomically claims a due schedule if it is unclaimed, its lease has
     * expired, or it is already owned by {@code claimedBy}.
     */
    CompletableFuture<Boolean> claimScheduledPunishment(String scheduleId, String claimedBy,
                                                         long now, long claimUntil);

    /** Releases an owned claim and moves its next execution time to {@code retryAt}. */
    CompletableFuture<Boolean> releaseScheduledPunishment(String scheduleId, String claimedBy,
                                                           long retryAt);

    /** Deletes a schedule only while its row is still owned by {@code claimedBy}. */
    CompletableFuture<Boolean> removeClaimedScheduledPunishment(String scheduleId, String claimedBy);

    CompletableFuture<Void> removeScheduledPunishment(String scheduleId);
    CompletableFuture<Void> removeScheduledPunishmentsForTarget(UUID targetUuid);
}