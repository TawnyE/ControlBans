package ret.tawny.controlbans.commands.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.listeners.ChatInputListener;
import ret.tawny.controlbans.menus.ControlBansHolder;

import java.util.List;
import java.util.UUID;
import java.util.logging.Level;

public class SettingsGuiManager {

    private final ControlBansPlugin plugin;
    private final ChatInputListener chatListener;

    public SettingsGuiManager(ControlBansPlugin plugin, ChatInputListener chatListener) {
        this.plugin = plugin;
        this.chatListener = chatListener;
    }

    public static class SettingsHolder extends ControlBansHolder {
        private final UUID viewerUuid;

        public SettingsHolder(UUID viewerUuid) {
            this.viewerUuid = viewerUuid;
        }

        @Override
        public UUID getViewerUuid() { return viewerUuid; }

        @Override
        public MenuType getMenuType() { return MenuType.SETTINGS; }
    }

    public void openSettingsGui(Player player) {
        if (player == null) return;

        UUID viewerId = player.getUniqueId();
        plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player livePlayer) -> {
            Inventory inv = Bukkit.createInventory(new SettingsHolder(livePlayer.getUniqueId()), 27,
                    plugin.getLocaleManager().getMessage("gui.settings.title"));

            inv.setItem(10, createBooleanItem(Material.REDSTONE_TORCH, "gui.settings.items.silent-bans.name",
                    plugin.getConfigManager().isSilentByDefault()));

            inv.setItem(12, createBooleanItem(Material.PAPER, "gui.settings.items.broadcast-bans.name",
                    plugin.getConfigManager().isBroadcastEnabled()));

            inv.setItem(14, createTextItem(Material.NAME_TAG, "gui.settings.items.bedrock-prefix.name",
                    plugin.getConfigManager().getBedrockPrefix()));

            inv.setItem(16, createBooleanItem(Material.ENDER_EYE, "gui.settings.items.alts-punishment.name",
                    plugin.getConfigManager().isAltPunishEnabled()));

            livePlayer.openInventory(inv);
        });
    }

    public void handleClick(Player player, ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return;
        }

        Material type = item.getType();

        if (type == Material.NAME_TAG) {
            player.closeInventory();
            player.sendMessage(plugin.getLocaleManager().getMessage("gui.settings.prompt-bedrock-prefix"));
            awaitBedrockPrefix(player);
        } else if (type == Material.REDSTONE_TORCH) {
            toggleBoolean(player, "punishments.broadcast.silent-by-default");
        } else if (type == Material.PAPER) {
            toggleBoolean(player, "punishments.broadcast.enabled");
        } else if (type == Material.ENDER_EYE) {
            toggleBoolean(player, "alts-punish.enabled");
        }
    }

    private void awaitBedrockPrefix(Player player) {
        UUID viewerId = player.getUniqueId();
        chatListener.awaitInput(player, input -> {
            if (input == null || input.equalsIgnoreCase("cancel")) {
                plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player livePlayer) ->
                        livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.cancelled")));
                return;
            }

            plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player livePlayer) ->
                    livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.updating")));

            String value = input.trim();
            plugin.updateConfigValue("integrations.geyser.bedrock-prefix", value)
                    .whenComplete((result, exception) ->
                            plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player livePlayer) -> {
                                if (exception != null) {
                                    plugin.getLogger().log(Level.SEVERE, "Failed to save configuration", exception);
                                    livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.save-failed",
                                            Placeholder.unparsed("error", String.valueOf(exception.getMessage()))));
                                    return;
                                }
                                livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.updated",
                                        Placeholder.unparsed("path", "integrations.geyser.bedrock-prefix"),
                                        Placeholder.unparsed("value", value)));
                            }));
        });
    }

    private void toggleBoolean(Player player, String configPath) {
        UUID viewerId = player.getUniqueId();
        player.closeInventory();
        player.sendMessage(plugin.getLocaleManager().getMessage("config-editor.updating"));

        boolean current = plugin.getConfigManager().getBoolean(configPath, false);
        boolean newValue = !current;
        plugin.updateConfigValue(configPath, newValue).whenComplete((result, exception) ->
                plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player livePlayer) -> {
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE, "Failed to save settings", exception);
                        livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.save-failed",
                                Placeholder.unparsed("error", String.valueOf(exception.getMessage()))));
                        return;
                    }
                    livePlayer.sendMessage(plugin.getLocaleManager().getMessage("config-editor.updated",
                            Placeholder.unparsed("path", configPath),
                            Placeholder.unparsed("value", String.valueOf(newValue))));
                    openSettingsGui(livePlayer);
                }));
    }

    private ItemStack createBooleanItem(Material material, String nameKey, boolean value) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(plugin.getLocaleManager().getMessage(nameKey).decoration(TextDecoration.ITALIC, false));

        meta.lore(List.of(
                plugin.getLocaleManager().getMessage("gui.settings.value-label",
                        Placeholder.unparsed("value", String.valueOf(value))).decoration(TextDecoration.ITALIC, false),
                Component.empty(),
                plugin.getLocaleManager().getMessage("gui.settings.click-toggle").decoration(TextDecoration.ITALIC, false)
        ));

        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createTextItem(Material material, String nameKey, String value) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(plugin.getLocaleManager().getMessage(nameKey).decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                plugin.getLocaleManager().getMessage("gui.settings.current-label",
                        Placeholder.unparsed("value", value)).decoration(TextDecoration.ITALIC, false),
                Component.empty(),
                plugin.getLocaleManager().getMessage("gui.settings.click-edit").decoration(TextDecoration.ITALIC, false)
        ));
        item.setItemMeta(meta);
        return item;
    }
}
