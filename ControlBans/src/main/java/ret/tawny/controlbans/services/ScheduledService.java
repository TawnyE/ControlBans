package ret.tawny.controlbans.services;

import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.ScheduledPunishment;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.IdUtil;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import java.util.logging.Level;

public class ScheduledService {

    private final ControlBansPlugin plugin;
    private final StorageInterface storage;
    private final PunishmentService punishmentService;
    private final SchedulerAdapter scheduler;
    private final ConcurrentMap<String, ScheduledPunishment> pending = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, ScheduledPunishment> inFlight = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, ScheduledPunishment> completedClaims = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> nextAttemptAt = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> cleanupRetryAt = new ConcurrentHashMap<>();
    private final Set<String> deletionInProgress = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<String, Long> executionStartedAt = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> lastLeaseRenewal = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, CompletableFuture<?>> executionFutures = new ConcurrentHashMap<>();
    private final Set<String> executionTimeouts = ConcurrentHashMap.newKeySet();
    private final Set<String> cancelledSchedules = ConcurrentHashMap.newKeySet();
    private final String ownerId = UUID.randomUUID().toString();

    private static final long CHECK_INTERVAL_TICKS = 20L;
    private static final long CLAIM_LEASE_MS = 60_000L;
    private static final long CLAIM_RETRY_DELAY_MS = 5_000L;
    private static final long EXECUTION_RETRY_DELAY_MS = 30_000L;
    private static final long DELETE_RETRY_DELAY_MS = 5_000L;
    private static final long TARGET_BACKEND_GRACE_MS = 10_000L;
    private static final long LEASE_RENEWAL_INTERVAL_MS = 20_000L;
    private static final long EXECUTION_TIMEOUT_MS = 120_000L;

    public ScheduledService(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.storage = plugin.getStorage();
        this.punishmentService = plugin.getPunishmentService();
        this.scheduler = plugin.getSchedulerAdapter();
    }

    /**
     * Reloads storage without discarding claims that are executing or waiting
     * for their final owner-scoped delete. A failed query leaves every local
     * state untouched and completes the returned future exceptionally.
     */
    public CompletableFuture<Integer> loadScheduledPunishments() {
        CompletableFuture<Integer> result = this.<List<ScheduledPunishment>>callStorage(storage::getAllScheduledPunishments)
                .thenApply(list -> {
                    Map<String, ScheduledPunishment> loaded = new LinkedHashMap<>();
                    for (ScheduledPunishment scheduled : list) {
                        loaded.put(scheduled.scheduleId(), scheduled);
                    }

                    completedClaims.keySet().removeIf(id -> !loaded.containsKey(id));
                    pending.keySet().removeIf(id -> !loaded.containsKey(id)
                            && !inFlight.containsKey(id) && !completedClaims.containsKey(id));
                    nextAttemptAt.keySet().removeIf(id -> !loaded.containsKey(id) && !pending.containsKey(id));
                    cleanupRetryAt.keySet().removeIf(id -> !loaded.containsKey(id));

                    for (ScheduledPunishment scheduled : loaded.values()) {
                        String id = scheduled.scheduleId();
                        if (!inFlight.containsKey(id) && !completedClaims.containsKey(id)
                                && !cancelledSchedules.contains(id)) {
                            pending.put(id, scheduled);
                        }
                    }
                    if (!loaded.isEmpty()) {
                        plugin.getLogger().info("Loaded " + loaded.size() + " scheduled punishment(s).");
                    }
                    return loaded.size();
                });
        result.whenComplete((count, ex) -> {
            if (ex != null) {
                plugin.getLogger().log(Level.WARNING, "Could not load scheduled punishments", ex);
            }
        });
        return result;
    }

