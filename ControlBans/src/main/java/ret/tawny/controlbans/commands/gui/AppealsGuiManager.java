package ret.tawny.controlbans.commands.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.profile.PlayerProfile;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.menus.ControlBansHolder;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.services.AppealService;
import ret.tawny.controlbans.util.TimeUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class AppealsGuiManager {

    private final ControlBansPlugin plugin;
    private final LocaleManager locale;
    private static final int ITEMS_PER_PAGE = 45;

    public AppealsGuiManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.locale = plugin.getLocaleManager();
    }

    public static class AppealsListHolder extends ControlBansHolder {
        private final UUID viewerUuid;
        private final int page;
        private final Map<Integer, Integer> slotAppealIds = new HashMap<>();

        public AppealsListHolder(UUID viewerUuid, int page) {
            this.viewerUuid = viewerUuid;
            this.page = page;
        }

        public int getPage() { return page; }
        public void setAppealAt(int slot, int appealId) { slotAppealIds.put(slot, appealId); }
        public Integer getAppealIdAt(int slot) { return slotAppealIds.get(slot); }

        @Override
        public UUID getViewerUuid() { return viewerUuid; }
        @Override
        public MenuType getMenuType() { return MenuType.APPEALS_LIST; }
    }

    public static class AppealDetailHolder extends ControlBansHolder {
        private final UUID viewerUuid;
        private final AppealService.Appeal appeal;
        private final String appealerName;
        private final int returnPage;

        public AppealDetailHolder(UUID viewerUuid, AppealService.Appeal appeal, String appealerName, int returnPage) {
            this.viewerUuid = viewerUuid;
            this.appeal = appeal;
            this.appealerName = appealerName;
            this.returnPage = returnPage;
        }

        public AppealService.Appeal getAppeal() { return appeal; }
        public String getAppealerName() { return appealerName; }
        public int getReturnPage() { return returnPage; }

        @Override
        public UUID getViewerUuid() { return viewerUuid; }
        @Override
        public MenuType getMenuType() { return MenuType.APPEAL_DETAIL; }
    }

    public void openAppealsGui(Player viewer, int page) {
        if (viewer == null) return;

        UUID viewerId = viewer.getUniqueId();
        plugin.getAppealService().getAppeals().thenCompose(appeals -> {
            List<AppealService.Appeal> sorted = new ArrayList<>(appeals);
            sorted.sort(Comparator
                    .comparingInt((AppealService.Appeal a) -> AppealService.STATUS_PENDING.equalsIgnoreCase(a.status()) ? 0 : 1)
                    .thenComparing(Comparator.comparingLong(AppealService.Appeal::createdAt).reversed()));

            Map<UUID, CompletableFuture<String>> nameFutures = new LinkedHashMap<>();
            Map<UUID, CompletableFuture<PlayerProfile>> profileFutures = new LinkedHashMap<>();
            for (AppealService.Appeal appeal : sorted) {
                UUID targetUuid = appeal.targetUuid();
                if (targetUuid == null) continue;
                nameFutures.computeIfAbsent(targetUuid,
                        uuid -> plugin.getStorage().getLastKnownName(uuid));
                profileFutures.computeIfAbsent(targetUuid,
                        uuid -> GuiContext.captureProfile(plugin, uuid, null));
            }

            CompletableFuture<?>[] pending = new ArrayList<CompletableFuture<?>>(nameFutures.values()).stream()
                    .map(future -> (CompletableFuture<?>) future)
                    .toArray(CompletableFuture<?>[]::new);
            CompletableFuture<?>[] profilePending = profileFutures.values().stream()
                    .map(future -> (CompletableFuture<?>) future)
                    .toArray(CompletableFuture<?>[]::new);
            CompletableFuture<?>[] all = new CompletableFuture<?>[pending.length + profilePending.length];
            System.arraycopy(pending, 0, all, 0, pending.length);
            System.arraycopy(profilePending, 0, all, pending.length, profilePending.length);

            return CompletableFuture.allOf(all).thenApply(ignored -> AppealListData.of(
                    sorted, nameFutures, profileFutures));
        }).whenComplete((data, throwable) -> {
            if (throwable != null) {
                plugin.getLogger().warning("Failed to fetch appeals for GUI: " + throwable.getMessage());
                plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) ->
                        liveViewer.sendMessage(locale.getMessage("errors.database-error")));
                return;
            }

            plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) ->
                    showAppeals(liveViewer, page, data));
        });
    }

    private void showAppeals(Player viewer, int page, AppealListData data) {
        List<AppealService.Appeal> sorted = data.appeals();
        int maxPage = Math.max(1, (int) Math.ceil((double) sorted.size() / ITEMS_PER_PAGE));
        int currentPage = Math.min(Math.max(1, page), maxPage);

        Component title = locale.getMessage("gui.appeals.title",
                Placeholder.unparsed("page", String.valueOf(currentPage)),
                Placeholder.unparsed("maxpage", String.valueOf(maxPage)));

        AppealsListHolder holder = new AppealsListHolder(viewer.getUniqueId(), currentPage);
        Inventory inv = Bukkit.createInventory(holder, 54, title);

        int startIndex = (currentPage - 1) * ITEMS_PER_PAGE;
        int endIndex = Math.min(startIndex + ITEMS_PER_PAGE, sorted.size());

        for (int i = startIndex; i < endIndex; i++) {
            AppealService.Appeal appeal = sorted.get(i);
            String name = appeal.targetUuid() != null
                    ? data.names().getOrDefault(appeal.targetUuid(), "Unknown")
                    : "Unknown";
            PlayerProfile profile = appeal.targetUuid() != null
                    ? data.profiles().get(appeal.targetUuid())
                    : null;
            int slot = i - startIndex;
            inv.setItem(slot, createAppealItem(appeal, name, profile));
            holder.setAppealAt(slot, appeal.id());
        }

        if (sorted.isEmpty()) {
            inv.setItem(22, createInfolessItem(Material.BARRIER, "gui.appeals.empty"));
        }

        inv.setItem(45, currentPage > 1 ? createNavItem("gui.nav-previous") : createFiller());
        inv.setItem(53, currentPage < maxPage ? createNavItem("gui.nav-next") : createFiller());

        viewer.openInventory(inv);
    }

    private ItemStack createAppealItem(AppealService.Appeal appeal, String name, PlayerProfile profile) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        if (meta != null) {
            if (profile != null) {
                try {
                    meta.setOwnerProfile(profile);
                } catch (Exception ignored) {
                }
            }

            meta.displayName(locale.getMessage("gui.appeals.item-name",
                            Placeholder.unparsed("player", name))
                    .decoration(TextDecoration.ITALIC, false));

            Component statusComponent = statusComponent(appeal.status());

            String message = appeal.message() == null ? "" : appeal.message();
            String shortMessage = message.length() > 40 ? message.substring(0, 40) + "..." : message;

            TagResolver placeholders = TagResolver.builder()
                    .resolver(Placeholder.unparsed("player", name))
                    .resolver(Placeholder.component("status", statusComponent))
                    .resolver(Placeholder.unparsed("message", shortMessage))
                    .resolver(Placeholder.unparsed("date", TimeUtil.formatDate(appeal.createdAt())))
                    .resolver(Placeholder.unparsed("id", String.valueOf(appeal.id())))
                    .build();

            meta.lore(locale.getMessageList("gui.appeals.item-lore", placeholders));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        }
        return head;
    }

    private Component statusComponent(String status) {
        if (AppealService.STATUS_APPROVED.equalsIgnoreCase(status)) {
            return locale.getMessage("gui.appeals.status-approved");
        }
        if (AppealService.STATUS_DENIED.equalsIgnoreCase(status)) {
            return locale.getMessage("gui.appeals.status-denied");
        }
        return locale.getMessage("gui.appeals.status-pending");
    }

    public void openAppealDetail(Player viewer, AppealService.Appeal appeal, String appealerName, int returnPage) {
        if (viewer == null) return;
        openAppealDetail(viewer.getUniqueId(), appeal, appealerName, returnPage);
    }

    private void openAppealDetail(UUID viewerId,
                                  AppealService.Appeal appeal,
                                  String appealerName,
                                  int returnPage) {
        CompletableFuture<Optional<Punishment>> muteFuture = appeal.targetUuid() != null
                ? plugin.getPunishmentService().getActiveMute(appeal.targetUuid())
                : CompletableFuture.completedFuture(Optional.empty());
        CompletableFuture<PlayerProfile> profileFuture = appeal.targetUuid() != null
                ? GuiContext.captureProfile(plugin, appeal.targetUuid(), appealerName)
                : CompletableFuture.completedFuture(null);

        CompletableFuture.allOf(muteFuture, profileFuture).whenComplete((ignored, throwable) -> {
            if (throwable != null) {
                plugin.getLogger().warning("Failed to prepare appeal detail: " + throwable.getMessage());
                plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) ->
                        liveViewer.sendMessage(locale.getMessage("errors.database-error")));
                return;
            }

            plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) ->
                    showAppealDetail(liveViewer, appeal, appealerName, returnPage,
                            muteFuture.join(), profileFuture.join()));
        });
    }

    private void showAppealDetail(Player viewer,
                                   AppealService.Appeal appeal,
                                   String appealerName,
                                   int returnPage,
                                   Optional<Punishment> muteOpt,
                                   PlayerProfile profile) {
        AppealDetailHolder holder = new AppealDetailHolder(viewer.getUniqueId(), appeal, appealerName, returnPage);
        Component title = locale.getMessage("gui.appeals.detail-title",
                Placeholder.unparsed("player", appealerName));
        Inventory inv = Bukkit.createInventory(holder, 36, title);

        inv.setItem(11, createPersonHead(appeal.targetUuid(), appealerName, profile));
        inv.setItem(13, createInfoBook(appeal, muteOpt.orElse(null)));
        inv.setItem(20, createActionItem(Material.LIME_DYE, "gui.appeals.action-approve"));
        inv.setItem(24, createActionItem(Material.RED_DYE, "gui.appeals.action-deny"));
        inv.setItem(18, createNavItem("gui.appeals.back"));

        viewer.openInventory(inv);
    }

    private ItemStack createPersonHead(UUID uuid, String name, PlayerProfile profile) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        if (meta != null) {
            if (profile != null) {
                try {
                    meta.setOwnerProfile(profile);
                } catch (Exception ignored) {
                }
            }
            meta.displayName(locale.getMessage("gui.appeals.head-name",
                    Placeholder.unparsed("player", name)).decoration(TextDecoration.ITALIC, false));
        }
        return head;
    }

    private ItemStack createInfoBook(AppealService.Appeal appeal, Punishment mute) {
        ItemStack book = new ItemStack(Material.BOOK);
        ItemMeta meta = book.getItemMeta();
        meta.displayName(locale.getMessage("gui.appeals.info-name").decoration(TextDecoration.ITALIC, false));

        List<Component> lore = new ArrayList<>();
        lore.add(locale.getMessage("gui.appeals.info-id",
                Placeholder.unparsed("id", String.valueOf(appeal.id()))));
        if (mute != null) {
            lore.add(locale.getMessage("gui.appeals.info-mute-reason",
                    Placeholder.unparsed("reason", mute.getReason() != null ? mute.getReason() : "-"),
                    Placeholder.unparsed("id", mute.getPunishmentId() != null ? mute.getPunishmentId() : "-")));
        } else {
            lore.add(locale.getMessage("gui.appeals.info-mute-none"));
        }
        String message = appeal.message() == null ? "" : appeal.message();
        if (message.isEmpty()) {
            lore.add(locale.getMessage("gui.appeals.info-message-line", Placeholder.unparsed("message", "-")));
        } else {
            for (String line : wrap(message, 30)) {
                lore.add(locale.getMessage("gui.appeals.info-message-line", Placeholder.unparsed("message", line)));
            }
        }
        lore.add(locale.getMessage("gui.appeals.info-date",
                Placeholder.unparsed("date", TimeUtil.formatDate(appeal.createdAt()))));
        lore.add(locale.getMessage("gui.appeals.info-status",
                Placeholder.unparsed("status", displayStatus(appeal.status()))));

        meta.lore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        book.setItemMeta(meta);
        return book;
    }

    private String displayStatus(String status) {
        if (status == null) return AppealService.STATUS_PENDING;
        return status.toUpperCase();
    }

    private static List<String> wrap(String text, int width) {
        List<String> lines = new ArrayList<>();
        for (String paragraph : text.split("\n")) {
            String remaining = paragraph;
            while (remaining.length() > width) {
                int cut = remaining.lastIndexOf(' ', width);
                if (cut <= 0) cut = width;
                lines.add(remaining.substring(0, cut));
                remaining = remaining.substring(cut).trim();
            }
            if (!remaining.isEmpty() || lines.isEmpty()) lines.add(remaining);
        }
        return lines;
    }

    public void handleListClick(Player player, AppealsListHolder holder, int slot, ItemStack item) {
        if (item == null) return;
        UUID viewerId = player.getUniqueId();
        if (slot == 45 && item.getType() == Material.ARROW) {
            openAppealsGui(player, holder.getPage() - 1);
            return;
        }
        if (slot == 53 && item.getType() == Material.ARROW) {
            openAppealsGui(player, holder.getPage() + 1);
            return;
        }
        if (slot >= 0 && slot < 45 && item.getType() == Material.PLAYER_HEAD) {
            Integer appealId = holder.getAppealIdAt(slot);
            if (appealId == null) return;
            plugin.getAppealService().getAppeals().whenComplete((appeals, throwable) -> {
                if (throwable != null) {
                    plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) ->
                            liveViewer.sendMessage(locale.getMessage("errors.database-error")));
                    return;
                }

                plugin.getSchedulerAdapter().runTaskForPlayer(viewerId, (Player liveViewer) -> {
                    AppealService.Appeal found = null;
                    for (AppealService.Appeal appeal : appeals) {
                        if (appeal.id() == appealId) {
                            found = appeal;
                            break;
                        }
                    }
                    if (found == null) {
                        liveViewer.sendMessage(locale.getMessage("gui.appeals.appeal-not-found"));
                        openAppealsGui(liveViewer, holder.getPage());
                        return;
                    }

                    AppealService.Appeal selected = found;
                    CompletableFuture<String> nameFuture = selected.targetUuid() != null
                            ? plugin.getStorage().getLastKnownName(selected.targetUuid())
                            : CompletableFuture.completedFuture("Unknown");
                    nameFuture.whenComplete((name, nameError) ->
                            openAppealDetail(viewerId, selected,
                                    name != null && !name.isBlank() ? name : "Unknown",
                                    holder.getPage()));
                });
            });
        }
    }

    public void handleDetailClick(Player player, AppealDetailHolder holder, int slot, ItemStack item) {
        if (item == null) return;

        switch (slot) {
            case 18 -> openAppealsGui(player, holder.getReturnPage());
            case 20 -> review(player, holder, true);
            case 24 -> review(player, holder, false);
            default -> { }
        }
    }

    private void review(Player staff, AppealDetailHolder holder, boolean approve) {
        AppealService.Appeal appeal = holder.getAppeal();
        UUID staffId = staff.getUniqueId();
        String staffName = staff.getName();

        if (!approve) {
            plugin.getAppealService().updateAppealStatus(appeal.id(), AppealService.STATUS_DENIED)
                    .whenComplete((updated, throwable) ->
                            plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
                                if (throwable != null || !Boolean.TRUE.equals(updated)) {
                                    liveStaff.sendMessage(locale.getMessage("gui.appeals.appeal-not-found"));
                                    openAppealsGui(liveStaff, holder.getReturnPage());
                                    return;
                                }
                                liveStaff.sendMessage(locale.getMessage("appeals.denied-staff",
                                        Placeholder.unparsed("player", holder.getAppealerName())));
                                notifyPlayer(appeal.targetUuid(), "appeals.denied-player-notify");
                                finishReview(liveStaff, appeal, holder.getAppealerName(),
                                        holder.getReturnPage(), AppealService.STATUS_DENIED);
                            }));
            return;
        }

        UUID targetUuid = appeal.targetUuid();
        CompletableFuture<Boolean> unmuteFuture;
        if (targetUuid != null) {
            unmuteFuture = plugin.getStorage().getLastKnownName(targetUuid).thenCompose(latestName -> {
                String targetName = (latestName != null && !latestName.isBlank())
                        ? latestName : holder.getAppealerName();
                return plugin.getPunishmentService().unmutePlayer(targetName, staffId, staffName);
            });
        } else {
            unmuteFuture = plugin.getPunishmentService().unmutePlayer(
                    holder.getAppealerName(), staffId, staffName);
        }

        // Resolve the punishment first. A failed unmute must leave the appeal
        // pending so staff can retry instead of losing it as an approved case.
        unmuteFuture.whenComplete((unmuted, unmuteError) -> {
            if (unmuteError != null) {
                plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player viewer) -> {
                    viewer.sendMessage(locale.getMessage("errors.database-error"));
                    openAppealDetail(viewer, appeal, holder.getAppealerName(), holder.getReturnPage());
                });
                return;
            }

            plugin.getAppealService().updateAppealStatus(appeal.id(), AppealService.STATUS_APPROVED)
                    .whenComplete((updated, statusError) ->
                            plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player viewer) -> {
                                if (statusError != null || !Boolean.TRUE.equals(updated)) {
                                    viewer.sendMessage(locale.getMessage("errors.database-error"));
                                    openAppealDetail(viewer, appeal, holder.getAppealerName(), holder.getReturnPage());
                                    return;
                                }
                                String targetName = holder.getAppealerName();
                                if (!Boolean.TRUE.equals(unmuted)) {
                                    viewer.sendMessage(locale.getMessage("appeals.approved-no-mute",
                                            Placeholder.unparsed("player", targetName)));
                                } else {
                                    viewer.sendMessage(locale.getMessage("appeals.approved-staff",
                                            Placeholder.unparsed("player", targetName)));
                                    notifyPlayer(appeal.targetUuid(), "appeals.approved-player-notify");
                                }
                                finishReview(viewer, appeal, targetName,
                                        holder.getReturnPage(), AppealService.STATUS_APPROVED);
                            }));
        });
    }

    private void finishReview(Player staff, AppealService.Appeal appeal, String appealerName, int returnPage, String newStatus) {
        AppealService.Appeal updated = new AppealService.Appeal(
                appeal.id(), appeal.punishmentId(), appeal.targetUuid(), appeal.message(), appeal.createdAt(), newStatus);
        openAppealDetail(staff, updated, appealerName, returnPage);
    }

    private void notifyPlayer(UUID targetUuid, String localeKey) {
        if (targetUuid == null) return;
        plugin.getSchedulerAdapter().runTaskForPlayer(targetUuid, (Player player) ->
                player.sendMessage(locale.getMessage(localeKey)));
    }

    private ItemStack createActionItem(Material material, String nameKey) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(locale.getMessage(nameKey).decoration(TextDecoration.ITALIC, false));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createNavItem(String localeKey) {
        ItemStack item = new ItemStack(Material.ARROW);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(locale.getMessage(localeKey).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createFiller() {
        ItemStack item = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(" "));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createInfolessItem(Material material, String nameKey) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(locale.getMessage(nameKey).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    private record AppealListData(
            List<AppealService.Appeal> appeals,
            Map<UUID, String> names,
            Map<UUID, PlayerProfile> profiles
    ) {
        private static AppealListData of(
                List<AppealService.Appeal> appeals,
                Map<UUID, CompletableFuture<String>> names,
                Map<UUID, CompletableFuture<PlayerProfile>> profiles) {
            return new AppealListData(appeals, completedValues(names), completedValues(profiles));
        }

        private static <V> Map<UUID, V> completedValues(Map<UUID, CompletableFuture<V>> futures) {
            Map<UUID, V> values = new HashMap<>();
            futures.forEach((uuid, future) -> {
                if (future.isDone() && !future.isCompletedExceptionally()) {
                    values.put(uuid, future.join());
                }
            });
            return values;
        }
    }
}
