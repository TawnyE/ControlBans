package ret.tawny.controlbans.commands.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.menus.ControlBansHolder;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.OffenceTierAccess;
import ret.tawny.controlbans.services.EscalationService;
import ret.tawny.controlbans.services.OffenceAccessService;
import ret.tawny.controlbans.services.PlayerResolver;
import ret.tawny.controlbans.ui.DialogTheme;
import ret.tawny.controlbans.ui.MenuManager;
import ret.tawny.controlbans.ui.PunishUi;
import ret.tawny.controlbans.ui.menu.MenuDefinition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.Function;

/**
 * Inventory fallback for the /punish flow (also used on servers without the
 * Paper dialog API).
 *
 * <p>Three screens, mirroring the dialog UI:</p>
 * <ol>
 *   <li><b>CATEGORY</b> — the offence categories</li>
 *   <li><b>OFFENCES</b> — the offences of the chosen category</li>
 *   <li><b>TIERS</b> — the escalation ladder of the chosen offence</li>
 * </ol>
 *
 * <p>Every part of the layout comes from {@code menu.yml}: the screen sizes,
 * the slots the buttons sit in, the control buttons and which parts of the
 * information are shown. The buttons themselves always come from the offence
 * taxonomy in {@code offences.yml}.</p>
 *
 * <p>Player heads are rendered as real head items; the 1.21.9+ inline sprites
 * have no inventory equivalent, so the configured material is used there.</p>
 */
public class PunishGuiManager implements PunishUi {

    public enum Screen { CATEGORY, OFFENCES, TIERS }

    public static class PunishHolder extends ControlBansHolder {
        private final PlayerResolver.TargetSnapshot target;
        private final Screen screen;
        private final String categoryId;
        private final String offenceId;
        private final int page;
        private final String[] entryIds; // slot -> id (OFFENCES / TIERS screens only)
        private final int[] entryIndices; // slot -> tier index (TIERS screen only)
        private final OffenceTierAccess[] tierAccess; // slot -> what the viewer may do (TIERS screen only)
        private final Map<String, Integer> controlSlots; // control name -> slot
        private final UUID viewerUuid;

        public PunishHolder(PlayerResolver.TargetSnapshot target, Screen screen, String categoryId, String offenceId,
                            int page, String[] entryIds, int[] entryIndices, UUID viewerUuid) {
            this(target, screen, categoryId, offenceId, page, entryIds, entryIndices, null,
                    Map.of(), viewerUuid);
        }

        public PunishHolder(PlayerResolver.TargetSnapshot target, Screen screen, String categoryId, String offenceId,
                            int page, String[] entryIds, int[] entryIndices, OffenceTierAccess[] tierAccess,
                            UUID viewerUuid) {
            this(target, screen, categoryId, offenceId, page, entryIds, entryIndices, tierAccess,
                    Map.of(), viewerUuid);
        }

        public PunishHolder(PlayerResolver.TargetSnapshot target, Screen screen, String categoryId, String offenceId,
                            int page, String[] entryIds, int[] entryIndices, OffenceTierAccess[] tierAccess,
                            Map<String, Integer> controlSlots, UUID viewerUuid) {
            this.target = target;
            this.screen = screen;
            this.categoryId = categoryId;
            this.offenceId = offenceId;
            this.page = page;
            this.entryIds = entryIds;
            this.entryIndices = entryIndices;
            this.tierAccess = tierAccess;
            this.controlSlots = controlSlots == null ? Map.of() : Map.copyOf(controlSlots);
            this.viewerUuid = viewerUuid;
        }

        public PlayerResolver.TargetSnapshot getTarget() { return target; }
        public Screen getScreen() { return screen; }
        public String getCategoryId() { return categoryId; }
        public String getOffenceId() { return offenceId; }
        public int getPage() { return page; }

        public String getEntryIdAt(int slot) {
            return entryIds != null && slot >= 0 && slot < entryIds.length ? entryIds[slot] : null;
        }