    public CompletableFuture<Void> schedulePunishment(ScheduledPunishment sp) {
        cancelledSchedules.remove(sp.scheduleId());
        return this.<Void>callStorage(() -> storage.saveScheduledPunishment(sp)).thenRun(() -> {
            if (!inFlight.containsKey(sp.scheduleId()) && !completedClaims.containsKey(sp.scheduleId())) {
                nextAttemptAt.remove(sp.scheduleId());
                pending.put(sp.scheduleId(), sp);
            }
        });
    }

    public CompletableFuture<Optional<ScheduledPunishment>> cancelScheduled(String scheduleId) {
        ScheduledPunishment local = getById(scheduleId).orElse(null);
        cancelledSchedules.add(scheduleId);
        clearLocal(scheduleId);

        CompletableFuture<Optional<ScheduledPunishment>> stored = local != null
                ? CompletableFuture.completedFuture(Optional.of(local))
                : callStorage(() -> storage.getScheduledPunishment(scheduleId));
        return stored.thenCompose(opt -> {
            if (opt.isEmpty()) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            return this.<Void>callStorage(() -> storage.removeScheduledPunishment(scheduleId))
                    .thenApply(v -> opt);
        });
    }

    public List<ScheduledPunishment> getPendingPunishments() {
        return pending.values().stream()
                .sorted(java.util.Comparator.comparingLong(ScheduledPunishment::executeAt))
                .toList();
    }

    public Optional<ScheduledPunishment> getById(String scheduleId) {
        ScheduledPunishment scheduled = pending.get(scheduleId);
        if (scheduled == null) scheduled = inFlight.get(scheduleId);
        if (scheduled == null) scheduled = completedClaims.get(scheduleId);
        return Optional.ofNullable(scheduled);
    }

    public void startChecker() {
        scheduler.runTaskTimer(() -> {
            long now = System.currentTimeMillis();
            for (ScheduledPunishment sp : List.copyOf(inFlight.values())) {
                if (completedClaims.containsKey(sp.scheduleId())) continue;
                long started = executionStartedAt.getOrDefault(sp.scheduleId(), now);
                if (now - started >= EXECUTION_TIMEOUT_MS) {
                    timeoutExecution(sp);
                } else if (now - lastLeaseRenewal.getOrDefault(sp.scheduleId(), 0L)
                        >= LEASE_RENEWAL_INTERVAL_MS) {
                    renewLease(sp);
                }
            }
            for (ScheduledPunishment sp : List.copyOf(pending.values())) {
                if (eligibleExecutionTime(sp) <= now
                        && nextAttemptAt.getOrDefault(sp.scheduleId(), 0L) <= now
                        && !completedClaims.containsKey(sp.scheduleId())) {
                    claimAndExecute(sp);
                }
            }
            for (ScheduledPunishment sp : List.copyOf(completedClaims.values())) {
                if (cleanupRetryAt.getOrDefault(sp.scheduleId(), 0L) <= now) {
                    deleteCompletedClaim(sp);
                }
            }
        }, 2L, CHECK_INTERVAL_TICKS);
    }

    /**
     * Gives the target's current backend first opportunity to execute so direct
     * notices and kicks do not depend on a proxy carrier being present here.
     * Offline targets are still executed after a short fallback grace period.
     */
    private long eligibleExecutionTime(ScheduledPunishment sp) {
        if (isTargetOnlineLocally(sp)) return sp.executeAt();
        try {
            return Math.addExact(sp.executeAt(), TARGET_BACKEND_GRACE_MS);
        } catch (ArithmeticException exception) {
            return Long.MAX_VALUE;
        }
    }

    private boolean isTargetOnlineLocally(ScheduledPunishment sp) {
        OnlinePlayerRegistry registry = plugin.getOnlinePlayerRegistry();
        if (registry == null) return false;
        if (sp.targetUuid() != null) {
            try {
                if (registry.uuids().contains(UUID.fromString(sp.targetUuid()))) return true;
            } catch (IllegalArgumentException ignored) {}
        }
        String targetName = sp.targetName();
        if (targetName == null) return false;
        for (String onlineName : registry.names()) {
            if (targetName.equalsIgnoreCase(onlineName)) return true;
        }
        return false;
    }

