package ret.tawny.controlbans.ui.dialog;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.OffenceTierAccess;
import ret.tawny.controlbans.services.EscalationService;
import ret.tawny.controlbans.services.OffenceAccessService;
import ret.tawny.controlbans.services.PlayerResolver;
import ret.tawny.controlbans.ui.DialogTheme;
import ret.tawny.controlbans.ui.MenuManager;
import ret.tawny.controlbans.ui.PunishSession;
import ret.tawny.controlbans.ui.PunishUi;
import ret.tawny.controlbans.ui.PunishUiManager;
import ret.tawny.controlbans.ui.menu.MenuDefinition;
import ret.tawny.controlbans.util.ServerVersion;
import ret.tawny.controlbans.util.SpriteRef;
import ret.tawny.controlbans.util.SpriteSupport;
import ret.tawny.controlbans.util.VanillaSprites;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.UUID;

/**
 * The /punish UI implemented with Paper 1.21.6+ dialogs.
 *
 * <p>The flow mirrors the inventory fallback and has three screens:</p>
 * <ol>
 *   <li><b>Category</b> — one button per offence category</li>
 *   <li><b>Offence</b> — one button per offence of that category</li>
 *   <li><b>Tier</b> — one button per step of the offence's escalation ladder</li>
 * </ol>
 *
 * <p>The tier that fits the target's own history is marked as recommended, and
 * tiers that exceed the staff member's rank limit are locked — the button is
 * styled differently and refuses to apply the punishment.</p>
 *
 * <p>On Minecraft 1.21.9+ the buttons can carry an inline <b>item sprite</b>
 * or an inline <b>player head</b>. Both are drawn with Adventure's object
 * component; on older servers they are silently replaced by the configured
 * Bukkit material.</p>
 *
 * <p><b>This class must never be class-loaded on servers without the dialog
 * API</b> — it is instantiated reflectively by {@link PunishUiManager} only
 * after the {@code io.papermc.paper.dialog.Dialog} probe succeeds.</p>
 */
public class DialogPunishUi implements PunishUi {

    private static final String NOTES_INPUT_KEY = "cb_notes";

    private final ControlBansPlugin plugin;

    public DialogPunishUi(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    private DialogTheme theme() {
        DialogTheme theme = plugin.getDialogTheme();
        return theme != null ? theme : new DialogTheme(plugin);
    }

    private MenuManager menu() {
        MenuManager menu = plugin.getMenuManager();
        return menu != null ? menu : new MenuManager(plugin);
    }

    private MenuDefinition definition() {
        return menu().definition();
    }

    private int buttonWidth() {
        return definition().dialog().buttonWidth();
    }

    private int iconSize() {
        return definition().dialog().iconSize();
    }

    private int columns() {
        return definition().dialog().columns();
    }

    private EscalationService.Catalogue catalogue() {
        return plugin.getEscalationService().getCatalogue();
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
        EscalationService.Catalogue catalogue = catalogue();
        MenuDefinition definition = definition();
        MenuDefinition.Screen screen = definition.categories();

        List<OffenceCategory> categories = new ArrayList<>();
        for (OffenceCategory category : catalogue.categories()) {
            if (!category.isVisible()) {
                continue;
            }
            if (menu().isCategoryHidden(category)) {
                continue;
            }
            if (!hasEntryPermission(staff, menu().categoryPermission(category))) {
                continue;
            }
            categories.add(category);
        }

        if (categories.isEmpty()) {
            staff.sendMessage(theme.message("gui.punish-theme.no-offences"));
            return;
        }

        Component title = screenTitle(theme, screen, "gui.punish-theme.category-title",
                Placeholder.unparsed("player", targetName(target)));
        Component body = screenBody(theme, screen, "gui.punish-theme.category-body");

        List<ActionButton> buttons = new ArrayList<>();
        for (OffenceCategory category : categories) {
            MenuDefinition.Resolved resolved = menu().resolveCategory(category);
            Component label = decorate(theme, resolved.name(), resolved.sprite(), resolved.head());
            Component tooltip = categoryTooltip(theme, resolved, visibleOffenceCount(staff, category));
            buttons.add(ActionButton.builder(label)
                    .tooltip(tooltip)
                    .width(buttonWidth())
                    .action(customClick((view, audience) -> chooseCategory(audience, target, category.id())))
                    .build());
        }

        List<DialogBody> bodyParts = new ArrayList<>();
        bodyParts.add(DialogBody.plainMessage(body));

        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(title)
                        .canCloseWithEscape(true)
                        .body(bodyParts)
                        .build())
                .type(DialogType.multiAction(buttons)
                        .columns(columns())
                        .build()));

