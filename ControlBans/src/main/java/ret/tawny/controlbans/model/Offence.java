package ret.tawny.controlbans.model;

import org.bukkit.Material;

import java.util.List;

/**
 * A configurable offence — the thing a staff member actually selects in the
 * punishment UI.
 *
 * <p>An offence belongs to exactly one {@link OffenceCategory} and owns an
 * ordered list of {@link OffenceTier tiers}. The tier that gets applied is
 * derived from the target's own history, which is what makes durations
 * "automatically increase from the player's saved history".</p>
 *
 * @param id                   stable identifier, stored in the database
 * @param categoryId           the category this offence is listed under
 * @param name                 the display name (MiniMessage allowed)
 * @param description          the tooltip / description (MiniMessage allowed)
 * @param icon                 the Bukkit material used as the universal fallback icon
 * @param sprite               optional 1.21.9+ sprite key, e.g. {@code minecraft:items:item/paper}
 * @param head                 optional player name whose head is drawn instead of the icon (1.21.9+)
 * @param permission           an extra permission required to use this offence
 * @param reason               the default reason stored with the punishment
 * @param reasonTemplate       optional reason template overriding the global one
 * @param tiers                the escalation ladder, ordered from tier 0 upwards
 * @param decayDays            how long a prior offence keeps counting; {@code -1} uses the global window
 * @param countsTowardsHistory whether occurrences of this offence feed the escalation tier
 * @param enabled              {@code false} removes the offence from the plugin entirely
 * @param hidden               {@code true} keeps the offence out of the menu without deleting it
 * @param order                sort order inside its category; lower numbers come first
 */
public record Offence(
        String id,
        String categoryId,
        String name,
        String description,
        Material icon,
        String sprite,
        String head,
        String permission,
        String reason,
        String reasonTemplate,
        List<OffenceTier> tiers,
        int decayDays,
        boolean countsTowardsHistory,
        boolean enabled,
        boolean hidden,
        int order
) {

    public Offence {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("An offence needs an id");
        }
        if (categoryId == null || categoryId.isBlank()) {
            throw new IllegalArgumentException("Offence '" + id + "' needs a category");
        }
        tiers = tiers == null ? List.of() : List.copyOf(tiers);
        if (tiers.isEmpty()) {
            throw new IllegalArgumentException("Offence '" + id + "' needs at least one tier");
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
        if (reason != null && reason.isBlank()) {
            reason = "";
        }
        if (reasonTemplate != null && reasonTemplate.isBlank()) {
            reasonTemplate = null;
        }
    }

    /**
     * The tier for the given escalation index.
     * The last tier repeats once the ladder is exhausted, so an offence with
     * three tiers keeps applying the third one for every further offence.
     */
    public OffenceTier tierAt(int index) {
        if (index < 0) return tiers.get(0);
        if (index >= tiers.size()) return tiers.get(tiers.size() - 1);
        return tiers.get(index);
    }

    /** The number of tiers on the ladder. */
    public int tierCount() {
        return tiers.size();
    }

    /** The index of the last tier, i.e. the highest escalation index available. */
    public int maxTierIndex() {
        return tiers.size() - 1;
    }

    /** {@code true} when the staff member may use this offence. */
    public boolean isPermitted(boolean staffHasPermission) {
        return permission == null || permission.isEmpty() || staffHasPermission;
    }

    /**
     * {@code true} when the offence is listed in the menu.
     *
     * <p>A hidden offence is still a real offence: it can be applied with
     * {@code /punish <player> <category>.<offence>}, it still counts towards
     * the escalation ladder and it is still stored in the database. Only
     * {@code enabled: false} takes it out of the plugin completely.</p>
     */
    public boolean isVisible() {
        return enabled && !hidden;
    }

    /**
     * The plain-text name, with the MiniMessage tags stripped.
     * Used for the stored reason and for the legacy preset conversion.
     */
    public String plainName() {
        return stripTags(name);
    }

    /** The plain-text description, with the MiniMessage tags stripped. */
    public String plainDescription() {
        return stripTags(description);
    }

    private static String stripTags(String input) {
        if (input == null) return "";
        return input.replaceAll("<[^>]+>", "").trim();
    }
}
