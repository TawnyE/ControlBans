package ret.tawny.controlbans.commands.gui;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.profile.PlayerProfile;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.services.PlayerResolver;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Folia-safe helpers for reading player state and scheduling GUI work.
 *
 * <p>Online entity state (name, world, ping, permissions and profile) is read
 * on the entity's own region. Offline profile/name metadata is read on the
 * global region. The returned values are immutable snapshots, so no live
 * Bukkit player object has to survive a database or scheduling boundary.</p>
 */
public final class GuiContext {

    private GuiContext() {
    }

    /** A target identity and the profile captured for it, when requested. */
    public record CapturedTarget(PlayerResolver.TargetSnapshot target, PlayerProfile profile) {
    }

    /** Immutable state captured from an online player on that player's region. */
    public record OnlinePlayerSnapshot(
            UUID uuid,
            String name,
            String world,
            int ping,
            PlayerProfile profile,
            boolean staff,
            boolean punisher
    ) {
    }

    /**
     * Temporary compatibility path for callers that have not yet moved to an
     * immutable snapshot. The supplied Bukkit object is not retained by the
     * returned future.
     */
    @Deprecated
    public static CompletableFuture<PlayerResolver.TargetSnapshot> captureTarget(
            ControlBansPlugin plugin,
            OfflinePlayer target,
            String fallbackName
    ) {
        if (target == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Target is required"));
        }
        return captureTarget(plugin, target.getUniqueId(), fallbackName);
    }

    /**
     * Temporary compatibility path for callers that have not yet moved to an
     * immutable snapshot. The supplied Bukkit object is not retained by the
     * returned future.
     */
    @Deprecated
    public static CompletableFuture<CapturedTarget> captureTargetWithProfile(
            ControlBansPlugin plugin,
            OfflinePlayer target,
            String fallbackName
    ) {
        if (target == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Target is required"));
        }
        return captureTargetWithProfile(plugin, target.getUniqueId(), fallbackName);
    }

    /** Captures a target identity from an immutable UUID. */
    public static CompletableFuture<PlayerResolver.TargetSnapshot> captureTarget(
            ControlBansPlugin plugin,
            UUID uuid,
            String fallbackName
    ) {
        if (uuid == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Target UUID is required"));
        }
        return captureOnlineTarget(plugin, uuid, fallbackName, false)
                .thenCompose(captured -> captured.target() != null
                        ? CompletableFuture.completedFuture(captured.target())
                        : captureOfflineTargetSnapshot(plugin, uuid, fallbackName));
    }

    /** Captures a target identity and profile from an immutable UUID. */
    public static CompletableFuture<CapturedTarget> captureTargetWithProfile(
            ControlBansPlugin plugin,
            UUID uuid,
            String fallbackName
    ) {
        if (uuid == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Target UUID is required"));
        }
        return captureOnlineTarget(plugin, uuid, fallbackName, true)
                .thenCompose(captured -> captured.target() != null
                        ? CompletableFuture.completedFuture(captured)
                        : captureOfflineTarget(plugin, uuid, fallbackName, true));
    }

    /**
     * Captures a profile for a UUID. Online profiles are read in their entity
     * region; offline profiles are created on the global region.
     */
    public static CompletableFuture<PlayerProfile> captureProfile(
            ControlBansPlugin plugin,
            UUID uuid,
            String fallbackName
    ) {
        if (uuid == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Target UUID is required"));
        }
        return captureOnlineProfile(plugin, uuid)
                .thenCompose(profile -> profile != null
                        ? CompletableFuture.completedFuture(profile)
                        : captureOfflineProfile(plugin, uuid, fallbackName));
    }

    /** Captures a profile for a name when no UUID is available. */
    public static CompletableFuture<PlayerProfile> captureProfileByName(
            ControlBansPlugin plugin,
            String name
    ) {
        if (name == null || name.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Target name is required"));
        }
        return plugin.getSchedulerAdapter().callSync(() -> Bukkit.createPlayerProfile(name));
    }

    /**
     * Captures all online players. Every online player's state is read on that
     * player's own region before the list is returned.
     */
    public static CompletableFuture<List<OnlinePlayerSnapshot>> captureOnlinePlayers(
            ControlBansPlugin plugin
    ) {
        return plugin.getSchedulerAdapter()
                .callSync(() -> Bukkit.getOnlinePlayers().stream().map(Player::getUniqueId).toList())
                .thenCompose(playerIds -> {
                    List<CompletableFuture<OnlinePlayerSnapshot>> captures = new ArrayList<>();
                    for (UUID playerId : playerIds) {
                        captures.add(captureOnlinePlayer(plugin, playerId));
                    }

                    CompletableFuture<?>[] all = captures.toArray(new CompletableFuture<?>[0]);
                    return CompletableFuture.allOf(all).thenApply(ignored -> {
                        List<OnlinePlayerSnapshot> result = new ArrayList<>();
                        for (CompletableFuture<OnlinePlayerSnapshot> capture : captures) {
                            OnlinePlayerSnapshot snapshot = capture.join();
                            if (snapshot != null) {
                                result.add(snapshot);
                            }
                        }
                        return result;
                    });
                });
    }

    /**
     * Captures an online player's location in that player's entity region.
     * The returned location is a detached snapshot suitable for a later staff
     * teleport.
     */
    public static CompletableFuture<Location> captureLocation(
            ControlBansPlugin plugin,
            UUID playerId
    ) {
        if (playerId == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player UUID is required"));
        }

        CompletableFuture<Location> result = new CompletableFuture<>();
        plugin.getSchedulerAdapter().runTaskForPlayer(playerId, (Player player) -> {
            try {
                result.complete(player.getLocation().clone());
            } catch (Throwable throwable) {
                result.completeExceptionally(throwable);
            }
        }).whenComplete((ignored, throwable) -> {
            if (!result.isDone()) {
                result.completeExceptionally(throwable != null
                        ? throwable
                        : new IllegalStateException("Player is not online"));
            }
        });
        return result;
    }

