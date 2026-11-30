package ret.tawny.controlbans.services;

import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import ret.tawny.controlbans.ControlBansPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class FreezeManager {

    private static final String DATA_FILE_NAME = "frozen-players.yml";

    private final ControlBansPlugin plugin;
    private final Set<UUID> frozenPlayers = ConcurrentHashMap.newKeySet();
    private final File dataFile;
    private final AtomicLong persistVersion = new AtomicLong();
    private final Object persistFileLock = new Object();
    private CompletableFuture<Void> lastPersist = CompletableFuture.completedFuture(null);

    public FreezeManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), DATA_FILE_NAME);
        loadFrozenPlayers();
    }

    /**
     * Restores the frozen state from disk. Freezes used to be lost on every
     * restart, which meant a frozen player could simply reconnect and log out
     * again to dodge the auto-ban.
     */
    private void loadFrozenPlayers() {
        if (!dataFile.exists()) return;
        try {
            YamlConfiguration config = YamlConfiguration.loadConfiguration(dataFile);
            for (String raw : config.getStringList("frozen")) {
                try {
                    frozenPlayers.add(UUID.fromString(raw.trim()));
                } catch (IllegalArgumentException ignored) {
                    // Skip malformed entries instead of failing the whole load.
                }
            }
            if (!frozenPlayers.isEmpty()) {
                plugin.getLogger().info("[Freeze] Restored " + frozenPlayers.size() + " frozen player(s) from disk.");
            }
        } catch (Exception e) {
            plugin.getLogger().warning("[Freeze] Failed to load frozen players: " + e.getMessage());
        }
    }

    /**
     * Writes the frozen set to disk without blocking a region tick thread.
     * A monotonically increasing version prevents an older asynchronous write
     * from overwriting a newer freeze state.
     */
    private void persist() {
        List<String> ids = new ArrayList<>(frozenPlayers.size());
        for (UUID uuid : frozenPlayers) ids.add(uuid.toString());
        ids.sort(String::compareTo);
        long version = persistVersion.incrementAndGet();

        synchronized (persistFileLock) {
            lastPersist = lastPersist.handle((ignored, error) -> null)
                    .thenCompose(ignored -> plugin.getSchedulerAdapter().supplyAsync(() -> {
                        if (version != persistVersion.get()) return null;

                        YamlConfiguration config = new YamlConfiguration();
                        config.set("frozen", ids);
                        try {
                            config.save(dataFile);
                        } catch (IOException | IllegalArgumentException e) {
                            plugin.getLogger().warning("[Freeze] Failed to persist frozen players: " + e.getMessage());
                        }
                        return null;
                    }));
        }
    }

    /** Completes after all currently queued freeze state has been written. */
    public CompletableFuture<Void> flush() {
        synchronized (persistFileLock) {
            return lastPersist;
        }
    }

    public boolean isFrozen(UUID uuid) {
        return frozenPlayers.contains(uuid);
    }

    public void setFrozen(UUID uuid, boolean frozen) {
        if (frozen) {
            frozenPlayers.add(uuid);
        } else {
            frozenPlayers.remove(uuid);
        }
        persist();

        if (frozen) {
            plugin.getSchedulerAdapter().runTaskForPlayer(uuid, player -> {
                player.sendMessage(plugin.getLocaleManager().getMessage("freeze.frozen-title"));
                String discord = plugin.getConfigManager().getFreezeDiscord();
                player.sendMessage(plugin.getLocaleManager().getMessage("freeze.frozen-discord",
                        net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("discord", discord)));
                player.sendMessage(plugin.getLocaleManager().getMessage("freeze.frozen-logout-warning"));
            });
        } else {
            plugin.getSchedulerAdapter().runTaskForPlayer(uuid, player ->
                    player.sendMessage(plugin.getLocaleManager().getMessage("freeze.unfrozen")));
        }
    }

    /**
     * Clears the in-memory frozen set. Deliberately does NOT touch the file
     * so that the state survives a plugin disable/enable cycle.
     */
    public void clearAll() {
        frozenPlayers.clear();
    }

    public void toggleFreeze(UUID uuid) {
        setFrozen(uuid, !isFrozen(uuid));
    }
}