        /** The tier index behind a slot (TIERS screen only), or {@code -1}. */
        public int getEntryIndexAt(int slot) {
            return entryIndices != null && slot >= 0 && slot < entryIndices.length ? entryIndices[slot] : -1;
        }

        /**
         * Whether the tier behind a slot cannot be used at all by the staff
         * member looking at it.
         *
         * <p>This is tracked explicitly instead of being derived from the item
         * material: the ban icon is a {@link Material#BARRIER}, so a perfectly
         * legal ban tier looks exactly like a locked one.</p>
         */
        public boolean isEntryLockedAt(int slot) {
            OffenceTierAccess access = getTierAccessAt(slot);
            return access != null && access.locked();
        }

        /** What the staff member may do with the tier behind a slot. */
        public OffenceTierAccess getTierAccessAt(int slot) {
            return tierAccess != null && slot >= 0 && slot < tierAccess.length ? tierAccess[slot] : null;
        }

        /** The slot of a control button ("back", "close", "previous", "next"). */
        public Integer getControlSlot(String name) {
            return controlSlots.get(name);
        }

        /** Whether the given slot holds the given control button. */
        public boolean isControlSlot(int slot, String name) {
            Integer controlSlot = controlSlots.get(name);
            return controlSlot != null && controlSlot == slot;
        }

        @Override
        public UUID getViewerUuid() { return viewerUuid; }

        @Override
        public MenuType getMenuType() { return MenuType.PUNISH; }
    }

    /**
     * @deprecated the layout is configured in {@code menu.yml}; this is only
     *             the default number of entries per page.
     */
    @Deprecated
    public static final int ENTRIES_PER_PAGE = 45;

    private final ControlBansPlugin plugin;

    public PunishGuiManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    private EscalationService.Catalogue catalogue() {
        return plugin.getEscalationService().getCatalogue();
    }

    private DialogTheme theme() {
        DialogTheme theme = plugin.getDialogTheme();
        return theme != null ? theme : new DialogTheme(plugin);
    }

    private MenuManager menu() {
        MenuManager menu = plugin.getMenuManager();
        return menu != null ? menu : new MenuManager(plugin);
    }

    // ------------------------------------------------------------------
    // Screen 1 — categories
    // ------------------------------------------------------------------

    /** Temporary compatibility overload for the command-layer migration. */
    @Deprecated
    public void openCategorySelect(Player staff, OfflinePlayer target) {
        openCategorySelect(staff, snapshot(target));
    }

    @Override
    public void openCategorySelect(Player viewer, PlayerResolver.TargetSnapshot target) {
        if (viewer == null || target == null) return;
        plugin.getSchedulerAdapter().runTaskForPlayer(viewer.getUniqueId(), (Player staff) -> {
        DialogTheme theme = theme();
        MenuDefinition definition = menu().definition();
        MenuDefinition.Screen screen = definition.categories();
        String targetName = target.name();

        List<OffenceCategory> categories = new ArrayList<>();
        for (OffenceCategory category : catalogue().categories()) {
            if (!category.isVisible()) continue;
            if (menu().isCategoryHidden(category)) continue;
            if (!hasEntryPermission(staff, menu().categoryPermission(category))) continue;
            categories.add(category);
        }

        if (categories.isEmpty()) {
            staff.sendMessage(theme.message("gui.punish-theme.no-offences"));
            return;
        }

        Component title = screenTitle(theme, screen, "gui.punish-theme.category-title",
                Placeholder.unparsed("player", escapeTags(targetName)));

        Map<OffenceCategory, Integer> placement = place(screen, categories,
                category -> definition.categoryOverride(category.id()));

        String[] categoryIds = new String[54];
        Map<Integer, ItemStack> entries = new LinkedHashMap<>();
        for (OffenceCategory category : categories) {
            Integer slot = placement.get(category);
            if (slot == null) continue;
            categoryIds[slot] = category.id();
            entries.put(slot, createCategoryItem(theme, category, visibleOffenceCount(staff, category)));
        }

        Map<String, Integer> controlSlots = controlSlots(definition, screen);
        Inventory inv = Bukkit.createInventory(
                new PunishHolder(target, Screen.CATEGORY, null, null, 1, categoryIds, null,
                        null, controlSlots, staff.getUniqueId()), screen.size(), title);

        entries.forEach(inv::setItem);
        addControls(inv, theme, definition, screen, controlSlots, null);
        fill(inv, screen.size(), definition.appearance().filler(), definition.appearance().fillerName());

        staff.openInventory(inv);
        });
    }

