package ret.tawny.controlbans.services;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigUpdater;
import ret.tawny.controlbans.config.YamlHealth;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceAction;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceTier;

import java.io.File;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Loads and serves the offence taxonomy from {@code plugins/ControlBans/offences.yml}.
 *
 * <p>The taxonomy is the user-facing half of the punishment UI:</p>
 * <pre>
 * categories:                chat, voice, game, misc   (the first screen)
 *   └─ offences:            the second screen
 *        └─ tiers:          the escalation ladder
 * </pre>
 *
 * <p>The file is a <b>map</b> keyed by id rather than a list. That is deliberate:
 * {@link ConfigUpdater#mergeDefaultKeys} treats YAML lists as atomic leaves, so
 * a new offence added to a list would never reach an existing installation.
 * Map keys are merged key by key, which means new offences and new categories
 * are back-filled into user files automatically — the same behaviour
 * {@code escalation.yml} already relies on.</p>
 *
 * <p>Invalid entries never break the server: they are skipped with a warning so
 * one typo cannot take the whole punishment menu offline.</p>
 */
public class OffenceRegistry {

    private static final String RESOURCE_NAME = "offences.yml";

    /** Player names that are safe to use for a head icon. */
    private static final java.util.regex.Pattern PLAYER_NAME =
            java.util.regex.Pattern.compile("^[A-Za-z0-9_]{3,16}$");

    private final ControlBansPlugin plugin;

    /** The taxonomy is published as one immutable snapshot after a reload. */
    private volatile OffenceSnapshot snapshot = OffenceSnapshot.empty();

    private record OffenceSnapshot(
            List<OffenceCategory> categories,
            List<Offence> offences,
            Map<String, OffenceCategory> categoriesById,
            Map<String, Offence> offencesById) {
        private static OffenceSnapshot empty() {
            return new OffenceSnapshot(List.of(), List.of(), Map.of(), Map.of());
        }
    }

    public OffenceRegistry(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** Re-reads {@code offences.yml}. Called on boot and on {@code /controlbans reload}. */
    public synchronized boolean reload() {
        File file = new File(plugin.getDataFolder(), RESOURCE_NAME);
        if (!file.isFile()) {
            try {
                plugin.saveResource(RESOURCE_NAME, false);
            } catch (IllegalArgumentException e) {
                plugin.getLogger().severe(RESOURCE_NAME + " is missing from the plugin JAR: " + e.getMessage());
                return false;
            }
        }

        try {
            String userText = Files.readString(file.toPath(), StandardCharsets.UTF_8);

            String healthError = YamlHealth.validate(userText);
            if (healthError != null) {
                plugin.getLogger().warning(RESOURCE_NAME + " looks broken (usually a spacing or indentation mistake): " + healthError);
                plugin.getLogger().warning("The previous offence catalogue stays active until the file is fixed.");
                return false;
            }

            // Back-fill missing categories/offences from the bundled default without
            // touching the owner's own content (same text-level merge as config.yml).
            // Paths the owner removed on purpose are never taken from the default.
            Set<String> removedPaths = removedPaths(userText);
            try (InputStream in = plugin.getResource(RESOURCE_NAME)) {
                if (in != null) {
                    String defaultText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    String merged = ConfigUpdater.mergeDefaultKeys(userText, defaultText, removedPaths);
                    if (merged != null) {
                        Files.writeString(file.toPath(), merged, StandardCharsets.UTF_8);
                        plugin.getLogger().info(RESOURCE_NAME + " updated with missing categories/offences from the bundled default.");
                        userText = merged;
                    }
                }
            }

            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(userText));
            List<String> warnings = new ArrayList<>();

            Map<String, OffenceCategory> parsedCategories = parseCategories(yaml.getConfigurationSection("categories"), warnings::add);
            Map<String, Offence> parsedOffences = parseOffences(yaml.getConfigurationSection("offences"), parsedCategories, warnings::add);

            for (String warning : warnings) {
                plugin.getLogger().warning(warning);
            }

            List<OffenceCategory> loadedCategories = List.copyOf(parsedCategories.values());
            List<Offence> loadedOffences = List.copyOf(parsedOffences.values());
            this.snapshot = new OffenceSnapshot(
                    loadedCategories,
                    loadedOffences,
                    Collections.unmodifiableMap(parsedCategories),
                    Collections.unmodifiableMap(parsedOffences));

            plugin.getLogger().info("Loaded " + loadedCategories.size() + " offence categor(y/ies) and "
                    + loadedOffences.size() + " offence(s).");
            return true;
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to load " + RESOURCE_NAME
                    + " — the previous offence catalogue stays active.", e);
            return false;
        }
    }

    /**
     * The paths the owner removed on purpose.
     *
     * <p>The {@code removed} section of {@code offences.yml} lists the
     * categories and offences that were deleted for good:</p>
     * <pre>
     * removed:
     *   categories: []
     *   offences:
     *     - game.griefing
     * </pre>
     *
     * <p>Those paths are never taken from the bundled default, so a deleted
     * offence stays deleted instead of coming back on the next start.</p>
     */
    static Set<String> removedPaths(String userText) {
        Set<String> paths = new LinkedHashSet<>();
        if (userText == null || userText.isBlank()) {
            return paths;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(userText));
        ConfigurationSection removed = yaml.getConfigurationSection("removed");
        if (removed == null) {
            return paths;
        }
        for (String id : removed.getStringList("categories")) {
            if (id == null || id.isBlank()) continue;
            String key = id.trim().toLowerCase(Locale.ROOT);
            paths.add("categories." + key);
            paths.add("offences." + key);
        }
        for (String id : removed.getStringList("offences")) {
            if (id == null || id.isBlank()) continue;
            paths.add("offences." + id.trim().toLowerCase(Locale.ROOT));
        }
        return paths;
    }

    /** All configured categories, in display order. */
    public List<OffenceCategory> getCategories() {
        return snapshot.categories();
    }

    /** All configured offences, in file order. */
    public List<Offence> getOffences() {
        return snapshot.offences();
    }

    /** The offences belonging to one category, in file order. */
    public List<Offence> getOffences(String categoryId) {
        if (categoryId == null || categoryId.isBlank()) return List.of();
        List<Offence> result = new ArrayList<>();
        for (Offence offence : snapshot.offences()) {
            if (offence.categoryId().equalsIgnoreCase(categoryId)) {
                result.add(offence);
            }
        }
        return List.copyOf(result);
    }

    /** Looks up an offence by its id. */
    public Optional<Offence> byId(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return Optional.ofNullable(snapshot.offencesById().get(id.trim().toLowerCase(Locale.ROOT)));
    }

    /** Looks up a category by its id. */
    public Optional<OffenceCategory> categoryById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return Optional.ofNullable(snapshot.categoriesById().get(id.trim().toLowerCase(Locale.ROOT)));
    }

    /** {@code true} when the offence taxonomy is enabled and has usable content. */
    public boolean isUsable() {
        return plugin.getConfigManager().isOffencesEnabled() && !snapshot.offences().isEmpty();
    }

    // ------------------------------------------------------------------
    // Parsing
    // ------------------------------------------------------------------

    static Map<String, OffenceCategory> parseCategories(ConfigurationSection section, Consumer<String> warn) {
        Map<String, OffenceCategory> parsed = new LinkedHashMap<>();
        if (section == null) {
            warn.accept("[Offences] offences.yml is missing the 'categories' section — no categories will be available.");
            return parsed;
        }
        for (String id : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(id);
            if (entry == null) {
                warn.accept("[Offences] Ignoring junk entry '" + id + "' under categories (expected a category section).");
                continue;
            }
            String key = id.trim().toLowerCase(Locale.ROOT);
            if (key.isEmpty()) continue;

            String name = entry.getString("name", key);
            String description = entry.getString("description", "");
            Material icon = parseMaterial(entry.getString("icon"), Material.PAPER, "category '" + key + "'", warn);
            String sprite = trimToNull(entry.getString("sprite"));
            String head = parseHead(entry.getString("head"), "category '" + key + "'", warn);
            String permission = entry.getString("permission", "");
            boolean enabled = entry.getBoolean("enabled", true);
            boolean hidden = entry.getBoolean("hidden", false);
            int order = entry.getInt("order", parsed.size());

            parsed.put(key, new OffenceCategory(
                    key,
                    name == null ? key : name,
                    description == null ? "" : description,
                    icon,
                    sprite,
                    head,
                    permission == null ? "" : permission,
                    enabled,
                    hidden,
                    order));
        }

        // Stable sort by the configured order; ties keep their file order.
        List<Map.Entry<String, OffenceCategory>> entries = new ArrayList<>(parsed.entrySet());
        entries.sort(java.util.Comparator.comparingInt(entry -> entry.getValue().order()));
        Map<String, OffenceCategory> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, OffenceCategory> entry : entries) {
            ordered.put(entry.getKey(), entry.getValue());
        }
        return ordered;
    }

    static Map<String, Offence> parseOffences(ConfigurationSection section,
                                              Map<String, OffenceCategory> categories,
                                              Consumer<String> warn) {
        Map<String, Offence> parsed = new LinkedHashMap<>();
        if (section == null) {
            warn.accept("[Offences] offences.yml is missing the 'offences' section — no offences will be available.");
            return parsed;
        }
        // The offences are nested under their category:
        //   offences:
        //     chat:
        //       spamming: { ... }
        // A "." inside a YAML key is a path separator for Bukkit, so the flat
        // "chat.spamming:" form would be read as a nested "chat" -> "spamming"
        // path and never show up as an offence. The id of an offence is
        // therefore built from the path: "<category>.<offence>".
        for (String categoryId : section.getKeys(false)) {
            ConfigurationSection categorySection = section.getConfigurationSection(categoryId);
            if (categorySection == null) {
                warn.accept("[Offences] Ignoring junk entry '" + categoryId + "' under offences (expected a category section).");
                continue;
            }
            String categoryKey = categoryId.trim().toLowerCase(Locale.ROOT);
            if (categoryKey.isEmpty()) continue;

            // The offences of one category are sorted by their "order" value.
            // The sort is stable, so offences without an explicit order keep
            // the order of the file.
            List<Map.Entry<String, Offence>> categoryEntries = new ArrayList<>();
            int index = 0;
            for (String offenceId : categorySection.getKeys(false)) {
                ConfigurationSection entry = categorySection.getConfigurationSection(offenceId);
                if (entry == null) {
                    warn.accept("[Offences] Ignoring junk entry '" + categoryKey + "." + offenceId
                            + "' under offences (expected an offence section).");
                    continue;
                }
                String key = categoryKey + "." + offenceId.trim().toLowerCase(Locale.ROOT);
                Offence offence = parseOffence(key, categoryKey, entry, categories, index, warn);
                index++;
                if (offence != null) {
                    categoryEntries.add(Map.entry(key, offence));
                }
            }
            categoryEntries.sort(java.util.Comparator.comparingInt(entry -> entry.getValue().order()));
            for (Map.Entry<String, Offence> entry : categoryEntries) {
                parsed.put(entry.getKey(), entry.getValue());
            }
        }
        return parsed;
    }

    /**
     * Parses one offence entry.
     *
     * @param key         the full offence id, e.g. {@code chat.spamming}
     * @param categoryKey the category the offence is nested under
     * @param index       the position of the offence inside its category; used
     *                    as the default sort order
     */
    private static Offence parseOffence(String key,
                                        String categoryKey,
                                        ConfigurationSection entry,
                                        Map<String, OffenceCategory> categories,
                                        int index,
                                        Consumer<String> warn) {
        OffenceCategory category = categories.get(categoryKey);
        if (category == null) {
            warn.accept("[Offences] Offence '" + key + "' is under unknown category '" + categoryKey
                    + "' — offence skipped. Known categories: " + String.join(", ", categories.keySet()) + ".");
            return null;
        }
        // A disabled category removes its whole subtree from the registry, not
        // just from the menu. In particular, byId() must not make its offences
        // reachable through the direct /punish command.
        if (!category.enabled()) {
            return null;
        }

        List<OffenceTier> tiers = parseTiers(key, entry.getMapList("tiers"), warn);
        if (tiers.isEmpty()) {
            warn.accept("[Offences] Offence '" + key + "' has no usable tier — offence skipped.");
            return null;
        }

        String name = entry.getString("name", key);
        String description = entry.getString("description", "");
        Material icon = parseMaterial(entry.getString("icon"), Material.PAPER, "offence '" + key + "'", warn);
        String sprite = trimToNull(entry.getString("sprite"));
        String head = parseHead(entry.getString("head"), "offence '" + key + "'", warn);
        String permission = entry.getString("permission", "");
        String reason = entry.getString("reason", "");
        String reasonTemplate = trimToNull(entry.getString("reason-template"));
        int decayDays = entry.getInt("decay-days", -1);
        boolean countsTowardsHistory = entry.getBoolean("counts-towards-history", true);
        boolean enabled = entry.getBoolean("enabled", true);
        boolean hidden = entry.getBoolean("hidden", false);
        int order = entry.getInt("order", index);

        return new Offence(
                key,
                categoryKey,
                name == null ? key : name,
                description == null ? "" : description,
                icon,
                sprite,
                head,
                permission == null ? "" : permission,
                reason == null ? "" : reason,
                reasonTemplate,
                tiers,
                decayDays,
                countsTowardsHistory,
                enabled,
                hidden,
                order);
    }

    static List<OffenceTier> parseTiers(String offenceId, List<Map<?, ?>> rawTiers, Consumer<String> warn) {
        List<OffenceTier> tiers = new ArrayList<>();
        if (rawTiers == null || rawTiers.isEmpty()) {
            warn.accept("[Offences] Offence '" + offenceId + "' has no 'tiers' — add at least one, e.g. 'actions: [\"TEMPMUTE 1h\"]'.");
            return tiers;
        }
        for (int index = 0; index < rawTiers.size(); index++) {
            Map<?, ?> raw = rawTiers.get(index);
            if (raw == null) continue;

            Object tierValue = raw.get("tier");
            int tierIndex = index;
            if (tierValue instanceof Number number) {
                tierIndex = number.intValue();
            } else if (tierValue instanceof String text && !text.isBlank()) {
                try {
                    tierIndex = Integer.parseInt(text.trim());
                } catch (NumberFormatException ignored) {
                    warn.accept("[Offences] Offence '" + offenceId + "': tier '" + text + "' is not a number — using position " + index + ".");
                }
            }

            String label = raw.get("label") instanceof String text ? text : null;

            List<OffenceAction> actions = new ArrayList<>();
            Object rawActions = raw.get("actions");
            if (rawActions instanceof List<?> list) {
                for (Object item : list) {
                    if (!(item instanceof String text) || text.isBlank()) continue;
                    try {
                        actions.add(OffenceAction.parse(text));
                    } catch (IllegalArgumentException e) {
                        warn.accept("[Offences] Offence '" + offenceId + "', tier " + tierIndex + ": action '"
                                + text + "' is invalid (" + e.getMessage() + ") — action skipped.");
                    }
                }
            } else if (rawActions instanceof String text && !text.isBlank()) {
                try {
                    actions.add(OffenceAction.parse(text));
                } catch (IllegalArgumentException e) {
                    warn.accept("[Offences] Offence '" + offenceId + "', tier " + tierIndex + ": action '"
                            + text + "' is invalid (" + e.getMessage() + ") — action skipped.");
                }
            }

            if (actions.isEmpty()) {
                warn.accept("[Offences] Offence '" + offenceId + "', tier " + tierIndex + " has no valid action — tier skipped.");
                continue;
            }
            tiers.add(new OffenceTier(tierIndex, label, actions));
        }
        return tiers;
    }

    private static Material parseMaterial(String raw, Material fallback, String context, Consumer<String> warn) {
        if (raw == null || raw.isBlank()) return fallback;
        String normalised = raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');

        Material material;
        try {
            material = Material.matchMaterial(normalised);
        } catch (Exception | LinkageError ignored) {
            material = null;
        }
        if (material == null) {
            warn.accept("[Offences] " + context + ": unknown icon material '" + raw + "' — using " + fallback.name() + ".");
            return fallback;
        }

        try {
            if (!material.isItem()) {
                warn.accept("[Offences] " + context + ": icon material '" + raw
                        + "' is not an item — using " + fallback.name() + ".");
                return fallback;
            }
        } catch (Exception | LinkageError ignored) {
            // Material.isItem() needs the live Bukkit registry. Without one (for
            // example in an offline unit test) the name was already resolved, so
            // keep it instead of downgrading every icon to the fallback.
            return material;
        }
        return material;
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Validates a configured player name for the head icon.
     *
     * <p>An invalid name is dropped rather than passed on: a malformed head
     * component can stop the whole dialog from opening.</p>
     */
    private static String parseHead(String raw, String context, Consumer<String> warn) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) return null;
        if (!PLAYER_NAME.matcher(trimmed).matches()) {
            warn.accept("[Offences] " + context + ": head '" + trimmed + "' is not a valid player name — head skipped.");
            return null;
        }
        return trimmed;
    }
}
