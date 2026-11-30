package ret.tawny.controlbans.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import ret.tawny.controlbans.ControlBansPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

/**
 * Keeps the user's config.yml up to date with the bundled default config.
 * <p>
 * Two things happen here, both on the text level so that the owner's file
 * keeps its comments, its key order and its inline comments:
 * <ul>
 *   <li><b>Insert</b> — keys that exist in the bundled default but not in the
 *       owner's file are copied from the default file's raw text (including
 *       their preceding comment block) and inserted under the correct
 *       section. Keys the owner has that the default no longer ships are left
 *       alone — nothing is ever removed.</li>
 *   <li><b>Update</b> — when the bundled config is newer than the owner's
 *       (see {@code config-version}), the values that changed upstream are
 *       applied, unless the owner changed them too. Those are kept and
 *       reported as "kept (customised)".</li>
 * </ul>
 * The pure, plugin-independent core is {@link #mergeDefaultKeys(String, String)}
 * and {@link VersionedFileSync}; {@link #update(ControlBansPlugin)} is only IO
 * and safety glue around it:
 * <ul>
 *   <li>an unparseable user config is left untouched (warning logged),</li>
 *   <li>the current file is copied to {@code config.yml.backup} before writing,</li>
 *   <li>the new content goes through {@code config.yml.tmp} and is then moved
 *       over the original.</li>
 * </ul>
 */
public final class ConfigUpdater {

    /** Marker key of the bundled config.yml. */
    public static final String VERSION_KEY = VersionedFileSync.CONFIG_MARKER;
    /** Owner switch: {@code false} disables the automatic value updates. */
    public static final String AUTO_UPDATE_KEY = "auto-update-config";
    /** Owner switch: {@code true} re-applies every bundled value once. */
    public static final String RESYNC_KEY = "config-resync";
    /** Owner switch for the locale file. */
    public static final String LOCALE_AUTO_UPDATE_KEY = "auto-update-locale";
    /** Owner switch for the locale file. */
    public static final String LOCALE_RESYNC_KEY = "locale-resync";

    /** Keys that are managed by the plugin and therefore never compared. */
    private static final Set<String> IGNORED_KEYS = Set.of(RESYNC_KEY, LOCALE_RESYNC_KEY);

    private ConfigUpdater() {
    }

    // ------------------------------------------------------------------
    // IO / plugin glue
    // ------------------------------------------------------------------