    private void renewLease(ScheduledPunishment sp) {
        String id = sp.scheduleId();
        long now = System.currentTimeMillis();
        lastLeaseRenewal.put(id, now);
        callStorage(() -> storage.claimScheduledPunishment(id, ownerId, now, now + CLAIM_LEASE_MS))
                .whenComplete((renewed, error) -> {
                    if (inFlight.get(id) != sp) return;
                    if (error != null || !Boolean.TRUE.equals(renewed)) {
                        plugin.getLogger().warning("Could not renew scheduled punishment lease " + id
                                + (error != null ? ": " + error.getMessage() : " because ownership changed"));
                    }
                });
    }

    private void timeoutExecution(ScheduledPunishment sp) {
        String id = sp.scheduleId();
        if (!executionTimeouts.add(id)) return;
        plugin.getLogger().warning("Scheduled punishment " + id + " exceeded its execution timeout; releasing it for retry");
        CompletableFuture<?> execution = executionFutures.get(id);
        if (execution != null && execution.cancel(true)) {
            // completeExecution observes the cancellation and releases the claim.
            return;
        }
        if (inFlight.get(id) == sp) {
            retryClaim(sp);
        }
    }

    private void claimAndExecute(ScheduledPunishment sp) {
        String id = sp.scheduleId();
        if (cancelledSchedules.contains(id)) {
            pending.remove(id);
            return;
        }
        if (inFlight.putIfAbsent(id, sp) != null) {
            return;
        }
        pending.remove(id, sp);
        long now = System.currentTimeMillis();
        callStorage(() -> storage.claimScheduledPunishment(id, ownerId, now, now + CLAIM_LEASE_MS))
                .whenComplete((claimed, ex) -> {
                    if (inFlight.get(id) != sp) {
                        return;
                    }
                    if (ex != null) {
                        plugin.getLogger().log(Level.WARNING, "Could not claim scheduled punishment " + id, ex);
                        returnToPending(sp, sp, now + CLAIM_RETRY_DELAY_MS);
                    } else if (!Boolean.TRUE.equals(claimed)) {
                        refreshUnclaimed(sp);
                    } else {
                        nextAttemptAt.remove(id);
                        executionStartedAt.put(id, System.currentTimeMillis());
                        lastLeaseRenewal.put(id, System.currentTimeMillis());
                        executeClaimed(sp);
                    }
                });
    }

    /** Refreshes a row lost to another owner, or forgets it if it was deleted. */
    private void refreshUnclaimed(ScheduledPunishment sp) {
        String id = sp.scheduleId();
        callStorage(() -> storage.getScheduledPunishment(id)).whenComplete((stored, ex) -> {
            if (inFlight.get(id) != sp) {
                return;
            }
            if (ex == null && (stored == null || stored.isEmpty())) {
                inFlight.remove(id, sp);
                pending.remove(id);
                nextAttemptAt.remove(id);
                return;
            }
            ScheduledPunishment latest = ex == null ? stored.get() : sp;
            if (ex != null) {
                plugin.getLogger().log(Level.WARNING, "Could not refresh scheduled punishment " + id, ex);
            }
            returnToPending(sp, latest, System.currentTimeMillis() + CLAIM_RETRY_DELAY_MS);
        });
    }

    private void returnToPending(ScheduledPunishment expected, ScheduledPunishment scheduled, long retryAt) {
        String id = expected.scheduleId();
        if (!inFlight.remove(id, expected)) {
            return;
        }
        if (cancelledSchedules.contains(id)) {
            pending.remove(id);
            nextAttemptAt.remove(id);
            return;
        }
        pending.put(id, scheduled);
        nextAttemptAt.put(id, retryAt);
    }

