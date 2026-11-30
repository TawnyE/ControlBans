package ret.tawny.controlbans.services;

import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.IdUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public class AltService {

    private final ControlBansPlugin plugin;
    private final StorageInterface storage;
    private final CacheService cacheService;
    private static final String ALT_BYPASS_PERMISSION_DEFAULT = "controlbans.bypass.alts";

    public AltService(ControlBansPlugin plugin, StorageInterface storage, CacheService cacheService) {
        this.plugin = plugin;
        this.storage = storage;
        this.cacheService = cacheService;
    }

    private CompletableFuture<Boolean> isStealthBypassed(UUID targetUuid) {
        if (!plugin.getConfigManager().isStealthModeEnabled() || !plugin.getConfigManager().isStealthBypassAltDetection()) {
            return CompletableFuture.completedFuture(false);
        }
        return plugin.getSchedulerAdapter().callSync(() -> org.bukkit.Bukkit.getPlayer(targetUuid)).thenCompose(target -> {
            if (target == null) return CompletableFuture.completedFuture(false);
            return plugin.getSchedulerAdapter().callSyncForPlayer(target, () ->
                    target.isOnline() && target.hasPermission("controlbans.stealth"))
                    .exceptionally(error -> false);
        });
    }

    private boolean isInvalidOrLocalIp(String ip) {
        if (ip == null || ip.isEmpty() || ip.equals("0.0.0.0") || ip.equals("127.0.0.1") || ip.equals("localhost")) {
            return true;
        }
        return ip.startsWith("192.168.") || ip.startsWith("10.") || ip.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
    }

    private CompletableFuture<Boolean> resolveBypassStatus(String ip) {
        if (!plugin.getConfigManager().isAltBypassEnabled()) {
            return CompletableFuture.completedFuture(false);
        }
        String bypassPerm = plugin.getConfigManager().getAltBypassPermission();
        if (bypassPerm == null || bypassPerm.isBlank()) bypassPerm = ALT_BYPASS_PERMISSION_DEFAULT;
        final String perm = bypassPerm;
        return storage.getUuidsOnIp(ip).thenCompose(uuids -> {
            if (uuids.isEmpty()) {
                return CompletableFuture.completedFuture(false);
            }
            List<CompletableFuture<Boolean>> checks = new ArrayList<>();
            for (UUID uuid : uuids) {
                checks.add(plugin.getSchedulerAdapter().callSync(() -> org.bukkit.Bukkit.getPlayer(uuid))
                        .thenCompose(player -> {
                            if (player == null) return CompletableFuture.completedFuture(false);
                            return plugin.getSchedulerAdapter().callSyncForPlayer(player, () ->
                                    player.isOnline() && player.hasPermission(perm))
                                    .exceptionally(error -> false);
                        }));
            }
            return CompletableFuture.allOf(checks.toArray(new CompletableFuture[0]))
                    .thenApply(ignored -> checks.stream().anyMatch(CompletableFuture::join));
        });
    }

    public CompletableFuture<List<UUID>> findAltAccounts(UUID uuid) {
        return isStealthBypassed(uuid).thenCompose(bypassed -> {
            if (bypassed) {
                return CompletableFuture.completedFuture(new ArrayList<>());
            }
            if (!plugin.getConfigManager().isAltBypassEnabled()) {
                return findAltAccountsUnfiltered(uuid);
            }
            CompletableFuture<Set<String>> filteredIpsFuture = storage.getIpsForUuid(uuid).thenCompose(playerIps -> {
                if (playerIps == null || playerIps.isEmpty()) {
                    return CompletableFuture.completedFuture(Collections.emptySet());
                }
                List<CompletableFuture<String>> bypassChecks = new ArrayList<>();
                for (String ip : playerIps) {
                    if (isInvalidOrLocalIp(ip)) continue;
                    String ipCopy = ip;
                    bypassChecks.add(resolveBypassStatus(ip).thenApply(status -> status ? null : ipCopy));
                }
                return CompletableFuture.allOf(bypassChecks.toArray(new CompletableFuture[0])).thenApply(v -> {
                    Set<String> nonBypassedIps = new HashSet<>();
                    for (CompletableFuture<String> check : bypassChecks) {
                        String ip = check.join();
                        if (ip != null) nonBypassedIps.add(ip);
                    }
                    return nonBypassedIps;
                });
            });
            return filteredIpsFuture.thenCompose(nonBypassedIps -> {
                if (nonBypassedIps.isEmpty()) {
                    return CompletableFuture.completedFuture(new ArrayList<>());
                }
                return findAltAccountsForIps(uuid, nonBypassedIps);
            });
        });
    }

    private CompletableFuture<List<UUID>> findAltAccountsForIps(UUID uuid, Set<String> ips) {
        Set<UUID> alts = ConcurrentHashMap.newKeySet();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        int ipLimit = plugin.getConfigManager().getAltIpAccountLimit();

        for (String ip : ips) {
            CompletableFuture<Void> ipFuture = storage.getUserCountOnIp(ip).thenCompose(count -> {
                if (count > ipLimit) {
                    plugin.getLogger().log(Level.FINE, "Skipping shared IP " + ip + " (Count: " + count + ")");
                    return CompletableFuture.completedFuture(null);
                }
                return storage.getUuidsOnIp(ip).thenAccept(alts::addAll);
            });
            futures.add(ipFuture);
        }

        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .thenApply(v -> {
                    alts.remove(uuid);
                    return new ArrayList<>(alts);
                });
    }

    private CompletableFuture<List<UUID>> findAltAccountsUnfiltered(UUID uuid) {
        return isStealthBypassed(uuid).thenCompose(bypassed -> {
            if (bypassed) {
                return CompletableFuture.completedFuture(new ArrayList<>());
            }
            return cacheService.getOrCache("alts_" + uuid, () -> storage.getIpsForUuid(uuid).thenCompose(playerIps -> {
                if (playerIps == null || playerIps.isEmpty()) {
                    return CompletableFuture.completedFuture(new ArrayList<>());
                }

                Set<UUID> alts = ConcurrentHashMap.newKeySet();
                List<CompletableFuture<Void>> futures = new ArrayList<>();
                int ipLimit = plugin.getConfigManager().getAltIpAccountLimit();

                for (String ip : playerIps) {
                    if (isInvalidOrLocalIp(ip)) {
                        continue;
                    }

                    CompletableFuture<Void> ipFuture = storage.getUserCountOnIp(ip).thenCompose(count -> {
                        if (count > ipLimit) {
                            plugin.getLogger().log(Level.FINE, "Skipping shared IP " + ip + " (Count: " + count + ")");
                            return CompletableFuture.completedFuture(null);
                        }
                        return storage.getUuidsOnIp(ip).thenAccept(alts::addAll);
                    });
                    futures.add(ipFuture);
                }

                return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                        .thenApply(v -> {
                            alts.remove(uuid);
                            return new ArrayList<>(alts);
                        });
            }), 600L);
        });
    }

    public CompletableFuture<Set<String>> findSharedIps(UUID uuid) {
        return storage.getIpsForUuid(uuid).thenCompose(ipsRaw -> {
            if (ipsRaw == null) return CompletableFuture.completedFuture(new HashSet<>());
            Set<String> ips = ConcurrentHashMap.newKeySet();
            List<CompletableFuture<Void>> checks = new ArrayList<>();
            for (String ip : ipsRaw) {
                if (isInvalidOrLocalIp(ip)) continue;
                checks.add(resolveBypassStatus(ip).thenAccept(bypassed -> {
                    if (!bypassed) ips.add(ip);
                }));
            }
            return CompletableFuture.allOf(checks.toArray(new CompletableFuture[0])).thenApply(v -> ips);
        });
    }

    public void invalidateAltCache(UUID uuid) {
        cacheService.invalidate("alts_" + uuid);
    }

    public CompletableFuture<Void> punishAlts(Punishment originalPunishment) {
        if (!plugin.getConfigManager().isAltPunishEnabled()) {
            return CompletableFuture.completedFuture(null);
        }

        return isStealthBypassed(originalPunishment.getTargetUuid()).thenCompose(bypassed -> {
            if (bypassed) {
                if (plugin.getConfigManager().isStealthSuppressAltAlerts()) {
                    plugin.getLogger().info("[Alt] Skipping alt punishment for " + originalPunishment.getTargetName()
                            + " — target is in stealth mode.");
                }
                return CompletableFuture.completedFuture(null);
            }

            return findAltAccounts(originalPunishment.getTargetUuid())
                    .thenCompose(alts -> {
                        List<CompletableFuture<Void>> punishmentFutures = new ArrayList<>();
                        int maxPunishments = plugin.getConfigManager().getAltMaxPunishments();

                        int count = 0;
                        for (UUID altUuid : alts) {
                            if (count >= maxPunishments) break;
                            punishmentFutures.add(createAltPunishment(altUuid, originalPunishment));
                            count++;
                        }
                        return CompletableFuture.allOf(punishmentFutures.toArray(new CompletableFuture[0]));
                    });
        });
    }

    private CompletableFuture<Void> createAltPunishment(UUID altUuid, Punishment originalPunishment) {
        String altReason = "Alt account of " + originalPunishment.getTargetName();
        boolean isBanFamily = originalPunishment.getType().isBan();

        return storage.getLastKnownName(altUuid).thenCompose(altName -> {
            CompletableFuture<Boolean> checkExisting = isBanFamily
                    ? storage.getActiveBan(altUuid).thenApply(existing -> existing.isPresent() && !existing.get().isExpired())
                    : storage.getActiveMute(altUuid).thenApply(existing -> existing.isPresent() && !existing.get().isExpired());

            return checkExisting.thenCompose(hasActive -> {
                if (hasActive) {
                    return CompletableFuture.completedFuture(null);
                }

                String safeStaff = originalPunishment.getStaffName() != null ? originalPunishment.getStaffName() : "Console";
                if (safeStaff.length() > 26) safeStaff = safeStaff.substring(0, 26);

                PunishmentType targetType = originalPunishment.getType();
                if (isBanFamily) {
                    targetType = originalPunishment.isPermanent() ? PunishmentType.BAN : PunishmentType.TEMPBAN;
                } else if (originalPunishment.getType().isMute()) {
                    targetType = originalPunishment.isPermanent() ? PunishmentType.MUTE : PunishmentType.TEMPMUTE;
                }

                Punishment altPunishment = Punishment.builder()
                        .punishmentId(IdUtil.generatePunishmentId())
                        .type(targetType)
                        .targetUuid(altUuid)
                        .targetName(altName)
                        .reason(altReason)
                        .staffUuid(originalPunishment.getStaffUuid())
                        .staffName("[ALT] " + safeStaff)
                        .createdTime(System.currentTimeMillis())
                        .expiryTime(originalPunishment.getExpiryTime())
                        .serverOrigin(originalPunishment.getServerOrigin())
                        .silent(true)
                        .ipBan(false)
                        .active(true)
                        .build();

                CompletableFuture<Void> insertFuture = isBanFamily
                        ? storage.insertBan(altPunishment)
                        : storage.insertMute(altPunishment);

                return insertFuture.thenRun(() -> {
                    cacheService.invalidatePlayerPunishments(altUuid);
                    try {
                        plugin.getProxyService().sendInvalidateCacheMessage(altUuid);
                    } catch (Exception ignored) {}

                    if (isBanFamily) {
                        plugin.getSchedulerAdapter().runTaskForPlayer(altUuid, altPlayer -> {
                            if (!altPlayer.isOnline()) return;
                            net.kyori.adventure.text.Component kickMessage = plugin.getNotificationService()
                                    .formatKickScreen(altPunishment);
                            altPlayer.kick(kickMessage);
                        });
                    } else if (plugin.getPlayerChatListener() != null) {
                        plugin.getPlayerChatListener().cacheMuteState(altUuid, altPunishment);
                    }
                });
            });
        });
    }
}