    public static boolean update(ControlBansPlugin plugin) {
        File configFile = new File(plugin.getDataFolder(), "config.yml");
        if (!configFile.exists()) {
            return true;
        }

        try {
            String userText = Files.readString(configFile.toPath(), StandardCharsets.UTF_8);

            String healthError = YamlHealth.validate(userText);
            if (healthError != null) {
                plugin.getLogger().warning("config.yml looks broken (usually a spacing or indentation mistake): "
                        + healthError);
                plugin.getLogger().warning("Skipping the config update so nothing gets overwritten.");
                return true;
            }

            try (InputStream in = plugin.getResource("config.yml")) {
                if (in == null) {
                    return false;
                }
                String defaultText = new String(in.readAllBytes(), StandardCharsets.UTF_8);

                // 1) insert the keys the bundled default has and the owner does not
                List<String> before = findMissingKeys(userText, defaultText);
                String merged = before.isEmpty() ? userText : mergeDefaultKeys(userText, defaultText);
                if (merged == null) {
                    merged = userText;
                }

                // 2) apply the values that changed upstream (version aware)
                VersionedFileSync.Outcome outcome = applyVersionSync(plugin, userText, merged, defaultText);
                String finalText = outcome.text();

                // The one-shot resync switches always reset themselves.
                finalText = resetSwitch(finalText, RESYNC_KEY);
                finalText = resetSwitch(finalText, LOCALE_RESYNC_KEY);

                String resultError = YamlHealth.validate(finalText);
                if (resultError != null) {
                    plugin.getLogger().warning("The config update would have produced invalid YAML ("
                            + resultError + ") — your config.yml was left unchanged.");
                    return false;
                }

                List<String> added = new ArrayList<>(before);
                added.removeAll(findMissingKeys(finalText, defaultText));

                if (!finalText.equals(userText)) {
                    File backupFile = new File(plugin.getDataFolder(), "config.yml.backup");
                    Files.write(backupFile.toPath(), userText.getBytes(StandardCharsets.UTF_8));

                    File tmpFile = new File(plugin.getDataFolder(), "config.yml.tmp");
                    Files.write(tmpFile.toPath(), finalText.getBytes(StandardCharsets.UTF_8));
                    Files.move(tmpFile.toPath(), configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }

                writeSyncState(plugin, outcome, merged, defaultText);

                logSummary(plugin, outcome, added);
                return true;
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to update config.yml", e);
            return false;
        }
    }

    private static VersionedFileSync.Outcome applyVersionSync(ControlBansPlugin plugin,
                                                              String originalText,
                                                              String installedText,
                                                              String defaultText) {
        int bundledVersion = intValue(defaultText, VERSION_KEY, 1);
        Integer installedVersion = intValueOrNull(originalText, VERSION_KEY);
        boolean autoUpdate = boolValue(installedText, AUTO_UPDATE_KEY, true);
        boolean forceResync = boolValue(installedText, RESYNC_KEY, false);

        plugin.setLocaleResyncRequested(boolValue(installedText, LOCALE_RESYNC_KEY, false));
        plugin.setLocaleAutoUpdateRequested(boolValue(installedText, LOCALE_AUTO_UPDATE_KEY, true));

        File stateFile = new File(new File(plugin.getDataFolder(), "state"), "config-state.yml");
        SyncStateStore.State state = SyncStateStore.read(stateFile);

        VersionedFileSync.Request request = new VersionedFileSync.Request(
                installedText,
                defaultText,
                VERSION_KEY,
                bundledVersion,
                installedVersion,
                state == null ? null : state.version(),
                state == null ? null : state.values(),
                autoUpdate,
                forceResync,
                IGNORED_KEYS);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request);
        return outcome;
    }

    private static void writeSyncState(ControlBansPlugin plugin, VersionedFileSync.Outcome outcome,
                                       String merged, String defaultText) {
        File stateFile = new File(new File(plugin.getDataFolder(), "state"), "config-state.yml");
        Set<String> ignored = new LinkedHashSet<>(IGNORED_KEYS);
        ignored.add(VERSION_KEY);
        switch (outcome.mode()) {
            case FIRST_RUN, RECOVERED -> SyncStateStore.write(stateFile, outcome.version(),
                    VersionedFileSync.canonicalValues(merged, ignored));
            case UPGRADE, RESYNC -> SyncStateStore.write(stateFile, outcome.version(),
                    VersionedFileSync.canonicalValues(defaultText, ignored));
            default -> {}
        }
    }

    private static void logSummary(ControlBansPlugin plugin, VersionedFileSync.Outcome outcome, List<String> added) {
        switch (outcome.mode()) {
            case FIRST_RUN -> plugin.getLogger().info(
                    "Config version tracking initialised (version " + outcome.version() + "). Your current values were kept "
                            + "unchanged; future plugin updates will only replace values you did not edit yourself.");
            case RECOVERED -> plugin.getLogger().info(
                    "Config sync state was missing — your current values were adopted as the baseline (version "
                            + outcome.version() + "). No value was changed.");
            case RESYNC -> plugin.getLogger().info(
                    "Config re-synced to the bundled defaults (version " + outcome.version() + "): "
                            + outcome.updatedKeys().size() + " value(s) overwritten.");
            case UPGRADE -> {
                StringBuilder summary = new StringBuilder("Config updated: ")
                        .append(outcome.updatedKeys().size()).append(" value(s) updated, ")
                        .append(outcome.keptKeys().size()).append(" kept (customised)");
                if (!outcome.keptKeys().isEmpty()) {
                    summary.append(" [").append(String.join(", ", outcome.keptKeys())).append(']');
                }
                plugin.getLogger().info(summary.toString());
            }
            case DISABLED -> plugin.getLogger().info(
                    "Config auto-update is disabled (" + AUTO_UPDATE_KEY + ": false) — your config.yml was left unchanged.");
            case UP_TO_DATE -> {}
        }

        if (!added.isEmpty()) {
            List<String> listed = added.size() <= 5 ? added : new ArrayList<>(added.subList(0, 5));
            StringBuilder summary = new StringBuilder("Config updated: added ")
                    .append(added.size()).append(" missing key")
                    .append(added.size() == 1 ? "" : "s")
                    .append(" (").append(String.join(", ", listed));
            if (added.size() > 5) {
                summary.append(", and ").append(added.size() - 5).append(" more");
            }
            summary.append(')');
            plugin.getLogger().info(summary.toString());
        }
    }

    private static String resetSwitch(String text, String key) {
        List<String> lines = YamlText.splitLines(text);
        int index = YamlText.findKeyLine(lines, key);
        if (index < 0) {
            return text;
        }
        lines.set(index, YamlText.replaceScalarLine(lines.get(index), "false"));
        return YamlText.joinLines(lines, YamlText.detectNewline(text), text.endsWith("\n") || lines.isEmpty());
    }

    private static boolean boolValue(String yamlText, String key, boolean fallback) {
        YamlConfiguration configuration = YamlConfiguration.loadConfiguration(new StringReader(yamlText));
        return configuration.getBoolean(key, fallback);
    }

    private static int intValue(String yamlText, String key, int fallback) {
        Integer value = intValueOrNull(yamlText, key);
        return value == null ? fallback : value;
    }

    private static Integer intValueOrNull(String yamlText, String key) {
        YamlConfiguration configuration = YamlConfiguration.loadConfiguration(new StringReader(yamlText));
        if (!configuration.contains(key)) {
            return null;
        }
        Object raw = configuration.get(key);
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw instanceof String text) {
            try {
                return Integer.parseInt(text.strip());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public static String mergeDefaultKeys(String userYamlText, String defaultYamlText) {
        return mergeDefaultKeys(userYamlText, defaultYamlText, Set.of());
    }

    public static String mergeDefaultKeys(String userYamlText, String defaultYamlText, Set<String> skipPaths) {
        String merged = userYamlText;
        Set<String> uninsertable = new LinkedHashSet<>();
        Set<String> skip = skipPaths == null ? Set.of() : skipPaths;
        while (true) {
            List<String> missing = findMissingKeys(merged, defaultYamlText);
            missing.removeAll(uninsertable);
            missing.removeIf(skip::contains);
            if (missing.isEmpty()) {
                break;
            }
            String key = missing.get(0);
            String next = insertKey(merged, defaultYamlText, key);
            if (next == null || next.equals(merged)) {
                uninsertable.add(key);
                continue;
            }
            merged = next;
        }

        if (!skip.isEmpty()) {
            for (String path : skip) {
                merged = YamlText.removeKey(merged, path);
            }
            merged = removeEmptyParents(merged, skip);
        }
        return merged.equals(userYamlText) ? null : merged;
    }

    private static String removeEmptyParents(String text, Collection<String> removedPaths) {
        String result = text;
        for (String path : removedPaths) {
            String parent = YamlText.parentPathOf(path);
            while (!parent.isEmpty()) {
                if (!isEmptySection(result, parent)) {
                    break;
                }
                if (YamlText.parentPathOf(parent).isEmpty()) {
                    break;
                }
                result = YamlText.removeKey(result, parent);
                parent = YamlText.parentPathOf(parent);
            }
        }
        return result;
    }

    private static boolean isEmptySection(String text, String path) {
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(text));
            ConfigurationSection section = yaml.getConfigurationSection(path);
            return section != null && section.getKeys(false).isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    static List<String> findMissingKeys(String userYamlText, String defaultYamlText) {
        YamlConfiguration defaults = YamlConfiguration.loadConfiguration(new StringReader(defaultYamlText));
        YamlConfiguration user = YamlConfiguration.loadConfiguration(new StringReader(userYamlText));
        Set<String> userKeys = user.getKeys(true);

        List<String> missing = new ArrayList<>();
        for (String key : defaults.getKeys(true)) {
            if (userKeys.contains(key)) {
                continue;
            }
            String[] parts = key.split("\\.");
            StringBuilder prefix = new StringBuilder();
            boolean coveredByMissingAncestor = false;
            for (int i = 0; i < parts.length - 1; i++) {
                if (i > 0) {
                    prefix.append('.');
                }
                prefix.append(parts[i]);
                if (!userKeys.contains(prefix.toString())) {
                    coveredByMissingAncestor = true;
                    break;
                }
            }
            if (!coveredByMissingAncestor) {
                missing.add(key);
            }
        }
        return missing;
    }

    private static String insertKey(String userText, String defaultText, String key) {
        String newline = YamlText.detectNewline(userText);
        List<String> defaultLines = YamlText.splitLines(defaultText);
        List<String> userLines = YamlText.splitLines(userText);
        boolean trailingNewline = userText.endsWith("\n") || userLines.isEmpty();

        int keyIndex = YamlText.findKeyLine(defaultLines, key);
        if (keyIndex < 0) {
            return null;
        }

        int blockStart = keyIndex;
        while (blockStart - 1 >= 0 && YamlText.isComment(defaultLines.get(blockStart - 1))) {
            blockStart--;
        }
        if (blockStart < keyIndex && blockStart - 1 >= 0 && defaultLines.get(blockStart - 1).isBlank()) {
            blockStart--;
        }
        int blockEnd = YamlText.sectionEnd(defaultLines, keyIndex);
        List<String> block = new ArrayList<>(defaultLines.subList(blockStart, blockEnd));

        String parentPath = YamlText.parentPathOf(key);
        if (parentPath.isEmpty()) {
            while (!block.isEmpty() && block.get(0).isBlank()) {
                block.remove(0);
            }
            if (!userLines.isEmpty() && !userLines.get(userLines.size() - 1).isBlank()) {
                userLines.add("");
            }
            userLines.addAll(block);
        } else {
            int parentIndex = YamlText.findKeyLine(userLines, parentPath);
            if (parentIndex < 0) {
                return null;
            }
            String valuePart = YamlText.valuePart(userLines.get(parentIndex));
            if (valuePart != null && !valuePart.isEmpty() && !valuePart.startsWith("#")) {
                return null;
            }
            int parentIndent = YamlText.indentOf(userLines.get(parentIndex));

            int insertAt = parentIndex + 1;
            while (insertAt < userLines.size()) {
                String line = userLines.get(insertAt);
                if (YamlText.isKeyLine(line) && YamlText.indentOf(line) <= parentIndent) {
                    break;
                }
                insertAt++;
            }
            while (insertAt - 1 > parentIndex
                    && (userLines.get(insertAt - 1).isBlank() || YamlText.isComment(userLines.get(insertAt - 1)))) {
                insertAt--;
            }
            int baseIndent = parentIndent + 2;
            for (int i = parentIndex + 1; i < userLines.size(); i++) {
                String line = userLines.get(i);
                if (YamlText.isKeyLine(line) && YamlText.indentOf(line) > parentIndent) {
                    baseIndent = YamlText.indentOf(line);
                    break;
                }
                if (YamlText.isKeyLine(line) && YamlText.indentOf(line) <= parentIndent) {
                    break;
                }
            }
            YamlText.shiftIndent(block, baseIndent - YamlText.indentOf(defaultLines.get(keyIndex)));
            userLines.addAll(insertAt, block);
        }

        return YamlText.joinLines(userLines, newline, trailingNewline);
    }
}