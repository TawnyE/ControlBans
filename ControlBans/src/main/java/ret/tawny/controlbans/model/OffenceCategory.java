package ret.tawny.controlbans.model;

import org.bukkit.Material;

/**
 * A top-level group of offences, e.g. "Chat", "Voice chat", "Game", "Misc".
 *
 * <p>Categories are the first screen of the punishment UI. Unlike the legacy
 * escalation presets — which used a {@code targets: [text, voice]} filter to
 * decide whether a preset showed up — a category simply owns its offences.</p>
 *
 * @param id          stable identifier
 * @param name        the display name (MiniMessage allowed)
 * @param description optional description shown under the title (MiniMessage allowed)
 * @param icon        the Bukkit material used as the universal fallback icon
 * @param sprite      optional 1.21.9+ sprite key
 * @param head        optional player name whose head is drawn instead of the icon (1.21.9+)
 * @param permission  an extra permission required to open this category
 * @param enabled     {@code false} removes the category from the plugin entirely
 * @param hidden      {@code true} keeps the category out of the menu without deleting it
 * @param order       sort order; lower numbers come first
 */
public record OffenceCategory(
        String id,
        String name,
        String description,
        Material icon,
        String sprite,
        String head,
        String permission,
        boolean enabled,
        boolean hidden,
        int order
) {

    public OffenceCategory {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("A category needs an id");
        }
        if (icon == null) {
            icon = Material.PAPER;
        }
        if (sprite != null && sprite.isBlank()) {
            sprite = null;
        }
        if (head != null && head.isBlank()) {
            head = null;
        }
        if (permission != null && permission.isBlank()) {
            permission = "";
        }
        if (name == null || name.isBlank()) {
            name = id;
        }
    }

    /** {@code true} when the staff member may open this category. */
    public boolean isPermitted(boolean staffHasPermission) {
        return permission == null || permission.isEmpty() || staffHasPermission;
    }

    /** {@code true} when the category is shown in the first screen of the menu. */
    public boolean isVisible() {
        return enabled && !hidden;
    }

    /** The plain-text name, with the MiniMessage tags stripped. */
    public String plainName() {
        return name == null ? id : name.replaceAll("<[^>]+>", "").trim();
    }
}
