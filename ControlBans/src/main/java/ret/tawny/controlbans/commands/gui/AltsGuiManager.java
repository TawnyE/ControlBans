package ret.tawny.controlbans.commands.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.profile.PlayerProfile;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.menus.ControlBansHolder;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.services.AltService;
import ret.tawny.controlbans.services.PlayerResolver;
import ret.tawny.controlbans.services.PunishmentService;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class AltsGuiManager {

    private final ControlBansPlugin plugin;
    private final AltService altService;
    private final PunishmentService punishmentService;
    private static final int ITEMS_PER_PAGE = 45;

    public AltsGuiManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.altService = plugin.getAltService();
        this.punishmentService = plugin.getPunishmentService();
    }

    public static class AltsHolder extends ControlBansHolder {
        private final PlayerResolver.TargetSnapshot target;
        private final int page;
        private final int maxPage;
        private final UUID viewerUuid;

        public AltsHolder(PlayerResolver.TargetSnapshot target, int page, int maxPage, UUID viewerUuid) {
            this.target = target;
            this.page = page;
            this.maxPage = maxPage;
            this.viewerUuid = viewerUuid;
        }

        public PlayerResolver.TargetSnapshot getTarget() {
            return target;
        }

        public int getPage() {
            return page;
        }

        public int getMaxPage() {
            return maxPage;
        }

        @Override
        public UUID getViewerUuid() { return viewerUuid; }

        @Override
        public MenuType getMenuType() { return MenuType.ALTS; }
    }

    /** Temporary compatibility overload for the command-layer migration. */
    @Deprecated
    public void openAltsGui(Player viewer, OfflinePlayer target, int page) {
        openAltsGui(viewer, snapshot(target), null, page);
    }

    /** Temporary compatibility overload for the command-layer migration. */
    @Deprecated
    public void openAltsGui(Player viewer, OfflinePlayer target, String displayName, int page) {
        openAltsGui(viewer, snapshot(target), displayName, page);
    }

    public void openAltsGui(Player viewer, PlayerResolver.TargetSnapshot target, int page) {
        openAltsGui(viewer, target, null, page);
    }

    public void openAltsGui(Player viewer,
                            PlayerResolver.TargetSnapshot target,
                            String displayName,
                            int page) {
        if (viewer == null || target == null || target.uuid() == null) return;

        UUID viewerId = viewer.getUniqueId();
        int startPage = Math.max(1, page);
        String targetName = displayName != null && !displayName.isBlank() ? displayName : target.name();

        CompletableFuture<GuiContext.CapturedTarget> targetFuture =
                GuiContext.captureTargetWithProfile(plugin, target.uuid(), targetName);
        CompletableFuture<List<UUID>> altsFuture = altService.findAltAccounts(target.uuid());
        CompletableFuture<Set<String>> ipsFuture = altService.findSharedIps(target.uuid());

        CompletableFuture.allOf(targetFuture, altsFuture, ipsFuture)
                .thenCompose(ignored -> {
                    List<CompletableFuture<AltEntry>> entries = new ArrayList<>();
                    for (UUID altUuid : altsFuture.join()) {
                        entries.add(createAltEntry(altUuid));
                    }
                    return CompletableFuture.allOf(entries.toArray(new CompletableFuture<?>[0]))
                            .thenApply(done -> entries.stream().map(CompletableFuture::join).toList());
                })
                .whenComplete((entries, throwable) -> {
                    if (throwable != null) {
                        plugin.getLogger().warning("Failed to fetch alts for GUI: " + throwable.getMessage());
                        plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) ->
                                liveViewer.sendMessage(plugin.getLocaleManager().getMessage("errors.database-error")));
                        return;
                    }

                    GuiContext.CapturedTarget capturedTarget = targetFuture.join();
                    PlayerResolver.TargetSnapshot resolvedTarget = capturedTarget.target() != null
                            ? capturedTarget.target()
                            : target;
                    List<UUID> alts = altsFuture.join();
                    Set<String> ips = ipsFuture.join();
                    plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) ->
                            showAlts(liveViewer, resolvedTarget, capturedTarget.profile(),
                                    startPage, alts, entries, ips));
                });
    }

    private void showAlts(Player viewer,
                          PlayerResolver.TargetSnapshot target,
                          PlayerProfile targetProfile,
                          int startPage,
                          List<UUID> alts,
                          List<AltEntry> entries,
                          Set<String> ips) {
        int maxPage = Math.max(1, (int) Math.ceil((double) alts.size() / ITEMS_PER_PAGE));
        int currentPage = startPage > maxPage ? maxPage : startPage;
        int startIndex = (currentPage - 1) * ITEMS_PER_PAGE;
        int endIndex = Math.min(startIndex + ITEMS_PER_PAGE, alts.size());

        List<ItemStack> loadedItems = new ArrayList<>();
        for (int i = startIndex; i < endIndex; i++) {
            loadedItems.add(createAltItem(entries.get(i)));
        }

        Inventory inv = Bukkit.createInventory(
                new AltsHolder(target, currentPage, maxPage, viewer.getUniqueId()), 54,
                plugin.getLocaleManager().getMessage("gui.alts.title",
                        Placeholder.unparsed("player", target.name()),
                        Placeholder.unparsed("page", String.valueOf(currentPage)),
                        Placeholder.unparsed("maxpage", String.valueOf(maxPage))));

        if (alts.isEmpty()) {
            inv.setItem(22, createNoAltsItem());
        } else {
            for (int i = 0; i < loadedItems.size(); i++) {
                inv.setItem(i, loadedItems.get(i));
            }
        }

        inv.setItem(45, currentPage > 1 ? createNavItem("gui.nav-previous") : createFillerGlass());
        inv.setItem(49, createPlayerHeadItem(target, targetProfile, alts.size(), ips));
        inv.setItem(53, currentPage < maxPage ? createNavItem("gui.nav-next") : createFillerGlass());

        viewer.openInventory(inv);
    }

    private CompletableFuture<AltEntry> createAltEntry(UUID altUuid) {
        CompletableFuture<GuiContext.CapturedTarget> targetFuture =
                GuiContext.captureTargetWithProfile(plugin, altUuid, null);
        CompletableFuture<List<Punishment>> historyFuture =
                punishmentService.getPunishmentHistory(altUuid, 100);

        return targetFuture.thenCombine(historyFuture, (captured, history) -> {
            String altName = captured.target() != null
                    ? captured.target().name()
                    : altUuid.toString();
            return new AltEntry(altUuid, altName, captured.profile(), PunishmentView.fromHistory(history));
        });
    }

    private ItemStack createAltItem(AltEntry entry) {
        PunishmentView punishments = entry.punishments();
        boolean isBanned = punishments.hasBan();
        boolean isMuted = punishments.hasMute();
        boolean isVoiceMuted = punishments.hasVoiceMute();

        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        if (meta != null) {
            if (entry.profile() != null) {
                try {
                    meta.setOwnerProfile(entry.profile());
                } catch (Exception ignored) {
                }
            }

            NamedTextColor statusColor = isBanned
                    ? NamedTextColor.RED
                    : (isMuted || isVoiceMuted) ? NamedTextColor.BLUE : NamedTextColor.GREEN;
            meta.displayName(Component.text(entry.name()).color(statusColor).decoration(TextDecoration.ITALIC, false));

            List<Component> lore = new ArrayList<>();
            lore.add(plugin.getLocaleManager().getMessage("gui.alts.status-label").decoration(TextDecoration.ITALIC, false));
            lore.add(isBanned
                    ? plugin.getLocaleManager().getMessage("gui.alts.alt-banned",
                    Placeholder.unparsed("reason", punishments.banReason())).decoration(TextDecoration.ITALIC, false)
                    : plugin.getLocaleManager().getMessage("gui.alts.alt-not-banned").decoration(TextDecoration.ITALIC, false));
            lore.add(isMuted
                    ? plugin.getLocaleManager().getMessage("gui.alts.alt-muted",
                    Placeholder.unparsed("reason", punishments.muteReason())).decoration(TextDecoration.ITALIC, false)
                    : plugin.getLocaleManager().getMessage("gui.alts.alt-not-muted").decoration(TextDecoration.ITALIC, false));
            lore.add(isVoiceMuted
                    ? plugin.getLocaleManager().getMessage("gui.alts.alt-voice-muted",
                    Placeholder.unparsed("reason", punishments.voiceMuteReason())).decoration(TextDecoration.ITALIC, false)
                    : plugin.getLocaleManager().getMessage("gui.alts.alt-not-voice-muted").decoration(TextDecoration.ITALIC, false));
            lore.add(plugin.getLocaleManager().getMessage("gui.alts.warnings-entry",
                    Placeholder.unparsed("warnings", String.valueOf(punishments.warningCount()))).decoration(TextDecoration.ITALIC, false));
            lore.add(Component.empty());
            lore.add(plugin.getLocaleManager().getMessage("gui.alts.uuid-entry",
                    Placeholder.unparsed("uuid", entry.uuid().toString())).decoration(TextDecoration.ITALIC, false));

            if (isBanned) {
                meta.addEnchant(Enchantment.UNBREAKING, 1, true);
                meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            }

            meta.lore(lore);
            head.setItemMeta(meta);
        }
        return head;
    }

    private ItemStack createPlayerHeadItem(PlayerResolver.TargetSnapshot target,
                                           PlayerProfile profile,
                                           int totalAlts,
                                           Set<String> ips) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        if (meta != null) {
            if (profile != null) {
                try {
                    meta.setOwnerProfile(profile);
                } catch (Exception ignored) {
                }
            }

            meta.displayName(plugin.getLocaleManager().getMessage("gui.alts.player-head-name",
                    Placeholder.unparsed("player", target.name())).decoration(TextDecoration.ITALIC, false));

            List<Component> lore = new ArrayList<>(plugin.getLocaleManager().getMessageList("gui.alts.player-head-lore",
                    Placeholder.unparsed("alts", String.valueOf(totalAlts))));
            lore.replaceAll(component -> component.decoration(TextDecoration.ITALIC, false));

            if (ips.isEmpty()) {
                lore.add(plugin.getLocaleManager().getMessage("gui.alts.no-ips").decoration(TextDecoration.ITALIC, false));
            } else {
                ips.stream()
                        .limit(10)
                        .map(this::maskIp)
                        .forEach(ip -> lore.add(plugin.getLocaleManager().getMessage("gui.alts.ip-entry",
                                Placeholder.unparsed("ip", ip)).decoration(TextDecoration.ITALIC, false)));
            }

            meta.lore(lore);
            head.setItemMeta(meta);
        }
        return head;
    }

    private static PlayerResolver.TargetSnapshot snapshot(OfflinePlayer target) {
        if (target == null) return null;
        return new PlayerResolver.TargetSnapshot(target.getUniqueId(), target.getName());
    }

    private String maskIp(String ip) {
        if (ip == null || ip.isEmpty()) {
            return "?.?.?.?";
        }
        String[] parts = ip.split("\\.");
        if (parts.length == 4) {
            return parts[0] + "." + parts[1] + ".X.X";
        }
        return "Invalid IP";
    }

    private ItemStack createNoAltsItem() {
        ItemStack item = new ItemStack(Material.BARRIER);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(plugin.getLocaleManager().getMessage("gui.alts.no-alts-item-name").decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createNavItem(String localeKey) {
        ItemStack item = new ItemStack(Material.ARROW);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(plugin.getLocaleManager().getMessage(localeKey).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createFillerGlass() {
        ItemStack item = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(" "));
        item.setItemMeta(meta);
        return item;
    }

    private record AltEntry(UUID uuid, String name, PlayerProfile profile, PunishmentView punishments) {
    }

    private record PunishmentView(String banReason, String muteReason, String voiceMuteReason, long warningCount) {
        private static PunishmentView fromHistory(List<Punishment> history) {
            String ban = history.stream()
                    .filter(p -> p.getType().isBan() && p.isActive() && !p.isExpired())
                    .map(punishment -> punishment.getReason() != null ? punishment.getReason() : "Unspecified")
                    .findFirst()
                    .orElse(null);
            String mute = history.stream()
                    .filter(p -> p.getType().isMute() && p.isActive() && !p.isExpired())
                    .map(punishment -> punishment.getReason() != null ? punishment.getReason() : "Unspecified")
                    .findFirst()
                    .orElse(null);
            String voiceMute = history.stream()
                    .filter(p -> (p.getType() == PunishmentType.VOICEMUTE || p.getType() == PunishmentType.TEMPVOICEMUTE) && p.isActive() && !p.isExpired())
                    .map(punishment -> punishment.getReason() != null ? punishment.getReason() : "Unspecified")
                    .findFirst()
                    .orElse(null);
            long warnings = history.stream().filter(p -> p.getType() == PunishmentType.WARN).count();
            return new PunishmentView(ban, mute, voiceMute, warnings);
        }

        private boolean hasBan() {
            return banReason != null;
        }

        private boolean hasMute() {
            return muteReason != null;
        }

        private boolean hasVoiceMute() {
            return voiceMuteReason != null;
        }
    }
}
