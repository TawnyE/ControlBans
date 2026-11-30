package ret.tawny.controlbans.services;

import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

public class ProxyService {

    private final ControlBansPlugin plugin;
    private final SchedulerAdapter scheduler;
    private static final String CHANNEL = "controlbans:main";
    private static final int MAX_QUEUE_SIZE = 1024;

    private final Queue<QueuedMessage> queuedMessages = new ConcurrentLinkedQueue<>();

    public ProxyService(ControlBansPlugin plugin, SchedulerAdapter scheduler) {
        this.plugin = plugin;
        this.scheduler = scheduler;
    }

    public void sendKickPlayerMessage(String playerName, String kickMessage) {
        JsonObject json = new JsonObject();
        json.addProperty("action", "KICK_PLAYER");
        json.addProperty("playerName", playerName);
        json.addProperty("kickMessage", kickMessage);
        sendPluginMessage(json.toString());
    }

    public void sendBroadcastMessage(String message) {
        JsonObject json = new JsonObject();
        json.addProperty("action", "BROADCAST");
        json.addProperty("message", message);
        sendPluginMessage(json.toString());
    }

    public void sendPlayerMessage(UUID playerUuid, List<Component> lines) {
        if (playerUuid == null || lines == null || lines.isEmpty()) return;
        String message = LegacyComponentSerializer.legacySection()
                .serialize(Component.join(net.kyori.adventure.text.JoinConfiguration.newlines(), lines));
        JsonObject json = new JsonObject();
        json.addProperty("action", "PLAYER_MESSAGE");
        json.addProperty("playerUuid", playerUuid.toString());
        json.addProperty("message", message);
        sendPluginMessage(json.toString());
    }

    public void sendStaffAlertMessage(String message, String permission) {
        JsonObject json = new JsonObject();
        json.addProperty("action", "STAFF_ALERT");
        json.addProperty("message", message);
        json.addProperty("permission", permission);
        sendPluginMessage(json.toString());
    }

    public void sendInvalidateCacheMessage(UUID playerUuid) {
        if (playerUuid == null) return;

        JsonObject json = new JsonObject();
        json.addProperty("action", "INVALIDATE_CACHE");
        json.addProperty("playerUuid", playerUuid.toString());
        sendPluginMessage(json.toString());
    }

    public void sendInvalidateIpCacheMessage(String ip) {
        if (ip == null || ip.isBlank()) return;

        JsonObject json = new JsonObject();
        json.addProperty("action", "INVALIDATE_IP_CACHE");
        json.addProperty("ip", ip);
        sendPluginMessage(json.toString());
    }

    private void sendPluginMessage(String message) {
        scheduler.runTask(() -> dispatch(message));
    }

    private void dispatch(String message) {
        byte[] payload = encodePayload(message);
        if (queuedMessages.size() >= MAX_QUEUE_SIZE) {
            // Never evict the actively dispatching head: it may already be on
            // the wire. Drop the oldest idle message instead and preserve a
            // single delivery chain and queue ordering.
            for (QueuedMessage candidate : queuedMessages) {
                if (!candidate.dispatching.get() && queuedMessages.remove(candidate)) {
                    plugin.getLogger().log(Level.FINE,
                            "Dropped oldest idle proxy plugin message because the queue is full.");
                    break;
                }
            }
        }

        queuedMessages.add(new QueuedMessage(payload));
        flushQueuedMessagesInternal(null);
    }

    private byte[] encodePayload(String message) {
        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
             DataOutputStream dataOutputStream = new DataOutputStream(outputStream)) {
            dataOutputStream.writeUTF(message);
            return outputStream.toByteArray();
        } catch (IOException exception) {
            plugin.getLogger().log(Level.WARNING, "Failed to encode proxy plugin message", exception);
            return message.getBytes(StandardCharsets.UTF_8);
        }
    }

    /**
     * Hook for per-player channel setup on join. The modern Paper API exposes no
     * way to register an outgoing channel server-side (the old Player#addChannel
     * is gone): CraftPlayer only forwards a plugin message when the CLIENT has
     * registered the channel. On proxy networks Velocity relays channel
     * registrations for proxy-registered channels, so this hook is intentionally
     * a no-op placeholder; it exists so the join path has a single, documented
     * place that explains the constraint.
     */
    public void registerPlayerChannels(Player player) {
        // intentionally empty — see javadoc
    }

    public void flushQueuedMessages() {
        scheduler.runTask(() -> flushQueuedMessagesInternal(null));
    }

    public void flushQueuedMessages(Player player) {
        if (player == null) {
            flushQueuedMessages();
            return;
        }
        // The carrier preference is evaluated in the global region; all actual
        // player/channel access is then dispatched to that player's region.
        scheduler.runTask(() -> flushQueuedMessagesInternal(player));
    }

    public void clearQueue() {
        int dropped = queuedMessages.size();
        queuedMessages.clear();
        if (dropped > 0) {
            plugin.getLogger().fine("Cleared " + dropped + " queued proxy message(s) on reload.");
        }
    }

    private void flushQueuedMessagesInternal(Player preferred) {
        QueuedMessage message = queuedMessages.peek();
        if (message == null || !message.dispatching.compareAndSet(false, true)) return;

        UUID preferredId = preferred != null ? preferred.getUniqueId() : null;
        List<UUID> candidates = new ArrayList<>();
        if (preferredId != null) candidates.add(preferredId);
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!player.getUniqueId().equals(preferredId)) candidates.add(player.getUniqueId());
        }

        dispatchThroughCandidates(message, candidates, 0);
    }

    /**
     * Tries candidates one at a time in their own Folia region. A candidate
     * that leaves or retires before execution is skipped without dropping the
     * message or leaving the queue stuck in a dispatching state.
     */
    private void dispatchThroughCandidates(QueuedMessage message, List<UUID> candidates, int index) {
        if (index >= candidates.size()) {
            plugin.getLogger().log(Level.FINE, "Deferred proxy plugin message delivery; no players available.");
            scheduler.runTaskLater(() -> {
                message.dispatching.set(false);
                flushQueuedMessagesInternal(null);
            }, 100L);
            return;
        }

        UUID candidateId = candidates.get(index);
        AtomicBoolean delivered = new AtomicBoolean(false);
        scheduler.runTaskForPlayer(candidateId, (Player candidate) -> {
            if (!candidate.isOnline() || !candidate.getListeningPluginChannels().contains(CHANNEL)) {
                return;
            }

            try {
                candidate.sendPluginMessage(plugin, CHANNEL, message.payload());
                queuedMessages.remove(message);
                delivered.set(true);
            } catch (Exception exception) {
                plugin.getLogger().log(Level.FINE,
                        "Failed to relay proxy plugin message through player " + candidate.getName(), exception);
            }
        }).whenComplete((ignored, error) -> {
            if (!delivered.get()) {
                dispatchThroughCandidates(message, candidates, index + 1);
                return;
            }
            message.dispatching.set(false);
            scheduler.runTask(() -> flushQueuedMessagesInternal(null));
        });
    }

    private static final class QueuedMessage {
        private final byte[] payload;
        private final AtomicBoolean dispatching = new AtomicBoolean(false);

        private QueuedMessage(byte[] payload) {
            this.payload = payload;
        }

        private byte[] payload() {
            return payload;
        }
    }
}