    private void executeClaimed(ScheduledPunishment sp) {
        UUID staffUuid = null;
        if (sp.staffUuid() != null) {
            try {
                staffUuid = UUID.fromString(sp.staffUuid());
            } catch (IllegalArgumentException e) {
                plugin.getLogger().log(Level.WARNING, "Scheduled punishment " + sp.scheduleId()
                        + " has corrupt staff_uuid '" + sp.staffUuid() + "' — executing without staff attribution.", e);
            }
        }
        String reason = sp.reason() != null ? sp.reason() : "";
        boolean silent = sp.silent();

        CompletableFuture<?> exec;
        try {
            exec = switch (sp.action()) {
                case BAN -> punishmentService.banPlayer(sp.targetName(), reason, staffUuid, sp.staffName(), silent, sp.type() == PunishmentType.IPBAN || sp.type() == PunishmentType.TEMPIPBAN);
                case TEMPBAN -> {
                    long dur = sp.durationSeconds();
                    if (dur <= 0) {
                        yield CompletableFuture.failedFuture(new IllegalArgumentException("Scheduled TEMPBAN requires duration > 0 (got " + dur + ")"));
                    }
                    yield punishmentService.tempBanPlayer(sp.targetName(), dur, reason, staffUuid, sp.staffName(), silent, false);
                }
                case MUTE -> punishmentService.mutePlayer(sp.targetName(), reason, staffUuid, sp.staffName(), silent);
                case TEMPMUTE -> {
                    long dur = sp.durationSeconds();
                    if (dur <= 0) {
                        yield CompletableFuture.failedFuture(new IllegalArgumentException("Scheduled TEMPMUTE requires duration > 0 (got " + dur + ")"));
                    }
                    yield punishmentService.tempMutePlayer(sp.targetName(), dur, reason, staffUuid, sp.staffName(), silent);
                }
                case KICK -> punishmentService.kickPlayer(sp.targetName(), reason, staffUuid, sp.staffName(), silent);
                case WARN -> punishmentService.warnPlayer(sp.targetName(), reason, staffUuid, sp.staffName(), silent);
                case VOICEMUTE -> punishmentService.voiceMutePlayer(sp.targetName(), reason, staffUuid, sp.staffName(), silent);
                case TEMPVOICEMUTE -> {
                    long dur = sp.durationSeconds();
                    if (dur <= 0) {
                        yield CompletableFuture.failedFuture(new IllegalArgumentException("Scheduled TEMPVOICEMUTE requires duration > 0 (got " + dur + ")"));
                    }
                    yield punishmentService.tempVoiceMutePlayer(sp.targetName(), dur, reason, staffUuid, sp.staffName(), silent);
                }
                case IPBAN -> punishmentService.ipBanPlayer(sp.targetName(), -1, reason, staffUuid, sp.staffName(), silent).thenApply(v -> null);
                case TEMPIPBAN -> {
                    long dur = sp.durationSeconds();
                    if (dur <= 0) {
                        yield CompletableFuture.failedFuture(new IllegalArgumentException("Scheduled TEMPIPBAN requires duration > 0 (got " + dur + ")"));
                    }
                    yield punishmentService.ipBanPlayer(sp.targetName(), dur, reason, staffUuid, sp.staffName(), silent).thenApply(v -> null);
                }
                case IPMUTE -> punishmentService.ipMutePlayer(sp.targetName(), -1, reason, staffUuid, sp.staffName(), silent).thenApply(v -> null);
                case TEMPIPMUTE -> {
                    long dur = sp.durationSeconds();
                    if (dur <= 0) {
                        yield CompletableFuture.failedFuture(new IllegalArgumentException("Scheduled TEMPIPMUTE requires duration > 0 (got " + dur + ")"));
                    }
                    yield punishmentService.ipMutePlayer(sp.targetName(), dur, reason, staffUuid, sp.staffName(), silent).thenApply(v -> null);
                }
            };
            Objects.requireNonNull(exec, "Punishment execution returned no future");
        } catch (Exception e) {
            completeExecution(sp, e);
            return;
        }

        executionFutures.put(sp.scheduleId(), exec);
        exec.whenComplete((v, ex) -> completeExecution(sp, ex));
    }

