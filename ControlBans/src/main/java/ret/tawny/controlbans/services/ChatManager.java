package ret.tawny.controlbans.services;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.ChatUtil;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class ChatManager implements Listener {

    private final ControlBansPlugin plugin;
    private volatile boolean locked = false;
    private volatile long slowmodeDelay = 0;
    private final Map<UUID, Long> lastMessageTime = new ConcurrentHashMap<>();
    private final Object persistLock = new Object();
    private CompletableFuture<Void> lastPersist = CompletableFuture.completedFuture(null);

    public ChatManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
        loadState();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastMessageTime.remove(event.getPlayer().getUniqueId());
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
        saveState();
    }

    public long getSlowmodeDelay() {
        return slowmodeDelay;
    }

    public void setSlowmodeDelay(long delaySeconds) {
        this.slowmodeDelay = delaySeconds;
        saveState();
    }

    /**
     * Applies the global chat lock and slowmode to an immutable chat-session
     * snapshot. Permission and address access must happen in the player's own
     * Folia region before this method is called.
     */
    public boolean canChat(UUID playerUuid, boolean bypassChat) {
        if (bypassChat)
            return true;

        if (locked) {
            plugin.getSchedulerAdapter().runTaskForPlayer(playerUuid,
                    (Player player) -> player.sendMessage(
                            ChatUtil.colorize("&cGlobal chat is currently locked.")));
            return false;
        }

        if (slowmodeDelay > 0) {
            long now = System.currentTimeMillis();
            long last = lastMessageTime.getOrDefault(playerUuid, 0L);
            long diff = (now - last) / 1000;

            if (diff < slowmodeDelay) {
                plugin.getSchedulerAdapter().runTaskForPlayer(playerUuid, (Player player) ->
                        player.sendMessage(ChatUtil.colorize(
                                "&cChat is in slowmode. Please wait " + (slowmodeDelay - diff) + "s.")));
                return false;
            }
            lastMessageTime.put(playerUuid, now);
        }

        return true;
    }

    private void loadState() {
        var config = plugin.getConfigManager();
        this.locked = config.getBoolean("chat-state.locked", false);
        this.slowmodeDelay = config.getLong("chat-state.slowmode-delay", 0);
    }

    public void reloadState() {
        loadState();
        lastMessageTime.clear();
    }

    private void saveState() {
        boolean lockedSnapshot = locked;
        long delaySnapshot = slowmodeDelay;
        synchronized (persistLock) {
            lastPersist = lastPersist.handle((ignored, error) -> null)
                    .thenCompose(ignored -> plugin.getConfigManager().updateValuesAsync(Map.of(
                            "chat-state.locked", lockedSnapshot,
                            "chat-state.slowmode-delay", delaySnapshot
                    )));
            lastPersist = lastPersist.exceptionally(error -> {
                plugin.getLogger().warning("Failed to persist chat state: " + error.getMessage());
                return null;
            });
        }
    }

    /** Completes after all currently queued chat state has been written. */
    public CompletableFuture<Void> flush() {
        synchronized (persistLock) {
            return lastPersist;
        }
    }
}
