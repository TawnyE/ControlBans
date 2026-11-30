package ret.tawny.controlbans.listeners;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

public class ChatInputListener implements Listener {

    private final ControlBansPlugin plugin;
    private final Map<UUID, Consumer<String>> awaitingInput = new ConcurrentHashMap<>();

    public ChatInputListener(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    public void awaitInput(Player player, String configPath) {
        if (player == null) return;
        UUID playerUuid = player.getUniqueId();
        awaitingInput.put(playerUuid, input -> {
            plugin.getSchedulerAdapter().runTaskForPlayer(playerUuid, livePlayer -> {
                if (input.equalsIgnoreCase("cancel")) {
                    livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.cancelled"));
                    return;
                }

                livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.updating"));

                plugin.updateConfigValue(configPath, input).whenComplete((result, error) ->
                        plugin.getSchedulerAdapter().runTaskForPlayer(playerUuid, online -> {
                            if (!online.isOnline()) return;
                            if (error != null) {
                                plugin.getLogger().log(Level.SEVERE, "Failed to save configuration", error);
                                online.sendMessage(plugin.getLocaleManager().getMessage("config-editor.save-failed",
                                        Placeholder.unparsed("error", String.valueOf(error.getMessage()))));
                                return;
                            }
                            online.sendMessage(plugin.getLocaleManager().getMessage("config-editor.updated",
                                    Placeholder.unparsed("path", configPath),
                                    Placeholder.unparsed("value", input)));
                        }));
            });
        });
    }

    public void awaitInput(Player player, Consumer<String> callback) {
        if (player == null) return;
        awaitInput(player.getUniqueId(), callback);
    }

    /** Registers a prompt using only an immutable player identity. */
    public void awaitInput(UUID playerUuid, Consumer<String> callback) {
        if (playerUuid == null || callback == null) return;
        awaitingInput.put(playerUuid, input ->
                plugin.getSchedulerAdapter().runTaskForPlayer(playerUuid, livePlayer -> {
                    if (livePlayer.isOnline()) {
                        callback.accept(input);
                    }
                }));
    }

    public void clearAll() {
        awaitingInput.clear();
    }

    public void cancelFor(Player player) {
        if (player != null) awaitingInput.remove(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        if (!awaitingInput.containsKey(player.getUniqueId()))
            return;

        event.setCancelled(true);
        String input = PlainTextComponentSerializer.plainText().serialize(event.message());
        Consumer<String> callback = awaitingInput.remove(player.getUniqueId());

        if (callback != null) {
            callback.accept(input);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        awaitingInput.remove(event.getPlayer().getUniqueId());
        try {
            if (plugin.getPunishUiManager() != null) {
                plugin.getPunishUiManager().handleQuit(event.getPlayer().getUniqueId());
            }
        } catch (Throwable ignored) {}
    }
}
