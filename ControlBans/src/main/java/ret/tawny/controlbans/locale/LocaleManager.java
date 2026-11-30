package ret.tawny.controlbans.locale;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.SyncStateStore;
import ret.tawny.controlbans.config.VersionedFileSync;
import ret.tawny.controlbans.config.YamlHealth;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class LocaleManager {

    private final ControlBansPlugin plugin;
    private volatile LocaleSnapshot snapshot = LocaleSnapshot.empty();
    private volatile boolean lastLoadSuccessful;
    private final MiniMessage miniMessage;

    /**
     * The active and fallback locale files are published together so a
     * runtime reload can never expose a half-swapped pair.
     */
    private record LocaleSnapshot(FileConfiguration active, FileConfiguration fallback) {
        private static LocaleSnapshot empty() {
            return new LocaleSnapshot(new YamlConfiguration(), new YamlConfiguration());
        }
    }

    public LocaleManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.miniMessage = MiniMessage.miniMessage();
        loadLocales();
    }

    public void loadLocales() {
        lastLoadSuccessful = false;
        String lang = plugin.getConfigManager().getLanguage();
        File defaultLocaleFile = new File(plugin.getDataFolder(), "locales/en.yml");
        File localesFolder = defaultLocaleFile.getParentFile();

        ensureDefaultLocales(localesFolder);

        // en.yml is the reference/fallback locale: quarantine it if it no
        // longer parses, then regenerate a fresh copy from the JAR.
        if (defaultLocaleFile.isFile()) {
            String healthError = YamlHealth.validate(defaultLocaleFile);
            if (healthError != null) {
                File backup = YamlHealth.quarantine(defaultLocaleFile);
                warnQuarantinedLocale("en", healthError, backup);
                if (backup != null) {
                    regenerateEnglish();
                }
            }
        }

        File localeFile = defaultLocaleFile;
        if (!"en".equalsIgnoreCase(lang)) {
            File custom = new File(localesFolder, lang + ".yml");
            if (custom.isFile()) {
                // A community/custom locale dropped into the folder: use it
                // when it parses, fall back to English when it does not.
                String healthError = YamlHealth.validate(custom);
                if (healthError == null) {
                    localeFile = custom;
                } else {
                    File backup = YamlHealth.quarantine(custom);
                    warnQuarantinedLocale(lang, healthError, backup);
                }
            } else {
                plugin.getLogger().warning("[Locales] language '" + lang + "' is not shipped with this version; using English. "
                        + "Community translations are welcome via the GitHub repo.");
            }
        } else if (!localeFile.isFile()) {
            plugin.getLogger().warning("Locale file 'en.yml' not found on disk; falling back to the bundled English locale.");
            regenerateEnglish();
        }

        // Versioned sync: values that changed upstream are applied, values the
        // owner edited are kept. Runs before the file is loaded so the new
        // values are the ones that end up in memory.
        syncLocaleVersion(defaultLocaleFile);

        FileConfiguration loadedLocale = YamlConfiguration.loadConfiguration(localeFile);
        FileConfiguration loadedFallback = new YamlConfiguration();
        boolean fallbackLoaded = false;

        try (InputStream fallbackStream = plugin.getResource("locales/en.yml")) {
            if (fallbackStream != null) {
                loadedFallback = YamlConfiguration.loadConfiguration(
                        new InputStreamReader(fallbackStream, StandardCharsets.UTF_8));
                fallbackLoaded = true;
                mergeBundledLocale(loadedFallback, "locales/common-additions.yml");
                syncLocaleFiles(localesFolder, loadedFallback);
                // Reload active locale from disk so backfilled keys apply immediately
                // (syncLocaleFiles updates files on disk, but loadedLocale was already loaded).
                loadedLocale = YamlConfiguration.loadConfiguration(localeFile.exists() ? localeFile : defaultLocaleFile);
                // Merge any still-missing keys from fallback into memory so a single restart heals old data-folder files.
                mergeMissingValues(loadedFallback, loadedLocale, "");
            } else {
                throw new IllegalStateException("Default English locale file is missing from the plugin JAR.");
            }
        } catch (Exception e) {
            plugin.getLogger().severe("Could not load fallback English locale from JAR: " + e.getMessage());
        }

        mergeBundledLocale(loadedLocale, "locales/common-additions.yml");
        this.snapshot = new LocaleSnapshot(loadedLocale, loadedFallback);
        lastLoadSuccessful = fallbackLoaded;
    }

    public String getRawMessage(String key) {
        LocaleSnapshot current = snapshot;
        String message = current.active().getString(key);
        if (message == null) {
            message = current.fallback().getString(key, "<red>Missing translation key: " + key);
        }
        return repairMojibakeIfNeeded(message);
    }

    /**
     * Whether a translation key exists at all.
     *
     * <p>Used for the optional parts of the UI: a category the owner added
     * himself has no icon caption in the locale file, and the menu falls back
     * to the category's own name instead of showing "Missing translation key".</p>
     *
     * @param key the dotted key path
     */
    public boolean hasMessage(String key) {
        if (key == null || key.isEmpty()) return false;
        LocaleSnapshot current = snapshot;
        return current.active().contains(key) || current.fallback().contains(key);
    }

    public Component getMessage(String key, TagResolver... resolvers) {
        return miniMessage.deserialize(getRawMessage(key), resolvers);
    }

    public List<Component> getMessageList(String key, TagResolver... resolvers) {
        LocaleSnapshot current = snapshot;
        List<String> messages = current.active().getStringList(key);
        if (messages.isEmpty()) {
            String single = current.active().getString(key);
            if (single != null) messages = List.of(single);
            else messages = current.fallback().getStringList(key);
            if (messages.isEmpty()) {
                String fallbackSingle = current.fallback().getString(key);
                if (fallbackSingle != null) messages = List.of(fallbackSingle);
            }
        }

        return messages.stream()
                .map(this::repairMojibakeIfNeeded)
                .map(line -> miniMessage.deserialize(line, resolvers))
                .collect(Collectors.toList());
    }

    public boolean reload() {
        loadLocales();
        return lastLoadSuccessful;
    }

    private void ensureDefaultLocales(File localesFolder) {
        if (localesFolder != null && !localesFolder.exists() && !localesFolder.mkdirs()) {
            plugin.getLogger().warning("Could not create locales folder at " + localesFolder.getAbsolutePath());
        }

        File targetFile = new File(plugin.getDataFolder(), "locales/en.yml");
        if (!targetFile.exists()) {
            plugin.saveResource("locales/en.yml", false);
        }
    }

    private void regenerateEnglish() {
        try {
            plugin.saveResource("locales/en.yml", true);
        } catch (IllegalArgumentException extractFailure) {
            plugin.getLogger().severe("Could not extract locales/en.yml from the plugin JAR: "
                    + extractFailure.getMessage());
        }
    }

    /**
     * Keeps {@code locales/en.yml} in sync with the bundled locale.
     *
     * <p>The bundled locale carries a {@code locale-version} marker and the
     * plugin remembers the values it applied last time in
     * {@code state/locale-state.yml}. When the bundled version is newer, the
     * values that changed upstream are written into the owner's file — unless
     * the owner changed them too, in which case the owner's text is kept and
     * reported as "kept (customised)".</p>
     *
     * <p>The comparison is done on the raw MiniMessage strings: the markup is
     * never parsed and never re-formatted.</p>
     */
    private void syncLocaleVersion(File localeFile) {
        if (localeFile == null || !localeFile.isFile()) {
            return;
        }

        String bundledText = readBundledLocaleText();
        if (bundledText == null) {
            return;
        }

        String installedText;
        try {
            installedText = Files.readString(localeFile.toPath(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not read " + localeFile.getName() + ": " + exception.getMessage());
            return;
        }

        int bundledVersion = intValue(bundledText, VersionedFileSync.LOCALE_MARKER, 1);
        Integer installedVersion = intValueOrNull(installedText, VersionedFileSync.LOCALE_MARKER);
        File stateFile = new File(new File(plugin.getDataFolder(), "state"), "locale-state.yml");
        SyncStateStore.State state = SyncStateStore.read(stateFile);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(new VersionedFileSync.Request(
                installedText,
                bundledText,
                VersionedFileSync.LOCALE_MARKER,
                bundledVersion,
                installedVersion,
                state == null ? null : state.version(),
                state == null ? null : state.values(),
                plugin.isLocaleAutoUpdateRequested(),
                plugin.isLocaleResyncRequested(),
                Set.of()));

        if (!outcome.text().equals(installedText)) {
            // Never hand the owner a locale file that does not parse any more.
            // The sync works on raw lines, so a mistake there could produce
            // invalid YAML — in that case the original file is kept and the
            // version is not advanced, so the next boot tries again.
            String healthError = YamlHealth.validate(outcome.text());
            if (healthError != null) {
                plugin.getLogger().warning("The locale update would have produced invalid YAML ("
                        + healthError + ") — your " + localeFile.getName() + " was left unchanged.");
                return;
            }
            try {
                File tmpFile = new File(localeFile.getParentFile(), localeFile.getName() + ".tmp");
                Files.writeString(tmpFile.toPath(), outcome.text(), StandardCharsets.UTF_8);
                Files.move(tmpFile.toPath(), localeFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException exception) {
                plugin.getLogger().warning("Could not update " + localeFile.getName() + ": " + exception.getMessage());
                return;
            }
        }

        switch (outcome.mode()) {
            case FIRST_RUN -> SyncStateStore.write(stateFile, outcome.version(),
                    VersionedFileSync.canonicalValues(installedText, Set.of(VersionedFileSync.LOCALE_MARKER)));
            case RECOVERED -> SyncStateStore.write(stateFile, outcome.version(),
                    VersionedFileSync.canonicalValues(installedText, Set.of(VersionedFileSync.LOCALE_MARKER)));
            case UPGRADE, RESYNC -> SyncStateStore.write(stateFile, outcome.version(),
                    VersionedFileSync.canonicalValues(bundledText, Set.of(VersionedFileSync.LOCALE_MARKER)));
            default -> {
                // UP_TO_DATE / DISABLED: keep the existing baseline untouched.
            }
        }

        switch (outcome.mode()) {
            case FIRST_RUN -> plugin.getLogger().info(
                    "Locale version tracking initialised (version " + outcome.version() + "). Your current messages were kept "
                            + "unchanged; future plugin updates will only replace messages you did not edit yourself.");
            case RECOVERED -> plugin.getLogger().info(
                    "Locale sync state was missing — your current messages were adopted as the baseline (version "
                            + outcome.version() + "). No message was changed.");
            case RESYNC -> plugin.getLogger().info(
                    "Locale re-synced to the bundled defaults (version " + outcome.version() + "): "
                            + outcome.updatedKeys().size() + " message(s) overwritten.");
            case UPGRADE -> {
                StringBuilder summary = new StringBuilder("Locale updated: ")
                        .append(outcome.updatedKeys().size()).append(" message(s) updated, ")
                        .append(outcome.keptKeys().size()).append(" kept (customised)");
                if (!outcome.keptKeys().isEmpty()) {
                    summary.append(" [").append(String.join(", ", outcome.keptKeys())).append(']');
                }
                plugin.getLogger().info(summary.toString());
            }
            case DISABLED -> plugin.getLogger().info(
                    "Locale auto-update is disabled (auto-update-locale: false) — your locale file was left unchanged.");
            case UP_TO_DATE -> {
                // nothing to report
            }
        }
    }

    /** Reads the bundled {@code locales/en.yml} as text. */
    private String readBundledLocaleText() {
        try (InputStream stream = plugin.getResource("locales/en.yml")) {
            if (stream == null) {
                return null;
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not read locales/en.yml from the plugin JAR: " + exception.getMessage());
            return null;
        }
    }

    private int intValue(String yamlText, String key, int fallback) {
        Integer value = intValueOrNull(yamlText, key);
        return value == null ? fallback : value;
    }

    private Integer intValueOrNull(String yamlText, String key) {
        YamlConfiguration configuration = YamlConfiguration.loadConfiguration(
                new java.io.StringReader(yamlText));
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

    private void warnQuarantinedLocale(String lang, String healthError, File backup) {
        plugin.getLogger().warning("------------------------------------------------------------");
        plugin.getLogger().warning("locales/" + lang + ".yml could not be read (usually a spacing or indentation mistake).");
        plugin.getLogger().warning("Parser said: " + healthError);
        if (backup != null) {
            plugin.getLogger().warning("Your old file was kept as " + backup.getName() + ".");
        }
        if ("en".equalsIgnoreCase(lang)) {
            plugin.getLogger().warning("A fresh copy was generated from the plugin JAR.");
        } else {
            plugin.getLogger().warning("[Locales] language '" + lang + "' is not shipped with this version; using English. "
                    + "Community translations are welcome via the GitHub repo.");
        }
        plugin.getLogger().warning("------------------------------------------------------------");
    }

    private void mergeBundledLocale(FileConfiguration targetConfig, String resourcePath) {
        try (InputStream resourceStream = plugin.getResource(resourcePath)) {
            if (resourceStream == null) {
                return;
            }

            FileConfiguration bundledConfig = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(resourceStream, StandardCharsets.UTF_8));
            mergeMissingValues(bundledConfig, targetConfig, "");
        } catch (Exception exception) {
            plugin.getLogger().warning("Failed to merge bundled locale resource " + resourcePath + ": "
                    + exception.getMessage());
        }
    }

    private void syncLocaleFiles(File localesFolder, FileConfiguration fallbackConfig) {
        if (fallbackConfig == null || localesFolder == null || !localesFolder.exists()) {
            return;
        }

        // Quarantined backups (<name>.broken-<timestamp>.yml) must never be
        // rewritten by the backfill loop, and files that fail the strict
        // parse are skipped rather than silently replaced with defaults.
        File[] localeFiles = localesFolder.listFiles((dir, name) -> name.endsWith(".yml") && !name.contains(".broken-"));
        if (localeFiles == null) {
            return;
        }

        for (File file : localeFiles) {
            String healthError = YamlHealth.validate(file);
            if (healthError != null) {
                plugin.getLogger().warning("Skipping backfill for " + file.getName()
                        + " — the file has YAML errors (" + healthError + ").");
                continue;
            }
            YamlConfiguration targetConfig = YamlConfiguration.loadConfiguration(file);
            if (mergeMissingValues(fallbackConfig, targetConfig, "")) {
                try {
                    targetConfig.save(file);
                    plugin.getLogger().info("Backfilled missing locale keys in " + file.getName() + ".");
                } catch (IOException exception) {
                    plugin.getLogger().warning("Failed to save updated locale file " + file.getName() + ": "
                            + exception.getMessage());
                }
            }
        }
    }

    private boolean mergeMissingValues(FileConfiguration source, FileConfiguration target, String path) {
        boolean changed = false;
        ConfigurationSection sourceSection = path.isEmpty() ? source : source.getConfigurationSection(path);
        if (sourceSection == null) {
            return false;
        }

        Set<String> keys = sourceSection.getKeys(false);
        for (String key : keys) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            if (source.isConfigurationSection(childPath)) {
                if (!target.isConfigurationSection(childPath) && !target.contains(childPath)) {
                    target.createSection(childPath);
                    changed = true;
                }
                changed |= mergeMissingValues(source, target, childPath);
                continue;
            }

            if (!target.contains(childPath)) {
                target.set(childPath, source.get(childPath));
                changed = true;
            }
        }
        return changed;
    }

    private String repairMojibakeIfNeeded(String text) {
        if (text == null || !looksLikeMojibake(text)) {
            return text;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(text.length() * 2);
        for (char ch : text.toCharArray()) {
            if (!appendCp1252Byte(out, ch)) {
                out.writeBytes(String.valueOf(ch).getBytes(StandardCharsets.UTF_8));
            }
        }

        String repaired = new String(out.toByteArray(), StandardCharsets.UTF_8);
        if (scoreMojibake(repaired) > scoreMojibake(text)
                && countReplacementChars(repaired) > countReplacementChars(text)) {
            return text;
        }
        return repaired;
    }

    private boolean looksLikeMojibake(String text) {
        return text.contains("\u00C3")
                || text.contains("\u00C2")
                || text.contains("\u00E2")
                || text.contains("\u00F0")
                || text.contains("\u00D0")
                || text.contains("\u00D1")
                || text.contains("\u00E1\u00B4")
                || text.contains("\u00EA\u0153")
                || text.contains("\u00EF\u00BF\u00BD");
    }

    private int scoreMojibake(String text) {
        int score = 0;
        for (char ch : text.toCharArray()) {
            if (ch == '\u00C3' || ch == '\u00C2' || ch == '\u00E2' || ch == '\u00F0' || ch == '\u00D0'
                    || ch == '\u00D1') {
                score++;
            }
        }
        score += countOccurrences(text, "\u00E1\u00B4");
        score += countOccurrences(text, "\u00EA\u0153");
        score += countOccurrences(text, "\u00EF\u00BF\u00BD");
        return score;
    }

    private int countReplacementChars(String text) {
        int count = 0;
        for (char ch : text.toCharArray()) {
            if (ch == '\uFFFD') {
                count++;
            }
        }
        return count;
    }

    private int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) != -1) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private boolean appendCp1252Byte(ByteArrayOutputStream out, char ch) {
        if (ch <= 0x00FF) {
            out.write((byte) ch);
            return true;
        }

        int cp1252Byte = switch (ch) {
            case '\u20AC' -> 0x80;
            case '\u201A' -> 0x82;
            case '\u0192' -> 0x83;
            case '\u201E' -> 0x84;
            case '\u2026' -> 0x85;
            case '\u2020' -> 0x86;
            case '\u2021' -> 0x87;
            case '\u02C6' -> 0x88;
            case '\u2030' -> 0x89;
            case '\u0160' -> 0x8A;
            case '\u2039' -> 0x8B;
            case '\u0152' -> 0x8C;
            case '\u017D' -> 0x8E;
            case '\u2018' -> 0x91;
            case '\u2019' -> 0x92;
            case '\u201C' -> 0x93;
            case '\u201D' -> 0x94;
            case '\u2022' -> 0x95;
            case '\u2013' -> 0x96;
            case '\u2014' -> 0x97;
            case '\u02DC' -> 0x98;
            case '\u2122' -> 0x99;
            case '\u0161' -> 0x9A;
            case '\u203A' -> 0x9B;
            case '\u0153' -> 0x9C;
            case '\u017E' -> 0x9E;
            case '\u0178' -> 0x9F;
            default -> -1;
        };

        if (cp1252Byte == -1) {
            return false;
        }

        out.write(cp1252Byte);
        return true;
    }
}
