package ret.tawny.controlbans.services;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * "Skin ban" enforcement: while a player is skin-banned their skin textures property is
 * stripped from their in-memory GameProfile every time it is (re)sent to clients
 * (join, respawn, world change), so everyone — and the player themselves — sees the
 * default Minecraft skin.
 * <p>
 * Nothing is ever permanently written to the player's profile: on re-login the server
 * builds a fresh profile from Mojang's session servers, so {@code /unbanskin} simply
 * stops the stripping (and restores the real skin immediately for online players by
 * re-fetching it asynchronously).
 * <p>
 * Implemented purely with Paper API ({@link Player#setPlayerProfile}) — no PacketEvents,
 * no NMS.
 */
public class SkinBanService {

    private static final String FILE_NAME = "skinbans.yml";
    private static final String LIST_KEY = "banned";

    private final ControlBansPlugin plugin;
    private final SchedulerAdapter scheduler;
    private final Set<UUID> skinBanned = ConcurrentHashMap.newKeySet();
    private final File dataFile;
    private final AtomicLong persistVersion = new AtomicLong();
    private final Object persistFileLock = new Object();
    private CompletableFuture<Void> lastPersist = CompletableFuture.completedFuture(null);

    public SkinBanService(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.scheduler = plugin.getSchedulerAdapter();
        this.dataFile = new File(plugin.getDataFolder(), FILE_NAME);
        load();
    }

    public boolean isSkinBanned(UUID uuid) {
        return uuid != null && skinBanned.contains(uuid);
    }

    public void banSkin(UUID uuid) {
        if (uuid == null) return;
        if (skinBanned.add(uuid)) {
            saveAsync();
        }
        applyDefaultSkin(uuid);
    }

    public void unbanSkin(UUID uuid) {
        if (uuid == null) return;
        if (skinBanned.remove(uuid)) {
            saveAsync();
        }
        restoreSkin(uuid);
    }

    /**
     * Temporary compatibility path for callers that already have a live player.
     * Only the immutable UUID crosses the scheduling boundary.
     */
    public void applyDefaultSkin(Player player) {
        if (player == null) return;
        applyDefaultSkin(player.getUniqueId());
    }

    /**
     * Removes the "textures" property from the target's live profile. Paper
     * re-registers the target to clients that can already see them, so the
     * default skin renders immediately. Profile access is confined to the
     * target's entity region.
     */
    public void applyDefaultSkin(UUID playerId) {
        if (playerId == null) return;
        scheduler.runTaskForPlayer(playerId, (Player player) -> {
            try {
                PlayerProfile profile = player.getPlayerProfile();
                boolean hasTextures = false;
                for (ProfileProperty property : profile.getProperties()) {
                    if ("textures".equals(property.getName())) {
                        hasTextures = true;
                        break;
                    }
                }
                if (!hasTextures) {
                    // Already stripped — nothing to do this tick.
                    return;
                }
                profile.removeProperty("textures");
                // setPlayerProfile re-registers the target to every client that
                // can already see them. Avoid cross-region hide/show calls:
                // they mutate a relationship between two player entities and
                // cannot be made region-safe by scheduling only the viewer.
                player.setPlayerProfile(profile);
            } catch (Throwable throwable) {
                plugin.getLogger().log(Level.WARNING,
                        "Failed to strip skin for " + playerId, throwable);
            }
        });
    }

    /**
     * Temporary compatibility path for callers that already have a live player.
     * Only immutable identity is retained across the asynchronous profile fetch.
     */
    public void restoreSkin(Player player) {
        if (player == null) return;
        restoreSkin(player.getUniqueId());
    }

    /** Re-fetches and restores the target's real profile by immutable identity. */
    public void restoreSkin(UUID playerId) {
        if (playerId == null) return;
        scheduler.runTaskForPlayer(playerId, (Player player) ->
                restoreSkin(playerId, player.getName()));
    }

    private void restoreSkin(UUID playerId, String playerName) {
        scheduler.callSync(() -> Bukkit.createProfile(playerId,
                        playerName != null ? playerName : playerId.toString()))
                .thenCompose(profile -> {
                    CompletableFuture<PlayerProfile> completion = new CompletableFuture<>();
                    scheduler.runTaskAsynchronously(() -> {
                        try {
                            profile.complete();
                            completion.complete(profile);
                        } catch (Throwable throwable) {
                            plugin.getLogger().log(Level.FINE,
                                    "Could not refresh the skin profile for " + playerId, throwable);
                            completion.complete(null);
                        }
                    });
                    return completion;
                })
                .thenAccept(profile -> scheduler.runTaskForPlayer(playerId, (Player player) -> {
                    if (profile != null) {
                        try {
                            player.setPlayerProfile(profile);
                        } catch (Throwable throwable) {
                            plugin.getLogger().log(Level.WARNING,
                                    "Failed to restore skin for " + playerId, throwable);
                        }
                    }
                }));
    }

    private void load() {
        try {
            if (!dataFile.exists()) return;
            YamlConfiguration config = YamlConfiguration.loadConfiguration(dataFile);
            for (String raw : config.getStringList(LIST_KEY)) {
                try {
                    skinBanned.add(UUID.fromString(raw));
                } catch (IllegalArgumentException ignored) {
                }
            }
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.WARNING, "Failed to load skin bans", throwable);
        }
    }

    private void saveAsync() {
        List<String> snapshot = new ArrayList<>();
        for (UUID uuid : skinBanned) {
            snapshot.add(uuid.toString());
        }
        snapshot.sort(String::compareTo);
        long version = persistVersion.incrementAndGet();

        synchronized (persistFileLock) {
            lastPersist = lastPersist.handle((ignored, error) -> null)
                    .thenCompose(ignored -> scheduler.supplyAsync(() -> {
                        if (version != persistVersion.get()) return null;
                        try {
                            YamlConfiguration config = new YamlConfiguration();
                            config.set(LIST_KEY, snapshot);
                            config.save(dataFile);
                        } catch (IOException exception) {
                            plugin.getLogger().log(Level.WARNING, "Failed to save skin bans", exception);
                        }
                        return null;
                    }));
        }
    }

    /** Completes after all currently queued skin-ban state has been written. */
    public CompletableFuture<Void> flush() {
        synchronized (persistFileLock) {
            return lastPersist;
        }
    }
}
