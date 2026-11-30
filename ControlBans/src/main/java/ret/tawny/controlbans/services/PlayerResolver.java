package ret.tawny.controlbans.services;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.floodgate.api.player.FloodgatePlayer;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.IpUtil;
import ret.tawny.controlbans.util.SchedulerAdapter;
import ret.tawny.controlbans.util.UuidUtil;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class PlayerResolver {

    private final ControlBansPlugin plugin;
    private final StorageInterface storage;
    private final CacheService cacheService;
    private final SchedulerAdapter scheduler;

    // Short, bounded negative cache for unknown names. This prevents repeated
    // tab-complete/command spam from reaching both the database and Mojang.
    private final Cache<String, Boolean> missCache = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(60, TimeUnit.SECONDS)
            .build();

    private static final int LOOKUP_THREADS = 4;
    private static final int LOOKUP_QUEUE_CAPACITY = 64;
    private static final long LOOKUP_MIN_INTERVAL_MS = 250L;
    private static final long LOOKUP_TIMEOUT_SECONDS = 10L;

    private static final AtomicInteger LOOKUP_THREAD_COUNTER = new AtomicInteger();

    // A bounded daemon pool prevents username/command spam from creating an
    // unbounded number of threads. The queue is intentionally finite as well.
    private static final ExecutorService MOJANG_LOOKUP = new ThreadPoolExecutor(
            LOOKUP_THREADS,
            LOOKUP_THREADS,
            0L,
            TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(LOOKUP_QUEUE_CAPACITY),
            runnable -> {
                Thread thread = new Thread(runnable,
                        "ControlBans-MojangLookup-" + LOOKUP_THREAD_COUNTER.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    private static final Object RATE_LIMIT_LOCK = new Object();
    private static long nextLookupAtNanos;

    public static void shutdown() {
        MOJANG_LOOKUP.shutdownNow();
    }

    private static CompletableFuture<UUID> lookupMojangUuid(String playerName) {
        if (!UuidUtil.isValidUsername(playerName)) {
            return CompletableFuture.completedFuture(null);
        }

        try {
            return CompletableFuture.supplyAsync(() -> {
                awaitRateLimitSlot();
                return UuidUtil.lookupUuid(playerName);
            }, MOJANG_LOOKUP)
                    .orTimeout(LOOKUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .exceptionally(exception -> null);
        } catch (RejectedExecutionException exception) {
            // The bounded queue is full. Returning "unknown" is safer than
            // creating an unbounded fallback pool or blocking a server thread.
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Spaces Mojang requests out to reduce HTTP 429 responses under spam. */
    private static void awaitRateLimitSlot() {
        long waitNanos;
        synchronized (RATE_LIMIT_LOCK) {
            long now = System.nanoTime();
            waitNanos = Math.max(0L, nextLookupAtNanos - now);
            nextLookupAtNanos = Math.max(now, nextLookupAtNanos)
                    + TimeUnit.MILLISECONDS.toNanos(LOOKUP_MIN_INTERVAL_MS);
        }

        if (waitNanos <= 0L) return;
        try {
            TimeUnit.NANOSECONDS.sleep(waitNanos);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("Mojang lookup interrupted", exception);
        }
    }

    public PlayerResolver(ControlBansPlugin plugin, StorageInterface storage, CacheService cacheService) {
        this.plugin = plugin;
        this.storage = storage;
        this.cacheService = cacheService;
        this.scheduler = plugin.getSchedulerAdapter();
    }

    public CompletableFuture<UUID> getPlayerUuid(String playerName) {
        if (playerName == null || playerName.isBlank()) return CompletableFuture.completedFuture(null);

        UUID parsedUuid = UuidUtil.parseUuid(playerName);
        if (parsedUuid != null) {
            return CompletableFuture.completedFuture(parsedUuid);
        }

        String key = playerName.toLowerCase(Locale.ROOT);
        if (missCache.getIfPresent(key) != null) {
            return CompletableFuture.completedFuture(null);
        }

        return cacheService.getOrCache("uuid_" + key, () -> resolvePlayerUuid(playerName),
                plugin.getConfigManager().getPlayerLookupTTL()).whenComplete((uuid, exception) -> {
            if (exception == null && uuid == null) missCache.put(key, Boolean.TRUE);
            if (uuid != null) missCache.invalidate(key);
        });
    }

    private CompletableFuture<UUID> resolvePlayerUuid(String playerName) {
        return findOnlinePlayerUuid(playerName).thenCompose(onlineUuid -> {
            if (onlineUuid != null) return CompletableFuture.completedFuture(onlineUuid);
            return resolveStoredOrExternalUuid(playerName);
        });
    }

    private CompletableFuture<UUID> findOnlinePlayerUuid(String playerName) {
        return scheduler.callSync(() -> {
            Player player = Bukkit.getPlayerExact(playerName);
            return player != null ? player.getUniqueId() : null;
        });
    }

    private CompletableFuture<UUID> resolveStoredOrExternalUuid(String playerName) {
        String bedrockPrefix = plugin.getConfigManager().getBedrockPrefix();
        if (plugin.getConfigManager().isGeyserEnabled() && playerName.startsWith(bedrockPrefix)) {
            try {
                String rawGamertag = playerName.substring(bedrockPrefix.length());
                return FloodgateApi.getInstance().getUuidFor(rawGamertag)
                        .thenCompose(bedrockUuid -> {
                            if (bedrockUuid != null) {
                                try {
                                    FloodgatePlayer floodgatePlayer = FloodgateApi.getInstance().getPlayer(bedrockUuid);
                                    if (floodgatePlayer != null && floodgatePlayer.getLinkedPlayer() != null) {
                                        return CompletableFuture.completedFuture(floodgatePlayer.getLinkedPlayer().getJavaUniqueId());
                                    }
                                } catch (Exception ignored) {}
                                return CompletableFuture.completedFuture(bedrockUuid);
                            }
                            return resolveStoredOrMojangUuid(playerName);
                        })
                        .handle((result, exception) -> result != null ? result : null)
                        .thenCompose(result -> result != null
                                ? CompletableFuture.completedFuture(result)
                                : resolveStoredOrMojangUuid(playerName));
            } catch (Throwable ignored) {
                // Fall through to the normal Java-player lookup path.
            }
        }
        return resolveStoredOrMojangUuid(playerName);
    }

    private CompletableFuture<UUID> resolveStoredOrMojangUuid(String playerName) {
        // Name history is stored with the player's original casing, so the
        // lookup must be case-insensitive or a correctly targeted player can
        // be resolved to a different offline UUID.
        return storage.getUuidByNameIgnoreCase(playerName).thenCompose(uuid -> {
            if (uuid != null) return CompletableFuture.completedFuture(uuid);
            return fallbackUuidForUnknownPlayer(playerName);
        });
    }

    /**
     * Resolution for a name with no local record. On offline-mode servers the
     * Mojang API must never be trusted: a valid-looking name can belong to a
     * real Mojang account owned by a stranger, which would redirect the
     * punishment to the wrong identity while the actual player joins with an
     * offline UUID. On offline servers an unseen player will join with the
     * offline UUID, so that is the only correct guess.
     */
    private CompletableFuture<UUID> fallbackUuidForUnknownPlayer(String playerName) {
        // Server mode is global state and must not be read from a database
        // callback thread. Capture it on the global region first.
        return scheduler.callSync(Bukkit::getOnlineMode).thenCompose(onlineMode -> {
            if (onlineMode) {
                return lookupMojangUuid(playerName);
            }

            // Offline UUIDs are case-sensitive. Prefer the canonical spelling
            // in Bukkit's offline-player cache when it is known, otherwise use
            // the exact spelling supplied by the staff member.
            return scheduler.callSync(() -> {
                for (OfflinePlayer cachedPlayer : Bukkit.getOfflinePlayers()) {
                    String cachedName = cachedPlayer.getName();
                    if (cachedName != null && cachedName.equalsIgnoreCase(playerName)) {
                        return cachedPlayer.getUniqueId();
                    }
                }
                return null;
            }).thenCompose(cachedUuid -> {
                if (cachedUuid != null) return CompletableFuture.completedFuture(cachedUuid);
                return CompletableFuture.completedFuture(UuidUtil.offlineUuid(playerName));
            });
        });
    }

    /**
     * Whether the given name belongs to a player this server actually knows
     * about — either they are online right now or the plugin has a history
     * record for them. Used to reject typo'd targets (e.g. a stray reason
     * word) instead of creating a punishment for a player who never existed.
     */
    public CompletableFuture<Boolean> isKnownPlayer(String name) {
        if (name == null || name.isBlank()) return CompletableFuture.completedFuture(false);

        return scheduler.callSync(() -> Bukkit.getPlayerExact(name)).thenCompose(online -> {
            if (online != null) return CompletableFuture.completedFuture(true);

            UUID parsed = UuidUtil.parseUuid(name);
            if (parsed != null) {
                return storage.getLastKnownName(parsed).thenCompose(n -> {
                    if (n != null) return CompletableFuture.completedFuture(true);
                    return storage.getActiveBan(parsed).thenApply(Optional::isPresent);
                });
            }

            return storage.getUuidByNameIgnoreCase(name).thenApply(uuid -> uuid != null);
        });
    }

    /**
     * Resolves the current address of an online player in that player's own
     * Folia region. A missing or disconnected player resolves to {@code null}.
     */
    public CompletableFuture<String> getPlayerIp(UUID uuid) {
        if (uuid == null) return CompletableFuture.completedFuture(null);
        return scheduler.callSync(() -> Bukkit.getPlayer(uuid)).thenCompose(player -> {
            if (player == null) return CompletableFuture.completedFuture(null);
            return scheduler.callSyncForPlayer(player, () -> getPlayerIp(player))
                    .exceptionally(error -> null);
        });
    }

    /**
     * Reads a player's address. The caller must already be running in that
     * player's entity region.
     */
    public String getPlayerIp(Player player) {
        if (player == null || player.getAddress() == null || player.getAddress().getAddress() == null) {
            return null;
        }
        return IpUtil.normalizeIp(player.getAddress().getAddress().getHostAddress());
    }

    /** Immutable target metadata that is safe to retain across async boundaries. */
    public record TargetSnapshot(UUID uuid, String name) {
        public TargetSnapshot {
            name = name == null || name.isBlank() ? "Unknown" : name;
        }
    }

    /**
     * Resolves a target without retaining a live {@link Player} or
     * {@link OfflinePlayer} handle in the returned value.
     */
    public CompletableFuture<TargetSnapshot> getTargetSnapshot(String target) {
        if (target == null || target.isBlank()) return CompletableFuture.completedFuture(null);
        return getPlayerUuid(target).thenCompose(uuid -> {
            if (uuid == null) return CompletableFuture.completedFuture(null);
            return storage.getLastKnownName(uuid).thenCompose(storedName -> {
                if (storedName != null && !storedName.isBlank()) {
                    return CompletableFuture.completedFuture(new TargetSnapshot(uuid, storedName));
                }
                return scheduler.callSync(() -> Bukkit.getOfflinePlayer(uuid))
                        .thenApply(offline -> new TargetSnapshot(uuid, offline != null ? offline.getName() : null));
            });
        });
    }

    public static boolean isValidIpv4(String ip) {
        return IpUtil.isValidIpv4(ip);
    }

    public record ResolvedIpTarget(String ip, UUID targetUuid, String targetName) {}

    public CompletableFuture<ResolvedIpTarget> resolveIpTarget(String target) {
        if (target == null || target.isBlank()) return CompletableFuture.completedFuture(null);
        String directAddress = IpUtil.normalizeIpOrCidr(target);
        if (directAddress != null) {
            UUID syntheticUuid = UUID.nameUUIDFromBytes(directAddress.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return CompletableFuture.completedFuture(new ResolvedIpTarget(directAddress, syntheticUuid, directAddress));
        }

        return getPlayerUuid(target).thenCompose(uuid -> {
            if (uuid == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Player not found"));
            return storage.getLastIpForUuid(uuid).thenCompose(storedIp -> {
                String normalized = IpUtil.normalizeIp(storedIp);
                if (normalized == null) {
                    return CompletableFuture.failedFuture(new IllegalStateException("no-ip-on-record"));
                }
                return storage.getLastKnownName(uuid).thenApply(knownName -> {
                    String displayName = (knownName != null && !knownName.isBlank()) ? knownName : target;
                    return new ResolvedIpTarget(normalized, uuid, displayName);
                });
            });
        });
    }

    public CompletableFuture<String> getIpFromTarget(String target) {
        if (target == null) return CompletableFuture.completedFuture(null);
        String directAddress = IpUtil.normalizeIpOrCidr(target);
        if (directAddress != null) return CompletableFuture.completedFuture(directAddress);

        return getPlayerUuid(target).thenCompose(uuid -> {
            if (uuid == null) return CompletableFuture.completedFuture(null);
            return storage.getLastIpForUuid(uuid).thenCompose(storedIp -> {
                String normalized = IpUtil.normalizeIp(storedIp);
                if (normalized == null) {
                    return CompletableFuture.failedFuture(new IllegalStateException("no-ip-on-record"));
                }
                return CompletableFuture.completedFuture(normalized);
            });
        });
    }

    public boolean isIpPattern(String input) {
        return IpUtil.isIpOrCidr(input);
    }
}
