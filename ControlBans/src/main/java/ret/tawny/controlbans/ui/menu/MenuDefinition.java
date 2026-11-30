package ret.tawny.controlbans.ui.menu;

import org.bukkit.Material;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The parsed {@code menu.yml}: what the {@code /punish} menu looks like and
 * where its buttons sit.
 *
 * <p>The definition only describes the <b>presentation</b>. What can actually
 * be punished stays in {@code offences.yml}: the menu never invents an
 * offence, it only decides how the existing ones are shown.</p>
 *
 * <p>Three screens make up the flow:</p>
 * <ol>
 *   <li><b>categories</b> — one button per offence category</li>
 *   <li><b>offences</b> — one button per offence of the chosen category</li>
 *   <li><b>tiers</b> — one button per step of the chosen offence's ladder</li>
 * </ol>
 */
public record MenuDefinition(
        Screen categories,
        Screen offences,
        Screen tiers,
        Map<String, Control> controls,
        Map<String, Boolean> elements,
        Appearance appearance,
        DialogLayout dialog,
        Map<String, Entry> overrides
) {

    /** The names of the three screens of the punish flow. */
    public enum ScreenKind { CATEGORIES, OFFENCES, TIERS }

    /**
     * One screen of the flow.
     *
     * @param title        the screen title; {@code null} means "use the locale"
     * @param body         the body text; {@code null} means "use the locale"
     * @param size         the inventory size (9, 18, 27, 36, 45 or 54)
     * @param slots        the slots the entry buttons are placed in, in order
     * @param controlSlots where the back / close / page buttons sit
     */
    public record Screen(String title, String body, int size, List<Integer> slots,
                         Map<String, Integer> controlSlots) {

        public Screen {
            slots = List.copyOf(slots);
            controlSlots = Map.copyOf(controlSlots);
        }

        /** The slot of the given control, or {@code null} when it is not shown. */
        public Integer controlSlot(String name) {
            return controlSlots.get(name);
        }
    }

    /**
     * A menu-only override of a category, an offence or a tier.
     *
     * <p>Every field is optional: {@code null} means "inherit the value from
     * {@code offences.yml}". That is what makes a partial override possible —
     * an owner who only wants a different icon does not have to repeat the
     * name and the description.</p>
     *
     * @param name        the display name (MiniMessage)
     * @param description the description / tooltip (MiniMessage)
     * @param icon        the Bukkit material shown in the inventory fallback
     * @param sprite      the 1.21.9+ inline texture
     * @param head        the player whose head is drawn
     * @param permission  an extra permission; {@code ""} removes the one from
     *                    {@code offences.yml}
     * @param hidden      {@code true} hides the entry from the menu
     * @param slot        the exact slot the entry is placed in
     */
    public record Entry(String name, String description, Material icon, String sprite, String head,
                        String permission, Boolean hidden, Integer slot) {
    }

    /**
     * The appearance of one of the control buttons (back, close, page arrows).
     *
     * @param enabled     whether the control is shown at all
     * @param icon        the Bukkit material; {@code null} inherits the theme icon
     * @param sprite      the 1.21.9+ inline texture
     * @param head        the player whose head is drawn
     * @param name        the button label; {@code null} inherits the locale text
     * @param description the button tooltip; {@code null} inherits the locale text
     */
    public record Control(boolean enabled, Material icon, String sprite, String head,
                          String name, String description) {
    }

    /**
     * The background of the inventory screens.
     *
     * @param filler     the material of the empty slots
     * @param fillerName the (hidden) name of the filler item
     */
    public record Appearance(Material filler, String fillerName) {
    }

    /**
     * The layout of the Paper dialog UI.
     *
     * @param buttonWidth the width of a dialog button
     * @param iconSize    the size of the item shown above the buttons
     * @param columns     how many buttons sit next to each other
     */
    public record DialogLayout(int buttonWidth, int iconSize, int columns) {
    }

    /**
     * A resolved entry: the taxonomy values with the menu overrides applied.
     *
     * @param name        the display name (MiniMessage)
     * @param description the description / tooltip (MiniMessage)
     * @param icon        the Bukkit material
     * @param sprite      the 1.21.9+ inline texture
     * @param head        the player whose head is drawn
     * @param permission  the permission needed to use the entry
     */
    public record Resolved(String name, String description, Material icon, String sprite, String head,
                           String permission) {
    }

    public MenuDefinition {
        controls = Map.copyOf(controls);
        elements = Map.copyOf(elements);
        overrides = Map.copyOf(overrides);
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    /** The screen of the given kind. */
    public Screen screen(ScreenKind kind) {
        return switch (kind) {
            case CATEGORIES -> categories;
            case OFFENCES -> offences;
            case TIERS -> tiers;
        };
    }

    /** The menu override of a category, or {@code null}. */
    public Entry categoryOverride(String categoryId) {
        return overrides.get("category:" + categoryId);
    }

    /** The menu override of an offence, or {@code null}. */
    public Entry offenceOverride(String offenceId) {
        return overrides.get("offence:" + offenceId);
    }

    /** The menu override of a tier, or {@code null}. */
    public Entry tierOverride(String offenceId, int tierIndex) {
        return overrides.get("tier:" + offenceId + ":" + tierIndex);
    }

    /** The control with the given name, or {@code null} when it is unknown. */
    public Control control(String name) {
        return controls.get(name);
    }

    /** Whether a control button is shown. Unknown controls are never shown. */
    public boolean controlEnabled(String name) {
        Control control = controls.get(name);
        return control != null && control.enabled();
    }

    /**
     * Whether an optional part of the menu is shown.
     *
     * <p>Elements that are not configured at all are shown — the bundled
     * {@code menu.yml} lists them all, so this only matters for a hand-written
     * file that leaves one out.</p>
     */
    public boolean element(String name) {
        Boolean value = elements.get(name);
        return value == null || value;
    }

    // ------------------------------------------------------------------
    // Defaults
    // ------------------------------------------------------------------

    /**
     * The built-in layout: exactly what the menu looked like before
     * {@code menu.yml} existed.
     */
    public static MenuDefinition defaults() {
        Map<String, Control> controls = new LinkedHashMap<>();
        for (String name : List.of("back", "close", "previous", "next")) {
            controls.put(name, new Control(true, null, null, null, null, null));
        }

        Map<String, Boolean> elements = new LinkedHashMap<>();
        for (String name : List.of("recommended-marker", "locked-marker", "history-count",
                "offence-count", "tier-ladder", "notes-prompt", "click-hint")) {
            elements.put(name, Boolean.TRUE);
        }

        return new MenuDefinition(
                new Screen(null, null, 27, List.of(10, 11, 12, 13, 14, 15, 16),
                        Map.of("close", 22)),
                new Screen(null, null, 54, range(0, 44),
                        Map.of("previous", 45, "back", 48, "close", 49, "next", 53)),
                new Screen(null, null, 54, range(0, 44),
                        Map.of("back", 48, "close", 49)),
                controls,
                elements,
                new Appearance(Material.BLACK_STAINED_GLASS_PANE, " "),
                new DialogLayout(250, 24, 2),
                Map.of());
    }

    /** The inclusive slot range {@code from..to}. */
    public static List<Integer> range(int from, int to) {
        List<Integer> slots = new ArrayList<>(Math.max(0, to - from + 1));
        for (int slot = from; slot <= to; slot++) {
            slots.add(slot);
        }
        return slots;
    }
}
