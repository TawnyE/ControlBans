package ret.tawny.controlbans.listeners;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.commands.gui.*;
import ret.tawny.controlbans.menus.ControlBansHolder;
import ret.tawny.controlbans.model.OffenceTierAccess;

import java.util.UUID;

public class GuiListener implements Listener {

    private final ControlBansPlugin plugin;
    private final HistoryGuiManager historyGuiManager;
    private final AltsGuiManager altsGuiManager;
    private final SettingsGuiManager settingsGuiManager;
    private final PunishGuiManager punishGuiManager;
    private final ReportGuiManager reportGuiManager;
    private final MyReportsGuiManager myReportsGuiManager;
    private final MainMenuGuiManager mainMenuGuiManager;
    private final OnlinePlayersGuiManager onlinePlayersGuiManager;
    private final StaffHistoryGuiManager staffHistoryGuiManager;
    private final StaffReportsGuiManager staffReportsGuiManager;
    private final AppealsGuiManager appealsGuiManager;

    public GuiListener(
            HistoryGuiManager historyGuiManager,
            AltsGuiManager altsGuiManager,
            SettingsGuiManager settingsGuiManager,
            PunishGuiManager punishGuiManager,
            ReportGuiManager reportGuiManager,
            MyReportsGuiManager myReportsGuiManager,
            MainMenuGuiManager mainMenuGuiManager,
            OnlinePlayersGuiManager onlinePlayersGuiManager,
            StaffHistoryGuiManager staffHistoryGuiManager,
            StaffReportsGuiManager staffReportsGuiManager,
            AppealsGuiManager appealsGuiManager,
            ControlBansPlugin plugin
    ) {
        this.historyGuiManager = historyGuiManager;
        this.altsGuiManager = altsGuiManager;
        this.settingsGuiManager = settingsGuiManager;
        this.punishGuiManager = punishGuiManager;
        this.reportGuiManager = reportGuiManager;
        this.myReportsGuiManager = myReportsGuiManager;
        this.mainMenuGuiManager = mainMenuGuiManager;
        this.onlinePlayersGuiManager = onlinePlayersGuiManager;
        this.staffHistoryGuiManager = staffHistoryGuiManager;
        this.staffReportsGuiManager = staffReportsGuiManager;
        this.appealsGuiManager = appealsGuiManager;
        this.plugin = plugin;
    }