    private void completeExecution(ScheduledPunishment sp, Throwable ex) {
        String id = sp.scheduleId();
        if (inFlight.get(id) != sp) {
            return;
        }
        executionStartedAt.remove(id);
        lastLeaseRenewal.remove(id);
        executionFutures.remove(id);
        executionTimeouts.remove(id);
        if (ex != null) {
            plugin.getLogger().log(Level.WARNING, "Scheduled punishment " + id + " for " + sp.targetName() + " failed", ex);
            if (!isPermanentFailure(ex)) {
                retryClaim(sp);
                return;
            }
        }

        // Mark completion before removing the in-flight marker so a concurrent
        // reload can never make this row executable again.
        completedClaims.put(id, sp);
        if (!inFlight.remove(id, sp)) {
            completedClaims.remove(id, sp);
            return;
        }
        pending.remove(id);
        nextAttemptAt.remove(id);
        deleteCompletedClaim(sp);
    }

    private void retryClaim(ScheduledPunishment sp) {
        long retryAt = System.currentTimeMillis() + EXECUTION_RETRY_DELAY_MS;
        ScheduledPunishment retry = withExecuteAt(sp, retryAt);
        callStorage(() -> storage.releaseScheduledPunishment(sp.scheduleId(), ownerId, retryAt))
                .whenComplete((released, ex) -> {
                    if (inFlight.get(sp.scheduleId()) != sp) {
                        return;
                    }
                    if (ex != null) {
                        plugin.getLogger().log(Level.WARNING,
                                "Could not release scheduled punishment " + sp.scheduleId() + " for retry", ex);
                        // A same-owner claim can renew the lease after the local
                        // backoff even when the release outcome is unknown.
                        returnToPending(sp, retry, retryAt);
                    } else if (Boolean.TRUE.equals(released)) {
                        returnToPending(sp, retry, retryAt);
                    } else {
                        refreshUnclaimed(sp);
                    }
                });
    }

    private void deleteCompletedClaim(ScheduledPunishment sp) {
        String id = sp.scheduleId();
        if (!completedClaims.containsKey(id) || !deletionInProgress.add(id)) {
            return;
        }
        callStorage(() -> storage.removeClaimedScheduledPunishment(id, ownerId))
                .whenComplete((deleted, ex) -> {
                    deletionInProgress.remove(id);
                    if (!completedClaims.containsKey(id)) {
                        return;
                    }
                    if (ex != null) {
                        cleanupRetryAt.put(id, System.currentTimeMillis() + DELETE_RETRY_DELAY_MS);
                        plugin.getLogger().log(Level.WARNING,
                                "Could not delete completed scheduled punishment " + id + "; will retry without re-executing it", ex);
                    } else if (Boolean.TRUE.equals(deleted)) {
                        completedClaims.remove(id);
                        cleanupRetryAt.remove(id);
                        pending.remove(id);
                    } else {
                        confirmCompletedDeletion(sp);
                    }
                });
    }