        staff.showDialog(dialog);
        });
    }

    // ------------------------------------------------------------------
    // Screen 2 — offences
    // ------------------------------------------------------------------

    /** Temporary compatibility overload for the command-layer migration. */
    @Deprecated
    public void openOffenceSelect(Player staff, OfflinePlayer target, String categoryId) {
        openOffenceSelect(staff, snapshot(target), categoryId);
    }

    @Override
    public void openOffenceSelect(Player viewer, PlayerResolver.TargetSnapshot target, String categoryId) {
        if (viewer == null || target == null) return;
        plugin.getSchedulerAdapter().runTaskForPlayer(viewer.getUniqueId(), (Player staff) -> {
        DialogTheme theme = theme();
        EscalationService.Catalogue catalogue = catalogue();
        MenuDefinition definition = definition();
        MenuDefinition.Screen screen = definition.offences();

        Optional<OffenceCategory> categoryOpt = catalogue.categories().stream()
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
        for (Offence offence : catalogue.inCategory(category.id())) {
            if (!offence.isVisible()) {
                continue;
            }
            if (menu().isOffenceHidden(offence)) {
                continue;
            }
            if (!hasEntryPermission(staff, menu().offencePermission(offence))) {
                continue;
            }
            offences.add(offence);
        }

        if (offences.isEmpty()) {
            staff.sendMessage(theme.message("gui.punish-theme.no-offences"));
            return;
        }

        Component categoryLabel = MiniMessage.miniMessage().deserialize(theme.applyThemeTags(category.name()));
        Component title = screenTitle(theme, screen, "gui.punish-theme.offence-title",
                Placeholder.unparsed("player", targetName(target)),
                Placeholder.component("category", categoryLabel));
        Component body = screenBody(theme, screen, "gui.punish-theme.offence-body");

        List<ActionButton> buttons = new ArrayList<>();
        for (Offence offence : offences) {
            MenuDefinition.Resolved resolved = menu().resolveOffence(offence);
            Component label = decorate(theme, resolved.name(), resolved.sprite(), resolved.head());
            Component tooltip = offenceTooltip(theme, resolved, offence);
            buttons.add(ActionButton.builder(label)
                    .tooltip(tooltip)
                    .width(buttonWidth())
                    .action(customClick((view, audience) -> chooseOffence(audience, target, offence.id())))
                    .build());
        }

        List<DialogBody> bodyParts = new ArrayList<>();
        bodyParts.add(categoryIconBody(theme, category));
        bodyParts.add(DialogBody.plainMessage(body));

        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(title)
                        .canCloseWithEscape(true)
                        .body(bodyParts)
                        .build())
                .type(DialogType.multiAction(buttons)
                        .exitAction(backToCategories(theme, target))
                        .columns(columns())
                        .build()));

        staff.showDialog(dialog);
        });
    }

    // ------------------------------------------------------------------
    // Screen 3 — escalation tiers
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
            DialogTheme theme = theme();
            Optional<Offence> offenceOpt = catalogue().byId(offenceId);
            if (offenceOpt.isEmpty()) {
                staff.sendMessage(theme.message("gui.punish-theme.no-offences"));
                return;
            }
            Offence offence = offenceOpt.get();
            Optional<OffenceCategory> categoryOpt = catalogue().categories().stream()
                    .filter(category -> category.id().equalsIgnoreCase(offence.categoryId()))
                    .findFirst();
            if (categoryOpt.isEmpty()) {
                staff.sendMessage(theme.message("gui.punish-theme.no-offences"));
                return;
            }

            if (!hasEntryPermission(staff, menu().categoryPermission(categoryOpt.get()))
                    || !hasEntryPermission(staff, menu().offencePermission(offence))) {
                staff.sendMessage(plugin.getLocaleManager().getMessage("gui.punish.no-permission-action"));
                return;
            }

            // The tier depends on the target's history, which lives in the database.
            plugin.getEscalationService().resolveTier(target.uuid(), offence).whenComplete((resolution, throwable) -> {
                if (throwable != null) {
                    plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) ->
                            liveStaff.sendMessage(theme.message("gui.punish-theme.session-expired")));
                    return;
                }
                plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) ->
                        showTierDialog(liveStaff, target, offence, resolution));
            });
        });
    }

    private void showTierDialog(Player staff, PlayerResolver.TargetSnapshot target, Offence offence,
                                 EscalationService.TierResolution resolution) {
        DialogTheme theme = theme();
        MenuDefinition definition = definition();
        MenuDefinition.Screen screen = definition.tiers();

        MenuDefinition.Resolved resolvedOffence = menu().resolveOffence(offence);
        Component offenceLabel = MiniMessage.miniMessage().deserialize(theme.applyThemeTags(resolvedOffence.name()));
        Component title = screenTitle(theme, screen, "gui.punish-theme.tier-title",
                Placeholder.unparsed("player", targetName(target)),
                Placeholder.component("offence", offenceLabel));

        int days = Math.max(0, plugin.getConfigManager().getEscalationDecayDays());
        Component body = screenBody(theme, screen, "gui.punish-theme.tier-body");
        Component history = definition.element("history-count")
                ? theme.message("gui.punish-theme.tier-history",
                Placeholder.unparsed("count", String.valueOf(resolution.historyCount())),
                Placeholder.unparsed("days", String.valueOf(days)))
                : null;

        List<ActionButton> buttons = new ArrayList<>();
        List<OffenceTier> tiers = offence.tiers();
        for (int index = 0; index < tiers.size(); index++) {
            if (menu().isTierHidden(offence, index)) {
                continue;
            }
            final int tierIndex = index;
            OffenceTier tier = tiers.get(index);
            boolean recommended = index == resolution.tierIndex();
            OffenceTierAccess access = accessFor(staff, tier);
            boolean locked = access.locked();

            Component label = tierLabel(theme, tier, index, recommended, locked);
            Component tooltip = tierTooltip(theme, staff, tier, recommended, locked, resolution, access);

            DialogAction action = locked
                    ? customClick((view, audience) -> notifyLocked(audience, tier, access))
                    : customClick((view, audience) -> applyTier(audience, target, offence, tierIndex, view));

            buttons.add(ActionButton.builder(label)
                    .tooltip(tooltip)
                    .width(buttonWidth())
                    .action(action)
                    .build());
        }

        List<DialogInput> inputs = new ArrayList<>();
        if (definition.element("notes-prompt")) {
            inputs.add(DialogInput.text(NOTES_INPUT_KEY,
                    theme.message("gui.punish-theme.notes-prompt"))
                    .maxLength(256)
                    .build());
        }

        List<DialogBody> bodyParts = new ArrayList<>();
        bodyParts.add(iconBody(theme, resolvedOffence.icon(), resolvedOffence.sprite(), resolvedOffence.head(),
                offenceLabel,
                theme.message("gui.punish-theme.tier-icon-caption")));
        bodyParts.add(DialogBody.plainMessage(body));
        if (history != null) {
            bodyParts.add(DialogBody.plainMessage(history));
        }

        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(title)
                        .canCloseWithEscape(true)
                        .body(bodyParts)
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(buttons)
                        .exitAction(backToOffences(theme, target, offence.categoryId()))
                        .columns(columns())
                        .build()));

        staff.showDialog(dialog);
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private void chooseCategory(Audience audience, PlayerResolver.TargetSnapshot target, String categoryId) {
        if (!(audience instanceof Player staff)) return;
        UUID staffId = staff.getUniqueId();
        plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
            if (!liveStaff.hasPermission("controlbans.punish")) {
                liveStaff.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                return;
            }
            plugin.getPunishUiManager().putSession(staffId, new PunishSession(
                    target.uuid(), targetName(target), categoryId, null, System.currentTimeMillis()));
            openOffenceSelect(liveStaff, target, categoryId);
        });
    }

    // ------------------------------------------------------------------
    // Navigation
    // ------------------------------------------------------------------

    /**
     * The "back" button of the offence screen: it returns to the category
     * screen, so a staff member can jump one step back without closing the
     * menu.
     */
    private ActionButton backToCategories(DialogTheme theme, PlayerResolver.TargetSnapshot target) {
        MenuDefinition.Control control = definition().control("back");
        Component label = control != null && control.name() != null
                ? MiniMessage.miniMessage().deserialize(theme.applyThemeTags(control.name()))
                : theme.message("gui.punish-theme.back-categories");
        Component tooltip = control != null && control.description() != null
                ? MiniMessage.miniMessage().deserialize(theme.applyThemeTags(control.description()))
                : theme.message("gui.punish-theme.back-tooltip");
        return ActionButton.builder(label)
                .tooltip(tooltip)
                .width(buttonWidth())
                .action(customClick((view, audience) -> goBack(audience, target, null)))
                .build();
    }

    /** The "back" button of the tier screen: it returns to the offences of the category. */
    private ActionButton backToOffences(DialogTheme theme, PlayerResolver.TargetSnapshot target, String categoryId) {
        MenuDefinition.Control control = definition().control("back");
        Component label;
        if (control != null && control.name() != null) {
            label = MiniMessage.miniMessage().deserialize(theme.applyThemeTags(control.name()));
        } else {
            label = theme.message("gui.punish-theme.back-offences",
                    Placeholder.component("category", categoryLabel(theme, categoryId)));
        }
        Component tooltip = control != null && control.description() != null
                ? MiniMessage.miniMessage().deserialize(theme.applyThemeTags(control.description()))
                : theme.message("gui.punish-theme.back-tooltip");
        return ActionButton.builder(label)
                .tooltip(tooltip)
                .width(buttonWidth())
                .action(customClick((view, audience) -> goBack(audience, target, categoryId)))
                .build();
    }

    /** Opens the previous screen of the flow. */
    private void goBack(Audience audience, PlayerResolver.TargetSnapshot target, String categoryId) {
        if (!(audience instanceof Player staff)) return;
        UUID staffId = staff.getUniqueId();
        plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
            if (categoryId == null || categoryId.isBlank()) {
                openCategorySelect(liveStaff, target);
                return;
            }
            openOffenceSelect(liveStaff, target, categoryId);
        });
    }

    /** The display name of a category, used in the back button of the tier screen. */
    private Component categoryLabel(DialogTheme theme, String categoryId) {
        for (OffenceCategory category : catalogue().categories()) {
            if (category.id().equalsIgnoreCase(categoryId)) {
                return MiniMessage.miniMessage().deserialize(theme.applyThemeTags(category.name()));
            }
        }
        return Component.text(categoryId);
    }

    private void chooseOffence(Audience audience, PlayerResolver.TargetSnapshot target, String offenceId) {
        if (!(audience instanceof Player staff)) return;
        UUID staffId = staff.getUniqueId();
        plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
            if (!liveStaff.hasPermission("controlbans.punish")) {
                liveStaff.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                return;
            }
            Optional<PunishSession> sessionOpt = plugin.getPunishUiManager().getSession(staffId);
            if (sessionOpt.isEmpty()) {
                liveStaff.sendMessage(theme().message("gui.punish-theme.session-expired"));
                return;
            }
            String categoryId = sessionOpt.map(PunishSession::categoryId).orElse(null);
            plugin.getPunishUiManager().putSession(staffId, new PunishSession(
                    target.uuid(), targetName(target), categoryId, offenceId, System.currentTimeMillis()));
            openTierSelect(liveStaff, target, offenceId);
        });
    }

    private void applyTier(Audience audience, PlayerResolver.TargetSnapshot target, Offence offence, int tierIndex, DialogResponseView view) {
        if (!(audience instanceof Player staff)) return;
        UUID staffId = staff.getUniqueId();

        String notes = null;
        if (view != null) {
            try {
                notes = sanitizeNotes(view.getText(NOTES_INPUT_KEY));
            } catch (Exception ignored) {
            }
        }

        final String finalNotes = notes;
        plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
            if (!liveStaff.hasPermission("controlbans.punish")) {
                liveStaff.sendMessage(plugin.getLocaleManager().getMessage("errors.no-permission"));
                return;
            }

            Optional<PunishSession> session = plugin.getPunishUiManager().getSession(staffId);
            if (session.isEmpty()
                    || !offence.id().equals(session.get().offenceId())
                    || !target.uuid().equals(session.get().targetUuid())) {
                plugin.getPunishUiManager().clearSession(staffId);
                liveStaff.sendMessage(theme().message("gui.punish-theme.session-expired"));
                return;
            }

            plugin.getEscalationService()
                    .applyOffence(liveStaff, targetName(target), offence, tierIndex, finalNotes, false)
                    .whenComplete((result, throwable) ->
                            plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player feedbackViewer) -> {
                                if (throwable != null) {
                                    Throwable cause = throwable.getCause() != null ? throwable.getCause() : throwable;
                                    String message = cause.getMessage() != null ? cause.getMessage() : "Unknown error";
                                    if (ret.tawny.controlbans.commands.CommandBase.containsMiniMessageTags(message)) {
                                        feedbackViewer.sendMessage(MiniMessage.miniMessage().deserialize(message));
                                    } else {
                                        feedbackViewer.sendMessage(plugin.getLocaleManager().getMessage("escalation.error",
                                                Placeholder.unparsed("error", message)));
                                    }
                                    return;
                                }
                                if (!result.succeeded()) {
                                    String error = result.error() != null ? result.error() : "nothing could be applied";
                                    feedbackViewer.sendMessage(plugin.getLocaleManager().getMessage("escalation.error",
                                            Placeholder.unparsed("error", error)));
                                    return;
                                }
                                plugin.getPunishUiManager().clearSession(staffId);
                                feedbackViewer.sendMessage(plugin.getLocaleManager().getMessage("escalation.applied",
                                        Placeholder.unparsed("player", targetName(target)),
                                        Placeholder.unparsed("preset", offence.plainName()),
                                        Placeholder.unparsed("count", String.valueOf(result.applied()))));
                                if (!result.appliedLabels().isEmpty()) {
                                    feedbackViewer.sendMessage(plugin.getLocaleManager().getMessage("escalation.applied-actions",
                                            Placeholder.unparsed("actions", String.join(", ", result.appliedLabels()))));
                                }
                            }));
        });
    }

    private void notifyLocked(Audience audience, OffenceTier tier, OffenceTierAccess access) {
        if (!(audience instanceof Player staff)) return;
        UUID staffId = staff.getUniqueId();
        plugin.getSchedulerAdapter().runTaskForPlayer(staffId, (Player liveStaff) -> {
            if (access != null && access.isPermissionBlocked()) {
                liveStaff.sendMessage(theme().message("gui.punish-theme.tier-locked-permission-toast",
                        Placeholder.unparsed("permission", access.missingPermissionsText())));
            }
            if (access == null || access.rankLocked() || !access.isPermissionBlocked()) {
                liveStaff.sendMessage(theme().message("gui.punish-theme.tier-locked-toast"));
            }
        });
    }

    // ------------------------------------------------------------------
    // Rendering helpers
    // ------------------------------------------------------------------

    /**
     * Prefixes a label with the inline sprite or player head when the server
     * supports it. Falls back to the plain label on older servers.
     */
    private Component decorate(DialogTheme theme, String miniMessageLabel, String sprite, String head) {
        Component label = MiniMessage.miniMessage().deserialize(theme.applyThemeTags(miniMessageLabel));
        Component glyph = null;
        if (head != null) {
            glyph = SpriteSupport.playerHead(head);
        }
        if (glyph == null && sprite != null) {
            SpriteRef ref = SpriteRef.parse(sprite, ServerVersion.get());
            if (ref != null && isUsableSprite(ref)) {
                glyph = SpriteSupport.sprite(ref);
            }
        }
        if (glyph == null) return label;
        return glyph.append(Component.space()).append(label);
    }

    /**
     * Whether the sprite may be drawn.
     *
     * <p>With {@code punish.sprite-strict} on, a sprite whose texture does not
     * exist is dropped instead of being sent to the client (which would draw
     * the "missing texture" box). Turning the option off allows the custom
     * textures of a resource pack.</p>
     */
    private boolean isUsableSprite(SpriteRef ref) {
        if (!plugin.getConfigManager().isStrictSprites()) return true;
        return VanillaSprites.isKnown(ref.path(), ServerVersion.get());
    }

    /**
     * The icon shown above the offence list.
     *
     * <p>A category the owner added himself has no icon text in the locale
     * file, so the category's own name and description are used instead of a
     * "missing translation key" placeholder.</p>
     */
    private DialogBody categoryIconBody(DialogTheme theme, OffenceCategory category) {
        MenuDefinition.Resolved resolved = menu().resolveCategory(category);
        String key = categoryKey(category);
        Component name = theme.hasMessage("gui.punish-theme." + key + "-icon")
                ? theme.message("gui.punish-theme." + key + "-icon")
                : MiniMessage.miniMessage().deserialize(theme.applyThemeTags(resolved.name()));

        Component caption;
        if (theme.hasMessage("gui.punish-theme." + key + "-icon-caption")) {
            caption = theme.message("gui.punish-theme." + key + "-icon-caption");
        } else if (resolved.description() != null && !resolved.description().isBlank()) {
            caption = theme.description(resolved.description());
        } else {
            caption = theme.message("gui.punish-theme.category-icon-caption");
        }

        return iconBody(theme, resolved.icon(), resolved.sprite(), resolved.head(), name, caption);
    }

    /** Builds a dialog body entry that renders the configured item as a symbol. */
    private DialogBody iconBody(DialogTheme theme, Material material, String sprite, String head,
                                 Component name, Component caption) {
        ItemStack stack = buildIconStack(material, head);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(name.decoration(TextDecoration.ITALIC, false));
            stack.setItemMeta(meta);
        }
        return DialogBody.item(stack)
                .description(DialogBody.plainMessage(caption))
                .showDecorations(false)
                .showTooltip(true)
                .width(iconSize())
                .height(iconSize())
                .build();
    }

    /**
     * The item shown in the dialog body. A configured player head becomes a
     * real head item (the {@code minecraft:profile} data component / the
     * classic owner profile), everything else uses the plain material.
     */
    private ItemStack buildIconStack(Material material, String head) {
        if (head != null) {
            ItemStack stack = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof SkullMeta skull) {
                try {
                    skull.setOwnerProfile(org.bukkit.Bukkit.createPlayerProfile(head));
                    stack.setItemMeta(skull);
                    return stack;
                } catch (Exception ignored) {
                    // Fall through to the plain material below.
                }
            }
        }
        return new ItemStack(material != null ? material : Material.PAPER);
    }

    private Component categoryTooltip(DialogTheme theme, MenuDefinition.Resolved resolved, int offenceCount) {
        List<Component> lines = new ArrayList<>();
        if (resolved.description() != null && !resolved.description().isBlank()) {
            // The description is MiniMessage, so it has to be parsed — inserting
            // it as plain text would show the tags themselves in the tooltip.
            lines.add(theme.message("gui.punish-theme.preset-description",
                    Placeholder.component("description", theme.description(resolved.description()))));
        }
        if (definition().element("offence-count")) {
            lines.add(theme.message("gui.punish-theme.category-offence-count",
                    Placeholder.unparsed("count", String.valueOf(offenceCount))));
        }
        if (definition().element("click-hint")) {
            lines.add(theme.message("gui.punish-theme.preset-click-hint"));
        }
        return join(lines);
    }

    private Component offenceTooltip(DialogTheme theme, MenuDefinition.Resolved resolved, Offence offence) {
        List<Component> lines = new ArrayList<>();
        if (resolved.description() != null && !resolved.description().isBlank()) {
            lines.add(theme.message("gui.punish-theme.preset-description",
                    Placeholder.component("description", theme.description(resolved.description()))));
        }
        if (definition().element("tier-ladder")) {
            StringJoiner ladder = new StringJoiner(" → ");
            for (OffenceTier tier : offence.tiers()) {
                ladder.add(tier.describe());
            }
            lines.add(theme.message("gui.punish-theme.offence-tier-ladder",
                    Placeholder.unparsed("ladder", ladder.toString())));
        }
        if (definition().element("click-hint")) {
            lines.add(theme.message("gui.punish-theme.preset-click-hint"));
        }
        return join(lines);
    }

    private Component tierLabel(DialogTheme theme, OffenceTier tier, int index, boolean recommended, boolean locked) {
        String label = tier.label() != null && !tier.label().isBlank()
                ? tier.label().replaceAll("<[^>]+>", "").trim()
                : "Tier " + index;
        Component component = locked
                ? theme.message("gui.punish-theme.tier-locked-label", Placeholder.unparsed("label", label))
                : theme.message("gui.punish-theme.tier-label", Placeholder.unparsed("label", label));
        if (recommended && !locked && definition().element("recommended-marker")) {
            component = component.append(Component.space())
                    .append(theme.message("gui.punish-theme.tier-recommended-badge"));
        }
        return component;
    }

    private Component tierTooltip(DialogTheme theme, Player staff, OffenceTier tier,
                                  boolean recommended, boolean locked,
                                  EscalationService.TierResolution resolution,
                                  OffenceTierAccess access) {
        List<Component> lines = new ArrayList<>();
        lines.add(theme.message("gui.punish-theme.preset-actions-list",
                Placeholder.unparsed("actions", tier.describe())));
        if (recommended && !locked && definition().element("recommended-marker")) {
            lines.add(theme.message("gui.punish-theme.tier-recommended",
                    Placeholder.unparsed("count", String.valueOf(resolution.historyCount()))));
        }
        if (access != null && definition().element("locked-marker")) {
            if (access.rankLocked()) {
                lines.add(theme.message(locked
                                ? "gui.punish-theme.tier-locked"
                                : "gui.punish-theme.tier-skipped-rank",
                        Placeholder.unparsed("limit", access.rankLimit() != null ? access.rankLimit() : "unknown")));
            }
            if (access.isPermissionBlocked()) {
                lines.add(theme.message(locked
                                ? "gui.punish-theme.tier-locked-permission"
                                : "gui.punish-theme.tier-skipped-permission",
                        Placeholder.unparsed("permission", access.missingPermissionsText())));
            }
        }
        if (definition().element("click-hint")) {
            lines.add(theme.message("gui.punish-theme.preset-click-hint"));
        }
        return join(lines);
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

    /** The title of a screen: the menu override wins over the locale. */
    private Component screenTitle(DialogTheme theme, MenuDefinition.Screen screen, String localeKey,
                                  net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {
        if (screen.title() != null) {
            return MiniMessage.miniMessage().deserialize(theme.applyThemeTags(screen.title()), resolvers);
        }
        return theme.message(localeKey, resolvers);
    }

    /** The body of a screen: the menu override wins over the locale. */
    private Component screenBody(DialogTheme theme, MenuDefinition.Screen screen, String localeKey) {
        if (screen.body() != null) {
            return MiniMessage.miniMessage().deserialize(theme.applyThemeTags(screen.body()));
        }
        return theme.message(localeKey);
    }

    private static boolean hasEntryPermission(Player staff, String permission) {
        return permission == null || permission.isEmpty() || staff.hasPermission(permission);
    }

    /** How many offences of the category are actually listed in the menu. */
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

    private static Component join(List<Component> lines) {
        Component joined = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) joined = joined.appendNewline();
            joined = joined.append(lines.get(i));
        }
        return joined;
    }

    /** Treats the configured skip keyword as "no notes". */
    private String sanitizeNotes(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        String skip = theme().raw("gui.punish-theme.notes-skip");
        if (skip != null && !skip.isBlank() && trimmed.equalsIgnoreCase(skip.trim())) return null;
        return trimmed;
    }

    private static DialogAction customClick(java.util.function.BiConsumer<DialogResponseView, Audience> handler) {
        return DialogAction.customClick(
                (view, audience) -> handler.accept(view, audience),
                ClickCallback.Options.builder().uses(1).build());
    }

    private static String categoryKey(OffenceCategory category) {
        return "category-" + category.id().replace('.', '-');
    }

    private static String targetName(PlayerResolver.TargetSnapshot target) {
        return target.name();
    }

    private static PlayerResolver.TargetSnapshot snapshot(OfflinePlayer target) {
        if (target == null) return null;
        return new PlayerResolver.TargetSnapshot(target.getUniqueId(), target.getName());
    }
}