    private final java.util.Set<UUID> punishClickLock = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @EventHandler
    public void onInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        if (event.getInventory() == null || !(event.getInventory().getHolder() instanceof ControlBansHolder)) return;
        event.setCancelled(true);
    }

    @EventHandler
    public void onInventoryClose(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        if (event.getInventory() == null || !(event.getInventory().getHolder() instanceof ControlBansHolder)) return;
        punishClickLock.remove(player.getUniqueId());
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        Inventory inventory = event.getInventory();
        InventoryHolder holder = inventory.getHolder();
        if (!(holder instanceof ControlBansHolder cbHolder)) {
            return;
        }

        event.setCancelled(true);

        // Defense-in-depth: only the viewer may click their GUI.
        try {
            UUID viewer = cbHolder.getViewerUuid();
            if (viewer != null && !viewer.equals(player.getUniqueId())) return;
        } catch (Exception ignored) {}

        // Clicks in the player's own inventory while a GUI is open are cancelled above, but never handled.
        if (event.getClickedInventory() == null || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }

        ItemStack item = event.getCurrentItem();
        if (item == null || item.getType() == Material.AIR) {
            return;
        }

        switch (((ControlBansHolder) holder).getMenuType()) {
            case MAIN_HUB -> handleMainHubClick(player, item, event.getRawSlot());
            case ONLINE_PLAYERS -> handleOnlinePlayersClick(event, player, (OnlinePlayersGuiManager.OnlinePlayersHolder) holder);
            case PUNISH -> handlePunishClick(event, player, (PunishGuiManager.PunishHolder) holder);
            case HISTORY -> handleHistoryClick(event, player, (HistoryGuiManager.HistoryHolder) holder);
            case STAFF_HISTORY -> handleStaffHistoryClick(event, player, (StaffHistoryGuiManager.StaffHistoryHolder) holder);
            case SETTINGS -> handleSettingsClick(player, (SettingsGuiManager.SettingsHolder) holder, item);
            case REPORTS -> {
                if (holder instanceof ReportGuiManager.ReportHolder reportHolder) {
                    handleReportClick(event, player, reportHolder, item);
                } else if (holder instanceof MyReportsGuiManager.MyReportsHolder myReportsHolder) {
                    handleMyReportsClick(event, player, myReportsHolder);
                }
            }
            case REPORTS_ADMIN_LIST -> staffReportsGuiManager.handleListClick(player, (StaffReportsGuiManager.StaffReportsHolder) holder, event.getRawSlot(), item);
            case REPORT_ADMIN_DETAIL -> staffReportsGuiManager.handleDetailClick(player, (StaffReportsGuiManager.ReportDetailHolder) holder, event.getRawSlot(), item);
            case APPEALS_LIST -> appealsGuiManager.handleListClick(player, (AppealsGuiManager.AppealsListHolder) holder, event.getRawSlot(), item);
            case APPEAL_DETAIL -> appealsGuiManager.handleDetailClick(player, (AppealsGuiManager.AppealDetailHolder) holder, event.getRawSlot(), item);
            case ALTS -> handleAltsClick(event, player, (AltsGuiManager.AltsHolder) holder);
        }
    }

    private void handleMyReportsClick(InventoryClickEvent event, Player player, MyReportsGuiManager.MyReportsHolder holder) {
        int slot = event.getRawSlot();
        if (slot == 45 && event.getCurrentItem() != null && event.getCurrentItem().getType() == Material.ARROW && holder.getPage() > 1) {
            myReportsGuiManager.openMyReportsGui(player, holder.getPage() - 1);
        } else if (slot == 53 && event.getCurrentItem() != null && event.getCurrentItem().getType() == Material.ARROW) {
            myReportsGuiManager.openMyReportsGui(player, holder.getPage() + 1);
        }
    }

    private void handleAltsClick(InventoryClickEvent event, Player player, AltsGuiManager.AltsHolder holder) {
        int slot = event.getRawSlot();
        if (slot == 45 && holder.getPage() > 1) {
            altsGuiManager.openAltsGui(player, holder.getTarget(), holder.getPage() - 1);
        } else if (slot == 53 && holder.getPage() < holder.getMaxPage()) {
            altsGuiManager.openAltsGui(player, holder.getTarget(), holder.getPage() + 1);
        }
    }

    private void handleMainHubClick(Player player, ItemStack item, int slot) {
        switch (slot) {
            case 11 -> {
                if (player.hasPermission("controlbans.punish")) {
                    onlinePlayersGuiManager.openOnlinePlayers(player);
                } else {
                    player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                }
            }
            case 12 -> {
                if (!player.hasPermission("controlbans.history")) {
                    player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                    return;
                }
                player.closeInventory();
                player.sendMessage(plugin.getLocaleManager().getMessage("gui.history.prompt-name"));
                UUID viewerId = player.getUniqueId();
                plugin.getChatInputListener().awaitInput(player, input -> {
                    plugin.getPunishmentService().getPlayerResolver().getTargetSnapshot(input)
                            .whenComplete((target, ex) ->
                                    plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) -> {
                                        if (target == null) {
                                            liveViewer.sendMessage(plugin.getLocaleManager().getMessage("errors.player-not-found"));
                                            return;
                                        }
                                        historyGuiManager.openHistoryGui(liveViewer, target);
                                    }));
                });
            }
            case 14 -> {
                if (!player.hasPermission("controlbans.blame") && !player.hasPermission("controlbans.history")) {
                    player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                    return;
                }
                staffHistoryGuiManager.openStaffSelector(player);
            }
            case 15 -> {
                if (player.hasPermission("controlbans.report.view")) {
                    staffReportsGuiManager.openReportsGui(player, 1, StaffReportsGuiManager.Filter.ALL);
                } else {
                    player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                }
            }
            case 22 -> {
                if (player.hasPermission("controlbans.admin")) {
                    settingsGuiManager.openSettingsGui(player);
                } else {
                    player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                }
            }
        }
    }

    private void handleOnlinePlayersClick(InventoryClickEvent event, Player player, OnlinePlayersGuiManager.OnlinePlayersHolder holder) {
        int slot = event.getRawSlot();
        if (slot == 45 && event.getCurrentItem().getType() == Material.ARROW) {
            if (holder.isReporting()) {
                onlinePlayersGuiManager.openReportPicker(player, holder.getPage() - 1);
            } else {
                onlinePlayersGuiManager.openOnlinePlayers(player, holder.getPage() - 1);
            }
            return;
        }
        if (slot == 53 && event.getCurrentItem().getType() == Material.ARROW) {
            if (holder.isReporting()) {
                onlinePlayersGuiManager.openReportPicker(player, holder.getPage() + 1);
            } else {
                onlinePlayersGuiManager.openOnlinePlayers(player, holder.getPage() + 1);
            }
            return;
        }

        if (slot >= 0 && slot < 36 && event.getCurrentItem().getType() == Material.PLAYER_HEAD) {
            ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot target = holder.getTargetAt(slot);
            if (target == null) {
                return;
            }

            if (holder.isReporting()) {
                if (event.isLeftClick()) {
                    reportGuiManager.openReportMenu(player, target);
                } else if (event.isRightClick()) {
                    if (!player.hasPermission("controlbans.history")) {
                        player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                        return;
                    }
                    historyGuiManager.openHistoryGui(player, target);
                }
                return;
            }

            if (event.isLeftClick()) {
                if (!player.hasPermission("controlbans.punish")) {
                    player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                    return;
                }
                openPunishUi(player, target);
            } else if (event.isRightClick()) {
                if (!player.hasPermission("controlbans.history")) {
                    player.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                    return;
                }
                historyGuiManager.openHistoryGui(player, target);
            }
        }
    }

    private void openPunishUi(Player player,
                              ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot target) {
        plugin.getPunishUiManager().openCategorySelect(player, target);
    }

    private void handlePunishClick(InventoryClickEvent event, Player player, PunishGuiManager.PunishHolder holder) {
        ItemStack item = event.getCurrentItem();
        int slot = event.getRawSlot();

        if (item == null) return;

        // Generic filler check: any stained glass with blank name is filler
        if (item.getType().name().endsWith("_STAINED_GLASS_PANE")) {
            if (item.getItemMeta() != null && item.getItemMeta().displayName() != null) {
                String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(item.getItemMeta().displayName()).trim();
                if (plain.isEmpty()) return;
            }
            return;
        }

        // The close button. Its slot comes from menu.yml, so the icon is free
        // to be anything — the slot decides what it is.
        if (holder.isControlSlot(slot, "close")) {
            player.closeInventory();
            return;
        }

        // A tier the staff member may not use at all is refused. The locked
        // state is tracked by the holder, NOT derived from the material: the
        // ban icon is a barrier too, so a perfectly legal ban tier would
        // otherwise look exactly like a locked one.
        if (holder.getScreen() == PunishGuiManager.Screen.TIERS
                && holder.isEntryLockedAt(slot)) {
            OffenceTierAccess access = holder.getTierAccessAt(slot);
            if (access != null && access.isPermissionBlocked()) {
                player.sendMessage(plugin.getDialogTheme().message("gui.punish-theme.tier-locked-permission-toast",
                        Placeholder.unparsed("permission", access.missingPermissionsText())));
            }
            if (access == null || access.rankLocked() || !access.isPermissionBlocked()) {
                player.sendMessage(plugin.getDialogTheme().message("gui.punish-theme.tier-locked-toast"));
            }
            return;
        }

        switch (holder.getScreen()) {
            case CATEGORY -> handleCategoryClick(player, holder, slot);
            case OFFENCES -> handleOffenceListClick(player, holder, item, slot);
            case TIERS -> handleTierClick(player, holder, item, slot);
        }
    }

    private void handleCategoryClick(Player player, PunishGuiManager.PunishHolder holder, int slot) {
        ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot target = holder.getTarget();
        String categoryId = holder.getEntryIdAt(slot);
        if (categoryId == null) return;
        punishGuiManager.openOffenceSelect(player, target, categoryId);
    }

    private void handleOffenceListClick(Player player, PunishGuiManager.PunishHolder holder, ItemStack item, int slot) {
        ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot target = holder.getTarget();

        if (holder.isControlSlot(slot, "previous") && holder.getPage() > 1) {
            punishGuiManager.openOffenceSelect(player, target, holder.getCategoryId(), holder.getPage() - 1);
            return;
        }
        if (holder.isControlSlot(slot, "next")) {
            punishGuiManager.openOffenceSelect(player, target, holder.getCategoryId(), holder.getPage() + 1);
            return;
        }
        if (holder.isControlSlot(slot, "back")) {
            punishGuiManager.openCategorySelect(player, target);
            return;
        }

        String offenceId = holder.getEntryIdAt(slot);
        if (offenceId == null) return;

        var offenceOpt = plugin.getEscalationService().getCatalogue().byId(offenceId);
        if (offenceOpt.isEmpty()) return;
        var offence = offenceOpt.get();

        if (!offence.isPermitted(player.hasPermission(offence.permission()))) {
            player.sendMessage(plugin.getLocaleManager().getMessage("gui.punish.no-permission-action"));
            return;
        }

        punishGuiManager.openTierSelect(player, target, offenceId);
    }

    private void handleTierClick(Player player, PunishGuiManager.PunishHolder holder, ItemStack item, int slot) {
        ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot target = holder.getTarget();

        if (holder.isControlSlot(slot, "back")) {
            if (holder.getCategoryId() != null) {
                punishGuiManager.openOffenceSelect(player, target, holder.getCategoryId());
            } else {
                punishGuiManager.openCategorySelect(player, target);
            }
            return;
        }

        int tierIndex = holder.getEntryIndexAt(slot);
        if (tierIndex < 0) return;

        String offenceId = holder.getEntryIdAt(slot);
        if (offenceId == null) return;

        var offenceOpt = plugin.getEscalationService().getCatalogue().byId(offenceId);
        if (offenceOpt.isEmpty()) return;
        var offence = offenceOpt.get();

        if (!offence.isPermitted(player.hasPermission(offence.permission()))) {
            player.sendMessage(plugin.getLocaleManager().getMessage("gui.punish.no-permission-action"));
            return;
        }

        // Debounce double-clicks: the client can send two click events before closeInventory arrives.
        if (!punishClickLock.add(player.getUniqueId())) return;
        player.closeInventory();

        String targetName = target.name();
        UUID staffId = player.getUniqueId();

        // The notes prompt can be switched off in menu.yml.
        if (!notesPromptEnabled()) {
            punishClickLock.remove(staffId);
            applyTier(player, targetName, offence, tierIndex, null);
            return;
        }

        player.sendMessage(plugin.getDialogTheme().message("gui.punish-theme.notes-prompt"));

        String skipWord = plugin.getDialogTheme().raw("gui.punish-theme.notes-skip");
        plugin.getChatInputListener().awaitInput(player, input -> {
            punishClickLock.remove(staffId);
            String notes = null;
            if (input != null && !input.isBlank()) {
                String trimmed = input.trim();
                if (!trimmed.equalsIgnoreCase("cancel")
                        && (skipWord == null || skipWord.isBlank() || !trimmed.equalsIgnoreCase(skipWord.trim()))) {
                    notes = trimmed;
                }
            }
            final String finalNotes = notes;
            plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) ->
                    applyTier(liveStaff, targetName, offence, tierIndex, finalNotes));
        });
    }

    /** Whether the optional notes field is part of the menu. */
    private boolean notesPromptEnabled() {
        ret.tawny.controlbans.ui.MenuManager menu = plugin.getMenuManager();
        if (menu == null) return true;
        return menu.definition().element("notes-prompt");
    }

    /** Applies the chosen tier and reports the result to the staff member. */
    private void applyTier(Player player, String targetName, ret.tawny.controlbans.model.Offence offence,
                           int tierIndex, String notes) {
        UUID staffId = player.getUniqueId();
        plugin.getEscalationService().applyOffence(player, targetName, offence, tierIndex, notes, false)
                .whenComplete((result, throwable) -> {
                    if (throwable != null) {
                        plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
                            Throwable cause = throwable.getCause() != null ? throwable.getCause() : throwable;
                            String err = cause.getMessage() != null ? cause.getMessage() : "Unknown error";
                            if (err != null && ret.tawny.controlbans.commands.CommandBase.containsMiniMessageTags(err)) {
                                liveStaff.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(err));
                            } else {
                                liveStaff.sendMessage(plugin.getLocaleManager().getMessage("escalation.error", net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("error", err != null ? err : "Unknown")));
                            }
                        });
                        return;
                    }
                    plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
                        if (!result.succeeded()) {
                            String error = result.error() != null ? result.error() : "nothing could be applied";
                            liveStaff.sendMessage(plugin.getLocaleManager().getMessage("escalation.error",
                                    net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("error", error)));
                            return;
                        }
                        liveStaff.sendMessage(plugin.getLocaleManager().getMessage("escalation.applied",
                                net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("player", targetName),
                                net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("preset", offence.plainName()),
                                net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("count", String.valueOf(result.applied()))));
                        if (!result.appliedLabels().isEmpty()) {
                            liveStaff.sendMessage(plugin.getLocaleManager().getMessage("escalation.applied-actions",
                                    net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("actions", String.join(", ", result.appliedLabels()))));
                        }
                    });
                });
    }

    private void handleHistoryClick(InventoryClickEvent event, Player player, HistoryGuiManager.HistoryHolder holder) {
        int currentPage = holder.getPage();
        ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot target = holder.getTarget();
        HistoryGuiManager.Filter currentFilter = holder.getFilter();

        int slot = event.getRawSlot();

        if (slot == 45 && event.getCurrentItem().getType() == Material.ARROW) {
            historyGuiManager.openHistoryGui(player, target, currentPage - 1, currentFilter);
            return;
        }
        if (slot == 53 && event.getCurrentItem().getType() == Material.ARROW) {
            historyGuiManager.openHistoryGui(player, target, currentPage + 1, currentFilter);
            return;
        }

        int filterIndex = switch (slot) {
            case 46 -> 0;
            case 47 -> 1;
            case 48 -> 2;
            case 50 -> 3;
            case 51 -> 4;
            default -> -1;
        };
        if (filterIndex >= 0 && filterIndex < HistoryGuiManager.Filter.ALL_FILTERS.size()) {
            HistoryGuiManager.Filter newFilter = HistoryGuiManager.Filter.ALL_FILTERS.get(filterIndex);
            historyGuiManager.openHistoryGui(player, target, 1, newFilter);
        }
    }

    private void handleStaffHistoryClick(InventoryClickEvent event, Player player, StaffHistoryGuiManager.StaffHistoryHolder holder) {
        int slot = event.getRawSlot();
        String staffName = holder.getStaffName();

        if (staffName == null) {
            if (slot >= 0 && slot < 45 && event.getCurrentItem().getType() == Material.PLAYER_HEAD) {
                UUID staffUuid = holder.getStaffUuidAtSlot(slot);
                if (staffUuid != null) {
                    staffHistoryGuiManager.openStaffHistory(player, staffUuid, 1);
                }
            }
            return;
        }

        if (slot == 45 && event.getCurrentItem().getType() == Material.ARROW) {
            staffHistoryGuiManager.openStaffHistory(player, staffName, holder.getPage() - 1);
        } else if (slot == 53 && event.getCurrentItem().getType() == Material.ARROW) {
            staffHistoryGuiManager.openStaffHistory(player, staffName, holder.getPage() + 1);
        }
    }

    private void handleReportClick(InventoryClickEvent event, Player player, ReportGuiManager.ReportHolder holder, ItemStack item) {
        if (item.getType() == Material.BLACK_STAINED_GLASS_PANE || item.getType() == Material.PLAYER_HEAD) {
            return;
        }
        if (!punishClickLock.add(player.getUniqueId())) return;
        try {
            reportGuiManager.handleCategoryClick(player, holder, event.getRawSlot());
        } finally {
            punishClickLock.remove(player.getUniqueId());
        }
    }

    private void handleSettingsClick(Player player, SettingsGuiManager.SettingsHolder holder, ItemStack item) {
        settingsGuiManager.handleClick(player, item);
    }
}