    /**
     * Schedules work on the region of a player identified only by UUID.
     * Database callbacks should use this instead of retaining a Player.
     */
    public static CompletableFuture<Void> runForPlayer(
            ControlBansPlugin plugin,
            UUID playerId,
            Runnable task
    ) {
        if (playerId == null || task == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player UUID and task are required"));
        }
        return plugin.getSchedulerAdapter().runTaskForPlayer(playerId, task);
    }

    private static CompletableFuture<OnlinePlayerSnapshot> captureOnlinePlayer(
            ControlBansPlugin plugin,
            UUID playerId
    ) {
        CompletableFuture<OnlinePlayerSnapshot> result = new CompletableFuture<>();
        plugin.getSchedulerAdapter().runTaskForPlayer(playerId, (Player player) -> {
            try {
                result.complete(captureOnlinePlayer(player));
            } catch (Throwable throwable) {
                result.completeExceptionally(throwable);
            }
        }).whenComplete((ignored, throwable) -> {
            if (!result.isDone()) {
                result.complete(null);
            }
        });
        return result;
    }

    private static OnlinePlayerSnapshot captureOnlinePlayer(Player player) {
        String name = player.getName();
        String world = player.getWorld() == null || player.getWorld().getName() == null
                ? "Unknown"
                : player.getWorld().getName();
        int ping;
        try {
            ping = player.getPing();
        } catch (Throwable ignored) {
            ping = 0;
        }

        PlayerProfile profile = null;
        try {
            profile = player.getPlayerProfile().clone();
        } catch (Throwable ignored) {
        }

        return new OnlinePlayerSnapshot(
                player.getUniqueId(),
                name,
                world,
                ping,
                profile,
                player.hasPermission("controlbans.staff"),
                player.hasPermission("controlbans.punish")
        );
    }

    private static CompletableFuture<CapturedTarget> captureOnlineTarget(
            ControlBansPlugin plugin,
            UUID uuid,
            String fallbackName,
            boolean withProfile
    ) {
        CompletableFuture<CapturedTarget> result = new CompletableFuture<>();
        plugin.getSchedulerAdapter().runTaskForPlayer(uuid, (Player player) -> {
            try {
                String name = player.getName() != null ? player.getName() : fallbackName;
                PlayerProfile profile = null;
                if (withProfile) {
                    try {
                        profile = player.getPlayerProfile().clone();
                    } catch (Throwable ignored) {
                    }
                }
                result.complete(new CapturedTarget(
                        new PlayerResolver.TargetSnapshot(player.getUniqueId(), name), profile));
            } catch (Throwable throwable) {
                result.completeExceptionally(throwable);
            }
        }).whenComplete((ignored, throwable) -> {
            if (!result.isDone()) {
                result.complete(new CapturedTarget(null, null));
            }
        });
        return result;
    }

    private static CompletableFuture<PlayerResolver.TargetSnapshot> captureOfflineTargetSnapshot(
            ControlBansPlugin plugin,
            UUID uuid,
            String fallbackName
    ) {
        return plugin.getSchedulerAdapter().callSync(() -> {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
            String name = offline.getName();
            return new PlayerResolver.TargetSnapshot(uuid, name != null ? name : fallbackName);
        });
    }

    private static CompletableFuture<CapturedTarget> captureOfflineTarget(
            ControlBansPlugin plugin,
            UUID uuid,
            String fallbackName,
            boolean withProfile
    ) {
        return plugin.getSchedulerAdapter().callSync(() -> {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
            String name = offline.getName();
            if (name == null) {
                name = fallbackName;
            }
            PlayerProfile profile = null;
            if (withProfile) {
                try {
                    profile = Bukkit.createPlayerProfile(uuid, name != null ? name : uuid.toString());
                } catch (Throwable ignored) {
                }
            }
            return new CapturedTarget(new PlayerResolver.TargetSnapshot(uuid, name), profile);
        });
    }

    private static CompletableFuture<PlayerProfile> captureOnlineProfile(
            ControlBansPlugin plugin,
            UUID uuid
    ) {
        CompletableFuture<PlayerProfile> result = new CompletableFuture<>();
        plugin.getSchedulerAdapter().runTaskForPlayer(uuid, (Player player) -> {
            try {
                PlayerProfile profile;
                try {
                    profile = player.getPlayerProfile().clone();
                } catch (Throwable ignored) {
                    // PlayerProfile.clone() does not exist on 1.21.6 — fall
                    // back to a fresh profile like the offline path does.
                    profile = null;
                }
                result.complete(profile);
            } catch (Throwable throwable) {
                result.completeExceptionally(throwable);
            }
        }).whenComplete((ignored, throwable) -> {
            if (!result.isDone()) {
                result.complete(null);
            }
        });
        return result;
    }

    private static CompletableFuture<PlayerProfile> captureOfflineProfile(
            ControlBansPlugin plugin,
            UUID uuid,
            String fallbackName
    ) {
        return plugin.getSchedulerAdapter().callSync(() -> {
            String name = fallbackName;
            if (name == null || name.isBlank()) {
                OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
                name = offline.getName();
            }
            return Bukkit.createPlayerProfile(uuid, name != null ? name : uuid.toString());
        });
    }
}