    // ------------------------------------------------------------------
    // Screen 2 — offences
    // ------------------------------------------------------------------

    /** Temporary compatibility overload for the command-layer migration. */
    @Deprecated
    public void openOffenceSelect(Player staff, OfflinePlayer target, String categoryId) {
        openOffenceSelect(staff, snapshot(target), categoryId, 1);
    }

    /** Temporary compatibility overload for the command-layer migration. */
    @Deprecated
    public void openOffenceSelect(Player staff, OfflinePlayer target, String categoryId, int page) {
        openOffenceSelect(staff, snapshot(target), categoryId, page);
    }

    @Override
    public void openOffenceSelect(Player viewer, PlayerResolver.TargetSnapshot target, String categoryId) {
        openOffenceSelect(viewer, target, categoryId, 1);
    }

    public void openOffenceSelect(Player viewer, PlayerResolver.TargetSnapshot target, String categoryId, int page) {
        if (viewer == null || target == null) return;
        plugin.getSchedulerAdapter().runTaskForPlayer(viewer.getUniqueId(), (Player staff) -> {
        DialogTheme theme = theme();
        MenuDefinition definition = menu().definition();
        MenuDefinition.Screen screen = definition.offences();
        String targetName = target.name();

        Optional<OffenceCategory> categoryOpt = catalogue().categories().stream()
                .filter(category -> category.id().equalsIgnoreCase(categoryId))
                .findFirst();
        if (categoryOpt.isEmpty()) {
            staff.sendMessage(theme.message("gui.punish-theme.no-offences"));
            return;
        }
        OffenceCategory category = categoryOpt.get();
        if (!hasEntryPermission(staff, menu().categoryPermission(category))) {
            staff.sendMessage(plugin.getLocaleManager().getMessage("gui.punish.no-permission-action"));
            return;
        }

        List<Offence> offences = new ArrayList<>();
        for (Offence offence : catalogue().inCategory(category.id())) {
            if (!offence.isVisible()) continue;
            if (menu().isOffenceHidden(offence)) continue;
            if (!hasEntryPermission(staff, menu().offencePermission(offence))) continue;
            offences.add(offence);
        }

        if (offences.isEmpty()) {
            staff.sendMessage(theme.message("gui.punish-theme.no-offences"));
            return;
        }

        Component title = screenTitle(theme, screen, "gui.punish-theme.offence-title",
                Placeholder.unparsed("player", escapeTags(targetName)),
                Placeholder.component("category", MiniMessage.miniMessage()
                        .deserialize(theme.applyThemeTags(category.name()))));

        // Entries with a fixed slot always sit on the first page, the rest
        // follow in the order of the taxonomy.
        List<Offence> ordered = orderByFixedSlot(offences,
                offence -> definition.offenceOverride(offence.id()));

        int pageSize = Math.max(1, slotPool(screen).size());
        int maxPage = Math.max(1, (ordered.size() + pageSize - 1) / pageSize);
        final int safePage = Math.max(1, Math.min(page, maxPage));
        int start = (safePage - 1) * pageSize;
        List<Offence> pageEntries = ordered.subList(Math.min(start, ordered.size()),
                Math.min(start + pageSize, ordered.size()));

        Map<Offence, Integer> placement = place(screen, pageEntries,
                offence -> definition.offenceOverride(offence.id()));

        String[] offenceIds = new String[54];
        Map<Integer, ItemStack> entries = new LinkedHashMap<>();
        for (Offence offence : pageEntries) {
            Integer slot = placement.get(offence);
            if (slot == null) continue;
            offenceIds[slot] = offence.id();
            entries.put(slot, createOffenceItem(staff, theme, offence));
        }

        final boolean hasPrev = safePage > 1;
        final boolean hasNext = safePage < maxPage;
        Map<String, Integer> controlSlots = controlSlots(definition, screen);

        Inventory inv = Bukkit.createInventory(
                new PunishHolder(target, Screen.OFFENCES, category.id(), null, safePage,
                        offenceIds, null, null, controlSlots, staff.getUniqueId()), screen.size(), title);

        entries.forEach(inv::setItem);
        addControls(inv, theme, definition, screen, controlSlots, null);
        if (hasPrev) {
            Integer slot = controlSlots.get("previous");
            if (slot != null) inv.setItem(slot, createControlItem(theme, "previous", "prev",
                    "nav-previous", null));
        }
        if (hasNext) {
            Integer slot = controlSlots.get("next");
            if (slot != null) inv.setItem(slot, createControlItem(theme, "next", "next",
                    "nav-next", null));
        }
        fill(inv, screen.size(), definition.appearance().filler(), definition.appearance().fillerName());

        staff.openInventory(inv);
        });
    }