    private void confirmCompletedDeletion(ScheduledPunishment sp) {
        String id = sp.scheduleId();
        cleanupRetryAt.put(id, System.currentTimeMillis() + DELETE_RETRY_DELAY_MS);
        callStorage(() -> storage.getScheduledPunishment(id)).whenComplete((stored, ex) -> {
            if (!completedClaims.containsKey(id)) {
                return;
            }
            if (ex != null) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not confirm deletion of scheduled punishment " + id + "; will retry", ex);
            } else if (stored == null || stored.isEmpty()) {
                completedClaims.remove(id);
                cleanupRetryAt.remove(id);
            } else {
                plugin.getLogger().warning("Completed scheduled punishment " + id
                        + " is no longer owned by this backend or could not be deleted; retrying cleanup without re-execution");
            }
        });
    }

    private static boolean isPermanentFailure(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof IllegalArgumentException || t instanceof IllegalStateException) {
                // Player never existed, target already punished, no IP on record, etc. —
                // retrying would fail forever, so the row may be removed.
                return true;
            }
        }
        return false;
    }

    public CompletableFuture<Void> scheduleForAction(ScheduledPunishment.ScheduledAction action, PunishmentType type,
                                                       String targetName, String targetUuid, long durationSeconds,
                                                       String reason, UUID staffUuid, String staffName,
                                                       boolean silent, long executeAt) {
        String scheduleId = "SCHED-" + IdUtil.generatePunishmentId();
        String suuid = staffUuid != null ? staffUuid.toString() : null;
        ScheduledPunishment sp = new ScheduledPunishment(
                scheduleId, action, type, targetName, targetUuid, null, durationSeconds, reason,
                suuid, staffName, executeAt, System.currentTimeMillis(), silent, "global"
        );
        return schedulePunishment(sp);
    }

    /**
     * Cancels every known database row. Already-running actions cannot be
     * undone, but their callbacks cannot repopulate cleared local state.
     */
    public CompletableFuture<Integer> clearAllScheduled() {
        return this.<List<ScheduledPunishment>>callStorage(storage::getAllScheduledPunishments).thenCompose(stored -> {
            Map<String, ScheduledPunishment> all = new LinkedHashMap<>();
            for (ScheduledPunishment sp : stored) {
                all.put(sp.scheduleId(), sp);
            }
            for (ScheduledPunishment sp : pending.values()) {
                all.putIfAbsent(sp.scheduleId(), sp);
            }
            for (ScheduledPunishment sp : inFlight.values()) {
                all.putIfAbsent(sp.scheduleId(), sp);
            }
            for (ScheduledPunishment sp : completedClaims.values()) {
                all.putIfAbsent(sp.scheduleId(), sp);
            }
            cancelledSchedules.addAll(all.keySet());
            clearLocal();

            if (all.isEmpty()) {
                return CompletableFuture.completedFuture(0);
            }
            List<CompletableFuture<Void>> removals = new ArrayList<>();
            for (String scheduleId : all.keySet()) {
                removals.add(callStorage(() -> storage.removeScheduledPunishment(scheduleId)));
            }
            return CompletableFuture.allOf(removals.toArray(new CompletableFuture[0]))
                    .thenApply(v -> all.size());
        });
    }

    private void clearLocal(String scheduleId) {
        pending.remove(scheduleId);
        inFlight.remove(scheduleId);
        completedClaims.remove(scheduleId);
        nextAttemptAt.remove(scheduleId);
        cleanupRetryAt.remove(scheduleId);
        deletionInProgress.remove(scheduleId);
        executionStartedAt.remove(scheduleId);
        lastLeaseRenewal.remove(scheduleId);
        executionFutures.remove(scheduleId);
        executionTimeouts.remove(scheduleId);
    }

    private void clearLocal() {
        pending.clear();
        inFlight.clear();
        completedClaims.clear();
        nextAttemptAt.clear();
        cleanupRetryAt.clear();
        deletionInProgress.clear();
        executionStartedAt.clear();
        lastLeaseRenewal.clear();
        executionFutures.clear();
        executionTimeouts.clear();
    }

    private static ScheduledPunishment withExecuteAt(ScheduledPunishment sp, long executeAt) {
        return new ScheduledPunishment(
                sp.scheduleId(), sp.action(), sp.type(), sp.targetName(), sp.targetUuid(), sp.targetIp(),
                sp.durationSeconds(), sp.reason(), sp.staffUuid(), sp.staffName(), executeAt,
                sp.createdAt(), sp.silent(), sp.serverOrigin());
    }

    private <T> CompletableFuture<T> callStorage(Supplier<CompletableFuture<T>> operation) {
        try {
            return Objects.requireNonNull(operation.get(), "Storage operation returned no future");
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}
