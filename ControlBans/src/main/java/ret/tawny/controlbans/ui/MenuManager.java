package ret.tawny.controlbans.ui;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigUpdater;
import ret.tawny.controlbans.config.YamlHealth;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.ui.menu.MenuDefinition;

import java.io.File;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Loads {@code plugins/ControlBans/menu.yml} and hands the parsed
 * {@link MenuDefinition} to the two punishment UIs.
 *
 * <p>The file decides <b>how</b> the menu looks, never <b>what</b> can be
 * punished — that stays in {@code offences.yml}. Splitting the two means an
 * owner can restyle the whole menu without touching a single punishment and
 * can remove an offence without losing their layout.</p>
 *
 * <p>Like the other configuration files, {@code menu.yml} is never rewritten
 * with a YAML dump: the owner's comments and their key order survive. Missing
 * keys are back-filled from the bundled default, and paths listed under
 * {@code removed} are never taken from it.</p>
 */
public class MenuManager {

    private static final String RESOURCE_NAME = "menu.yml";

    private final ControlBansPlugin plugin;

    private volatile MenuDefinition definition = MenuDefinition.defaults();

    public MenuManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** The current menu definition. Never {@code null}. */
    public MenuDefinition definition() {
        return definition;
    }

    /** Re-reads {@code menu.yml}. Called on boot and on {@code /controlbans reload}. */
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
                plugin.getLogger().warning("The previous menu layout stays active until the file is fixed.");
                return false;
            }

            YamlConfiguration userYaml = YamlConfiguration.loadConfiguration(new StringReader(userText));
            Set<String> removedPaths = removedPaths(userYaml);
            boolean autoUpdate = userYaml.getBoolean("auto-update", true)
                    && (plugin.getConfigManager() == null || plugin.getConfigManager().isConfigAutoUpdateEnabled());

            if (autoUpdate) {
                try (InputStream in = plugin.getResource(RESOURCE_NAME)) {
                    if (in != null) {
                        String defaultText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        String merged = ConfigUpdater.mergeDefaultKeys(userText, defaultText, removedPaths);
                        if (merged != null) {
                            Files.writeString(file.toPath(), merged, StandardCharsets.UTF_8);
                            plugin.getLogger().info(RESOURCE_NAME + " updated with the missing menu options from the bundled default.");
                            userText = merged;
                        }
                    }
                }
            }

            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(userText));
            List<String> warnings = new ArrayList<>();
            this.definition = parse(yaml, warnings::add);
            for (String warning : warnings) {
                plugin.getLogger().warning(warning);
            }
            plugin.getLogger().info("Loaded the /punish menu layout from " + RESOURCE_NAME + ".");
            return true;
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to load " + RESOURCE_NAME
                    + " — the previous menu layout stays active.", e);
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Resolution of the taxonomy values with the menu overrides applied
    // ------------------------------------------------------------------

    /** The category as it should be shown in the menu. */
    public MenuDefinition.Resolved resolveCategory(OffenceCategory category) {
        MenuDefinition.Entry override = definition.categoryOverride(category.id());
        return new MenuDefinition.Resolved(
                pick(override == null ? null : override.name(), category.name()),
                pick(override == null ? null : override.description(), category.description()),
                pick(override == null ? null : override.icon(), category.icon()),
                pick(override == null ? null : override.sprite(), category.sprite()),
                pick(override == null ? null : override.head(), category.head()),
                categoryPermission(category));
    }

    /** The offence as it should be shown in the menu. */
    public MenuDefinition.Resolved resolveOffence(Offence offence) {
        MenuDefinition.Entry override = definition.offenceOverride(offence.id());
        return new MenuDefinition.Resolved(
                pick(override == null ? null : override.name(), offence.name()),
                pick(override == null ? null : override.description(), offence.description()),
                pick(override == null ? null : override.icon(), offence.icon()),
                pick(override == null ? null : override.sprite(), offence.sprite()),
                pick(override == null ? null : override.head(), offence.head()),
                offencePermission(offence));
    }

    /** The effective category permission, including an explicit empty override. */
    public String categoryPermission(OffenceCategory category) {
        return pickPermission(definition.categoryOverride(category.id()), category.permission());
    }

    /** The effective offence permission, including an explicit empty override. */
    public String offencePermission(Offence offence) {
        return pickPermission(definition.offenceOverride(offence.id()), offence.permission());
    }

    /**
     * The tier as it should be shown in the menu.
     *
     * <p>A tier has no icon of its own — the icon is derived from the
     * punishment it applies — so the override can only replace the label and
     * the icon.</p>
     */
    public MenuDefinition.Resolved resolveTier(Offence offence, int tierIndex) {
        OffenceTier tier = offence.tierAt(tierIndex);
        MenuDefinition.Entry override = definition.tierOverride(offence.id(), tierIndex);
        String label = tier.label() != null && !tier.label().isBlank()
                ? tier.label()
                : "Tier " + tierIndex;
        if (override != null && override.name() != null) {
            label = stripTags(override.name());
        }
        return new MenuDefinition.Resolved(
                label,
                null,
                override == null ? null : override.icon(),
                override == null ? null : override.sprite(),
                override == null ? null : override.head(),
                null);
    }

    /** Whether the menu hides this category. */
    public boolean isCategoryHidden(OffenceCategory category) {
        MenuDefinition.Entry override = definition.categoryOverride(category.id());
        return override != null && Boolean.TRUE.equals(override.hidden());
    }

    /** Whether the menu hides this offence. */
    public boolean isOffenceHidden(Offence offence) {
        MenuDefinition.Entry override = definition.offenceOverride(offence.id());
        return override != null && Boolean.TRUE.equals(override.hidden());
    }

    /** Whether the menu hides this tier. */
    public boolean isTierHidden(Offence offence, int tierIndex) {
        MenuDefinition.Entry override = definition.tierOverride(offence.id(), tierIndex);
        return override != null && Boolean.TRUE.equals(override.hidden());
    }

    // ------------------------------------------------------------------
    // Parsing
    // ------------------------------------------------------------------

    static MenuDefinition parse(YamlConfiguration yaml, Consumer<String> warn) {
        MenuDefinition defaults = MenuDefinition.defaults();
        ConfigurationSection root = yaml.getConfigurationSection("menu");
        if (root == null) {
            warn.accept("[Menu] " + RESOURCE_NAME + " has no 'menu' section — the built-in layout is used.");
            return defaults;
        }

        ConfigurationSection screens = root.getConfigurationSection("screens");
        MenuDefinition.Screen categories = parseScreen(section(screens, "categories"), defaults.categories(), warn, "categories");
        MenuDefinition.Screen offences = parseScreen(section(screens, "offences"), defaults.offences(), warn, "offences");
        MenuDefinition.Screen tiers = parseScreen(section(screens, "tiers"), defaults.tiers(), warn, "tiers");

        Map<String, MenuDefinition.Control> controls = new LinkedHashMap<>();
        ConfigurationSection controlsSection = root.getConfigurationSection("controls");
        for (String name : List.of("back", "close", "previous", "next")) {
            ConfigurationSection section = controlsSection == null ? null : controlsSection.getConfigurationSection(name);
            controls.put(name, parseControl(section));
        }

        Map<String, Boolean> elements = new LinkedHashMap<>();
        ConfigurationSection elementsSection = root.getConfigurationSection("elements");
        for (String name : List.of("recommended-marker", "locked-marker", "history-count",
                "offence-count", "tier-ladder", "notes-prompt", "click-hint")) {
            Boolean value = elementsSection == null ? null : elementsSection.getBoolean(name, true);
            elements.put(name, value == null ? Boolean.TRUE : value);
        }

        MenuDefinition.Appearance appearance = parseAppearance(root.getConfigurationSection("appearance"));
        MenuDefinition.DialogLayout dialog = parseDialog(root.getConfigurationSection("dialog"));

        Map<String, MenuDefinition.Entry> overrides = new LinkedHashMap<>();
        parseOverrides(section(screens, "categories"), "categories", overrides);
        parseOverrides(section(screens, "offences"), "offences", overrides);
        parseOverrides(section(screens, "tiers"), "tiers", overrides);

        return new MenuDefinition(categories, offences, tiers, controls, elements, appearance, dialog, overrides);
    }

    private static ConfigurationSection section(ConfigurationSection screens, String name) {
        return screens == null ? null : screens.getConfigurationSection(name);
    }

    private static MenuDefinition.Screen parseScreen(ConfigurationSection section, MenuDefinition.Screen fallback,
                                              Consumer<String> warn, String name) {
        if (section == null) {
            return fallback;
        }
        String title = trimmedOrNull(section.getString("title"));
        String body = trimmedOrNull(section.getString("body"));

        int size = section.getInt("size", fallback.size());
        if (size < 9 || size > 54 || size % 9 != 0) {
            warn.accept("[Menu] The size of the " + name + " screen (" + size
                    + ") is not a valid inventory size — using " + fallback.size() + ".");
            size = fallback.size();
        }

        List<Integer> slots = parseSlots(section.get("slots"), fallback.slots());
        Map<String, Integer> controlSlots = new LinkedHashMap<>();
        ConfigurationSection controlsSection = section.getConfigurationSection("control-slots");
        if (controlsSection != null) {
            for (String control : controlsSection.getKeys(false)) {
                Integer slot = toInt(controlsSection.get(control));
                if (slot != null) {
                    controlSlots.put(control.toLowerCase(Locale.ROOT), slot);
                }
            }
        }
        return new MenuDefinition.Screen(title, body, size, slots, controlSlots);
    }

    private static MenuDefinition.Control parseControl(ConfigurationSection section) {
        if (section == null) {
            return new MenuDefinition.Control(true, null, null, null, null, null);
        }
        return new MenuDefinition.Control(
                section.getBoolean("enabled", true),
                parseMaterial(section.getString("icon")),
                trimmedOrNull(section.getString("sprite")),
                trimmedOrNull(section.getString("head")),
                trimmedOrNull(section.getString("name")),
                trimmedOrNull(section.getString("description")));
    }

    private static MenuDefinition.Appearance parseAppearance(ConfigurationSection section) {
        if (section == null) {
            return MenuDefinition.defaults().appearance();
        }
        Material filler = parseMaterial(section.getString("filler"));
        String fillerName = section.getString("filler-name", " ");
        return new MenuDefinition.Appearance(
                filler == null ? Material.BLACK_STAINED_GLASS_PANE : filler,
                fillerName == null ? " " : fillerName);
    }

    private static MenuDefinition.DialogLayout parseDialog(ConfigurationSection section) {
        MenuDefinition.DialogLayout fallback = MenuDefinition.defaults().dialog();
        if (section == null) {
            return fallback;
        }
        int buttonWidth = clamp(section.getInt("button-width", fallback.buttonWidth()), 50, 1024);
        int iconSize = clamp(section.getInt("icon-size", fallback.iconSize()), 1, 64);
        int columns = clamp(section.getInt("columns", fallback.columns()), 1, 8);
        return new MenuDefinition.DialogLayout(buttonWidth, iconSize, columns);
    }

    /**
     * Reads the per-entry overrides of one screen.
     *
     * <p>The nesting mirrors the ids, because a dot inside a YAML key is a
     * path separator for Bukkit:</p>
     * <pre>
     * overrides:
     *   chat:              # category
     *     spamming:        # offence
     *       0:             # tier
     * </pre>
     */
    private static void parseOverrides(ConfigurationSection section, String kind,
                                Map<String, MenuDefinition.Entry> out) {
        if (section == null) {
            return;
        }
        ConfigurationSection overrides = section.getConfigurationSection("overrides");
        if (overrides == null) {
            return;
        }
        for (String categoryId : overrides.getKeys(false)) {
            ConfigurationSection categorySection = overrides.getConfigurationSection(categoryId);
            if (categorySection == null) {
                continue;
            }
            String categoryKey = categoryId.toLowerCase(Locale.ROOT);
            if ("categories".equals(kind)) {
                MenuDefinition.Entry entry = parseEntry(categorySection);
                if (entry != null) {
                    out.put("category:" + categoryKey, entry);
                }
                continue;
            }
            for (String offenceId : categorySection.getKeys(false)) {
                ConfigurationSection offenceSection = categorySection.getConfigurationSection(offenceId);
                if (offenceSection == null) {
                    continue;
                }
                String offenceKey = categoryKey + "." + offenceId.toLowerCase(Locale.ROOT);
                if ("offences".equals(kind)) {
                    MenuDefinition.Entry entry = parseEntry(offenceSection);
                    if (entry != null) {
                        out.put("offence:" + offenceKey, entry);
                    }
                    continue;
                }
                for (String tierId : offenceSection.getKeys(false)) {
                    ConfigurationSection tierSection = offenceSection.getConfigurationSection(tierId);
                    if (tierSection == null) {
                        continue;
                    }
                    Integer tierIndex = toInt(tierId);
                    if (tierIndex == null) {
                        continue;
                    }
                    MenuDefinition.Entry entry = parseEntry(tierSection);
                    if (entry != null) {
                        out.put("tier:" + offenceKey + ":" + tierIndex, entry);
                    }
                }
            }
        }
    }

    private static MenuDefinition.Entry parseEntry(ConfigurationSection section) {
        String name = trimmedOrNull(section.getString("name"));
        String description = trimmedOrNull(section.getString("description"));
        Material icon = parseMaterial(section.getString("icon"));
        String sprite = trimmedOrNull(section.getString("sprite"));
        String head = trimmedOrNull(section.getString("head"));
        String permission = section.contains("permission")
                ? (section.getString("permission", "") == null ? "" : section.getString("permission", "").trim())
                : null;
        Boolean hidden = section.contains("hidden") ? section.getBoolean("hidden") : null;
        Integer slot = section.contains("slot") ? toInt(section.get("slot")) : null;
        return new MenuDefinition.Entry(name, description, icon, sprite, head, permission, hidden, slot);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * The paths the owner removed on purpose.
     *
     * <p>The paths are relative to the root of the file, so they start with
     * {@code menu.}:</p>
     * <pre>
     * removed:
     *   - menu.screens.categories.slots
     * </pre>
     */
    static Set<String> removedPaths(YamlConfiguration yaml) {
        Set<String> paths = new LinkedHashSet<>();
        if (yaml == null) {
            return paths;
        }
        for (String path : yaml.getStringList("removed")) {
            if (path == null || path.isBlank()) {
                continue;
            }
            paths.add(path.trim());
        }
        return paths;
    }

    private static String pick(String override, String fallback) {
        return override != null ? override : fallback;
    }

    private static Material pick(Material override, Material fallback) {
        return override != null ? override : fallback;
    }

    private static String pickPermission(MenuDefinition.Entry override, String fallback) {
        if (override != null && override.permission() != null) {
            return override.permission();
        }
        return fallback;
    }

    private static String trimmedOrNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String stripTags(String input) {
        if (input == null) {
            return "";
        }
        return input.replaceAll("<[^>]+>", "").trim();
    }

    private static Integer toInt(Object raw) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw instanceof String text) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * The slot list of a screen.
     *
     * <p>Both a list ({@code [10, 11, 12]}) and a range
     * ({@code "10-16"}) are accepted.</p>
     */
    static List<Integer> parseSlots(Object raw, List<Integer> fallback) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof List<?> list) {
            List<Integer> slots = new ArrayList<>();
            for (Object item : list) {
                Integer slot = toInt(item);
                if (slot != null) {
                    slots.add(slot);
                }
            }
            return slots.isEmpty() ? fallback : slots;
        }
        if (raw instanceof String text) {
            String value = text.trim();
            if (value.isEmpty()) {
                return fallback;
            }
            int dash = value.indexOf('-');
            if (dash > 0) {
                Integer from = toInt(value.substring(0, dash));
                Integer to = toInt(value.substring(dash + 1));
                if (from != null && to != null) {
                    return MenuDefinition.range(from, to);
                }
                return fallback;
            }
            Integer single = toInt(value);
            return single == null ? fallback : List.of(single);
        }
        return fallback;
    }

    private static Material parseMaterial(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalised = raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        Material material;
        try {
            material = Material.matchMaterial(normalised);
        } catch (Exception | LinkageError ignored) {
            return null;
        }
        if (material == null) {
            return null;
        }
        try {
            if (!material.isItem()) {
                return null;
            }
        } catch (Exception | LinkageError ignored) {
            // Material.isItem() needs the live Bukkit registry. Without one
            // (an offline unit test) the name was already resolved, so keep it
            // instead of dropping every icon.
        }
        return material;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