    // ------------------------------------------------------------------
    // Screen 3 — tiers
    // ------------------------------------------------------------------

    /** Temporary compatibility overload for the command-layer migration. */
    @Deprecated
    public void openTierSelect(Player staff, OfflinePlayer target, String offenceId) {
        openTierSelect(staff, snapshot(target), offenceId);
    }

    @Override
    public void openTierSelect(Player viewer, PlayerResolver.TargetSnapshot target, String offenceId) {
        if (viewer == null || target == null) return;
        UUID staffId = viewer.getUniqueId();
        plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player staff) -> {
            Optional<Offence> offenceOpt = catalogue().byId(offenceId);
            if (offenceOpt.isEmpty()) {
                staff.sendMessage(theme().message("gui.punish-theme.no-offences"));
                return;
            }
            Offence offence = offenceOpt.get();
            Optional<OffenceCategory> categoryOpt = catalogue().categories().stream()
                    .filter(category -> category.id().equalsIgnoreCase(offence.categoryId()))
                    .findFirst();
            if (categoryOpt.isEmpty()) {
                staff.sendMessage(theme().message("gui.punish-theme.no-offences"));
                return;
            }
            if (!hasEntryPermission(staff, menu().categoryPermission(categoryOpt.get()))
                    || !hasEntryPermission(staff, menu().offencePermission(offence))) {
                staff.sendMessage(plugin.getLocaleManager().getMessage("gui.punish.no-permission-action"));
                return;
            }

            plugin.getEscalationService().resolveTier(target.uuid(), offence).whenComplete((resolution, throwable) -> {
                if (throwable != null) {
                    plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) ->
                            liveStaff.sendMessage(theme().message("gui.punish-theme.session-expired")));
                    return;
                }
                plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) ->
                        showTierInventory(liveStaff, target, offence, resolution));
            });
        });
    }

    private void showTierInventory(Player staff, PlayerResolver.TargetSnapshot target, Offence offence,
                                    EscalationService.TierResolution resolution) {
        DialogTheme theme = theme();
        MenuDefinition definition = menu().definition();
        MenuDefinition.Screen screen = definition.tiers();
        String targetName = target.name();

        Component title = screenTitle(theme, screen, "gui.punish-theme.tier-title",
                Placeholder.unparsed("player", escapeTags(targetName)),
                Placeholder.component("offence", MiniMessage.miniMessage()
                        .deserialize(theme.applyThemeTags(offence.name()))));

        List<Integer> tierIndexes = new ArrayList<>();
        for (int index = 0; index < offence.tiers().size(); index++) {
            if (menu().isTierHidden(offence, index)) continue;
            tierIndexes.add(index);
        }

        Map<Integer, Integer> placement = placeTiers(screen, tierIndexes,
                index -> definition.tierOverride(offence.id(), index));

        String[] tierIds = new String[54];
        int[] tierIndices = new int[54];
        OffenceTierAccess[] tierAccess = new OffenceTierAccess[54];
        java.util.Arrays.fill(tierIndices, -1);

        Map<Integer, ItemStack> entries = new LinkedHashMap<>();
        for (Map.Entry<Integer, Integer> entry : placement.entrySet()) {
            int index = entry.getValue();
            OffenceTier tier = offence.tierAt(index);
            boolean recommended = index == resolution.tierIndex();
            OffenceTierAccess access = accessFor(staff, tier);
            boolean locked = access.locked();
            tierIds[entry.getKey()] = offence.id();
            tierIndices[entry.getKey()] = index;
            tierAccess[entry.getKey()] = access;
            entries.put(entry.getKey(), createTierItem(theme, offence, tier, index, recommended, locked, resolution, access));
        }

        Map<String, Integer> controlSlots = controlSlots(definition, screen);
        Inventory inv = Bukkit.createInventory(
                new PunishHolder(target, Screen.TIERS, offence.categoryId(), offence.id(), 1,
                        tierIds, tierIndices, tierAccess, controlSlots, staff.getUniqueId()),
                screen.size(), title);

        entries.forEach(inv::setItem);
        addControls(inv, theme, definition, screen, controlSlots, offence.categoryId());
        fill(inv, screen.size(), definition.appearance().filler(), definition.appearance().fillerName());

        staff.openInventory(inv);
    }

    // ------------------------------------------------------------------
    // Layout helpers
    // ------------------------------------------------------------------

    /**
     * Places the entries of a screen.
     *
     * <p>An entry with a fixed slot keeps that slot; every other entry takes
     * the next free slot of the screen. Slots that belong to a control button
     * are never used for an entry.</p>
     */
    private <T> Map<T, Integer> place(MenuDefinition.Screen screen, List<T> entries,
                                      Function<T, MenuDefinition.Entry> overrides) {
        Map<T, Integer> result = new LinkedHashMap<>();
        Set<Integer> reserved = new LinkedHashSet<>(screen.controlSlots().values());

        for (T entry : entries) {
            MenuDefinition.Entry override = overrides.apply(entry);
            if (override == null || override.slot() == null) continue;
            int slot = override.slot();
            if (slot < 0 || slot >= screen.size()) continue;
            if (reserved.contains(slot)) continue;
            if (result.containsValue(slot)) continue;
            result.put(entry, slot);
        }

        for (T entry : entries) {
            if (result.containsKey(entry)) continue;
            for (Integer slot : slotPool(screen)) {
                if (result.containsValue(slot)) continue;
                result.put(entry, slot);
                break;
            }
        }
        return result;
    }

    /** The same, for the tiers of one offence (the tier index is the key). */
    private Map<Integer, Integer> placeTiers(MenuDefinition.Screen screen, List<Integer> tiers,
                                              Function<Integer, MenuDefinition.Entry> overrides) {
        Set<Integer> reserved = new LinkedHashSet<>(screen.controlSlots().values());
        Map<Integer, Integer> result = new LinkedHashMap<>();

        for (Integer tier : tiers) {
            MenuDefinition.Entry override = overrides.apply(tier);
            if (override == null || override.slot() == null) continue;
            int slot = override.slot();
            if (slot < 0 || slot >= screen.size()) continue;
            if (reserved.contains(slot)) continue;
            if (result.containsValue(slot)) continue;
            result.put(tier, slot);
        }
        for (Integer tier : tiers) {
            if (result.containsKey(tier)) continue;
            for (Integer slot : slotPool(screen)) {
                if (result.containsValue(slot)) continue;
                result.put(tier, slot);
                break;
            }
        }
        return result;
    }

    /** The slots of a screen that are available for entries. */
    private static List<Integer> slotPool(MenuDefinition.Screen screen) {
        Set<Integer> reserved = new LinkedHashSet<>(screen.controlSlots().values());
        List<Integer> pool = new ArrayList<>();
        for (Integer slot : screen.slots()) {
            if (slot == null || slot < 0 || slot >= screen.size()) continue;
            if (reserved.contains(slot)) continue;
            pool.add(slot);
        }
        return pool;
    }

    /** The entries with a fixed slot first, the rest in the taxonomy order. */
    private static <T> List<T> orderByFixedSlot(List<T> entries, Function<T, MenuDefinition.Entry> overrides) {
        List<T> fixed = new ArrayList<>();
        List<T> rest = new ArrayList<>();
        for (T entry : entries) {
            MenuDefinition.Entry override = overrides.apply(entry);
            if (override != null && override.slot() != null) {
                fixed.add(entry);
            } else {
                rest.add(entry);
            }
        }
        fixed.sort(java.util.Comparator.comparingInt(entry -> {
            MenuDefinition.Entry override = overrides.apply(entry);
            return override == null || override.slot() == null ? 0 : override.slot();
        }));
        List<T> ordered = new ArrayList<>(fixed);
        ordered.addAll(rest);
        return ordered;
    }

    /**
     * The control buttons of a screen.
     *
     * <p>A control is shown when it is enabled in {@code menu.yml} and the
     * screen has a slot for it.</p>
     */
    private static Map<String, Integer> controlSlots(MenuDefinition definition, MenuDefinition.Screen screen) {
        Map<String, Integer> slots = new LinkedHashMap<>();
        for (String name : List.of("back", "close", "previous", "next")) {
            if (!definition.controlEnabled(name)) continue;
            Integer slot = screen.controlSlot(name);
            if (slot == null) continue;
            if (slot < 0 || slot >= screen.size()) continue;
            slots.put(name, slot);
        }
        return slots;
    }

    /** Places the back and close buttons of a screen. */
    private void addControls(Inventory inv, DialogTheme theme, MenuDefinition definition,
                             MenuDefinition.Screen screen, Map<String, Integer> controlSlots,
                             String categoryId) {
        Integer closeSlot = controlSlots.get("close");
        if (closeSlot != null) {
            inv.setItem(closeSlot, createControlItem(theme, "close", "close", "close", "close-tooltip"));
        }
        Integer backSlot = controlSlots.get("back");
        if (backSlot != null) {
            inv.setItem(backSlot, createBackArrow(theme, categoryId));
        }
    }

    // ------------------------------------------------------------------
    // Item builders
    // ------------------------------------------------------------------

    /** The title of a screen: the menu override wins over the locale. */
    private Component screenTitle(DialogTheme theme, MenuDefinition.Screen screen, String localeKey,
                                  TagResolver... resolvers) {
        if (screen.title() != null) {
            return MiniMessage.miniMessage().deserialize(theme.applyThemeTags(screen.title()), resolvers);
        }
        return theme.message(localeKey, resolvers);
    }

    private ItemStack createCategoryItem(DialogTheme theme, OffenceCategory category, int offenceCount) {
        MenuDefinition.Resolved resolved = menu().resolveCategory(category);
        ItemStack item = buildIcon(resolved.icon(), resolved.head());
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(MiniMessage.miniMessage().deserialize(theme.applyThemeTags(resolved.name()))
                    .decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            if (resolved.description() != null && !resolved.description().isBlank()) {
                lore.add(theme.message("gui.punish-theme.preset-description",
                        Placeholder.component("description", theme.description(resolved.description())))
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (menu().definition().element("offence-count")) {
                lore.add(theme.message("gui.punish-theme.category-offence-count",
                        Placeholder.unparsed("count", String.valueOf(offenceCount)))
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (menu().definition().element("click-hint")) {
                lore.add(Component.empty());
                lore.add(theme.message("gui.punish-theme.preset-click-hint")
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack createOffenceItem(Player staff, DialogTheme theme, Offence offence) {
        MenuDefinition.Resolved resolved = menu().resolveOffence(offence);
        ItemStack item = buildIcon(resolved.icon(), resolved.head());
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(MiniMessage.miniMessage().deserialize(theme.applyThemeTags(resolved.name()))
                    .decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            if (resolved.description() != null && !resolved.description().isBlank()) {
                lore.add(theme.message("gui.punish-theme.preset-description",
                        Placeholder.component("description", theme.description(resolved.description())))
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (menu().definition().element("tier-ladder")) {
                StringJoiner ladder = new StringJoiner(" → ");
                for (OffenceTier tier : offence.tiers()) {
                    ladder.add(tier.describe());
                }
                lore.add(theme.message("gui.punish-theme.offence-tier-ladder",
                        Placeholder.unparsed("ladder", ladder.toString()))
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (menu().definition().element("click-hint")) {
                lore.add(Component.empty());
                lore.add(theme.message("gui.punish-theme.preset-click-hint")
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    private ItemStack createTierItem(DialogTheme theme, Offence offence, OffenceTier tier, int index,
                                      boolean recommended, boolean locked,
                                      EscalationService.TierResolution resolution,
                                      OffenceTierAccess access) {
        MenuDefinition definition = menu().definition();
        Material material = locked ? theme.icon("ban") : theme.icon(tierIconKey(tier));
        MenuDefinition.Entry override = definition.tierOverride(offence.id(), index);
        if (override != null && override.icon() != null) {
            material = override.icon();
        }
        ItemStack item = new ItemStack(material != null ? material : Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            String label = tier.label() != null && !tier.label().isBlank()
                    ? tier.label().replaceAll("<[^>]+>", "").trim()
                    : "Tier " + index;
            Component name = locked
                    ? theme.message("gui.punish-theme.tier-locked-label", Placeholder.unparsed("label", label))
                    : theme.message("gui.punish-theme.tier-label", Placeholder.unparsed("label", label));
            meta.displayName(name.decoration(TextDecoration.ITALIC, false));

            List<Component> lore = new ArrayList<>();
            lore.add(theme.message("gui.punish-theme.preset-actions-list",
                    Placeholder.unparsed("actions", tier.describe()))
                    .decoration(TextDecoration.ITALIC, false));
            if (recommended && !locked && definition.element("recommended-marker")) {
                lore.add(theme.message("gui.punish-theme.tier-recommended",
                        Placeholder.unparsed("count", String.valueOf(resolution.historyCount())))
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (access != null && definition.element("locked-marker")) {
                if (access.rankLocked()) {
                    lore.add(theme.message(locked
                                    ? "gui.punish-theme.tier-locked"
                                    : "gui.punish-theme.tier-skipped-rank",
                            Placeholder.unparsed("limit", access.rankLimit() != null ? access.rankLimit() : "unknown"))
                            .decoration(TextDecoration.ITALIC, false));
                }
                if (access.isPermissionBlocked()) {
                    lore.add(theme.message(locked
                                    ? "gui.punish-theme.tier-locked-permission"
                                    : "gui.punish-theme.tier-skipped-permission",
                            Placeholder.unparsed("permission", access.missingPermissionsText()))
                            .decoration(TextDecoration.ITALIC, false));
                }
            }
            if (definition.element("click-hint")) {
                lore.add(Component.empty());
                lore.add(theme.message("gui.punish-theme.preset-click-hint")
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    /**
     * What the staff member may do with the tier: the permission of every
     * punishment it applies and the duration their rank allows.
     */
    private OffenceTierAccess accessFor(Player staff, OffenceTier tier) {
        OffenceAccessService accessService = plugin.getOffenceAccessService();
        if (accessService == null) return OffenceTierAccess.unrestricted();
        return accessService.accessFor(staff, tier);
    }

    private String tierIconKey(OffenceTier tier) {
        if (tier.actions().isEmpty()) return "warn";
        ret.tawny.controlbans.model.PunishmentType type = tier.actions().get(0).type();
        return type.name().toLowerCase(java.util.Locale.ROOT);
    }

    private ItemStack buildIcon(Material material, String head) {
        if (head != null) {
            ItemStack stack = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof SkullMeta skull) {
                try {
                    skull.setOwnerProfile(Bukkit.createPlayerProfile(head));
                    stack.setItemMeta(meta);
                    return stack;
                } catch (Exception ignored) {
                    // Fall through to the plain material below.
                }
            }
        }
        return new ItemStack(material != null ? material : Material.PAPER);
    }

    /**
     * A control button (back, close, page arrows).
     *
     * @param control    the name of the control in {@code menu.yml}
     * @param iconKey    the theme icon used when the menu does not set one
     * @param localeKey  the locale key of the label
     * @param tooltipKey the locale key of the tooltip
     */
    private ItemStack createControlItem(DialogTheme theme, String control, String iconKey,
                                        String localeKey, String tooltipKey) {
        MenuDefinition.Control definition = menu().definition().control(control);
        Material material = definition != null && definition.icon() != null
                ? definition.icon()
                : theme.icon(iconKey);
        ItemStack item = new ItemStack(material != null ? material : Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            Component label = definition != null && definition.name() != null
                    ? MiniMessage.miniMessage().deserialize(theme.applyThemeTags(definition.name()))
                    : theme.message("gui.punish-theme." + localeKey);
            meta.displayName(label.decoration(TextDecoration.ITALIC, false));
            if (definition != null && definition.description() != null) {
                List<Component> lore = new ArrayList<>();
                lore.add(MiniMessage.miniMessage().deserialize(theme.applyThemeTags(definition.description()))
                        .decoration(TextDecoration.ITALIC, false));
                meta.lore(lore);
            } else if (tooltipKey != null) {
                List<Component> lore = new ArrayList<>();
                lore.add(theme.message("gui.punish-theme." + tooltipKey)
                        .decoration(TextDecoration.ITALIC, false));
                meta.lore(lore);
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    /**
     * The "back" arrow.
     *
     * @param categoryId the category the back arrow leads to, or {@code null}
     *                   when it leads back to the category screen
     */
    private ItemStack createBackArrow(DialogTheme theme, String categoryId) {
        MenuDefinition.Control definition = menu().definition().control("back");
        ItemStack item = new ItemStack(definition != null && definition.icon() != null
                ? definition.icon()
                : theme.icon("back"));
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            Component label;
            if (definition != null && definition.name() != null) {
                label = MiniMessage.miniMessage().deserialize(theme.applyThemeTags(definition.name()));
            } else if (categoryId == null) {
                label = theme.message("gui.punish-theme.back-categories");
            } else {
                label = theme.message("gui.punish-theme.back-offences",
                        Placeholder.component("category", categoryLabel(theme, categoryId)));
            }
            meta.displayName(label.decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            if (definition != null && definition.description() != null) {
                lore.add(MiniMessage.miniMessage().deserialize(theme.applyThemeTags(definition.description()))
                        .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(theme.message("gui.punish-theme.back-tooltip")
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    /** The display name of a category, used in the back arrow of the tier screen. */
    private Component categoryLabel(DialogTheme theme, String categoryId) {
        for (OffenceCategory category : catalogue().categories()) {
            if (category.id().equalsIgnoreCase(categoryId)) {
                return MiniMessage.miniMessage().deserialize(theme.applyThemeTags(category.name()));
            }
        }
        return Component.text(categoryId);
    }

    private void fill(Inventory inv, int size, Material glass, String fillerName) {
        if (glass == null) return;
        ItemStack filler = new ItemStack(glass);
        ItemMeta meta = filler.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(fillerName == null ? " " : fillerName));
            filler.setItemMeta(meta);
        }
        for (int i = 0; i < size; i++) {
            if (inv.getItem(i) == null) inv.setItem(i, filler);
        }
    }

    private static boolean hasEntryPermission(Player staff, String permission) {
        return permission == null || permission.isEmpty() || staff.hasPermission(permission);
    }

    private int visibleOffenceCount(Player staff, OffenceCategory category) {
        int count = 0;
        for (Offence offence : catalogue().inCategory(category.id())) {
            if (!offence.isVisible()) continue;
            if (menu().isOffenceHidden(offence)) continue;
            if (!hasEntryPermission(staff, menu().offencePermission(offence))) continue;
            count++;
        }
        return count;
    }

    private static PlayerResolver.TargetSnapshot snapshot(OfflinePlayer target) {
        if (target == null) return null;
        return new PlayerResolver.TargetSnapshot(target.getUniqueId(), target.getName());
    }

    private static String escapeTags(String input) {
        if (input == null) return "Unknown";
        return input.replace("<", "\\<");
    }
}
