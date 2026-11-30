package ret.tawny.controlbans.locale;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.config.VersionedFileSync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Guards the locale key paths.
 *
 * <p>Two mistakes are easy to make and hard to notice: nesting a block one
 * level too deep (the key then lives under a different path than the code
 * expects) and renaming a key without updating every reference. Both only
 * show up at runtime as a "Missing translation key" message, so they are
 * checked here instead.</p>
 */
class LocaleKeysTest {

    private static final Path PROJECT_ROOT = Path.of("").toAbsolutePath();
    private static final Path LOCALE_DIR = PROJECT_ROOT.resolve("src/main/resources/locales");
    private static final Path SOURCE_DIR = PROJECT_ROOT.resolve("src/main/java");

    /** {@code getMessage("some.key")} / {@code getRawMessage("some.key")} ... */
    private static final Pattern KEY_REFERENCE = Pattern.compile(
            "(?:getMessage|getRawMessage|getMessageList)\\(\\s*\"([^\"]+)\"");

    @Test
    void everyLocaleKeyUsedInTheCodeExists() throws IOException {
        Set<String> available = loadKeys(LOCALE_DIR.resolve("en.yml"));
        available.addAll(loadKeys(LOCALE_DIR.resolve("common-additions.yml")));

        List<String> missing = new ArrayList<>();
        try (Stream<Path> files = Files.walk(SOURCE_DIR)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                Matcher matcher = KEY_REFERENCE.matcher(source);
                while (matcher.find()) {
                    String key = matcher.group(1);
                    // Dynamically built keys ("gui.punish-theme." + name) cannot
                    // be checked statically.
                    if (key.endsWith(".") || key.contains("+")) continue;
                    if (!available.contains(key)) {
                        missing.add(file.getFileName() + " -> " + key);
                    }
                }
            }
        }

        if (!missing.isEmpty()) {
            fail("Locale keys used in the code but missing from en.yml:\n  " + String.join("\n  ", missing));
        }
    }

    @Test
    void punishThemeBlockLivesAtThePathTheCodeUses() throws IOException {
        Set<String> keys = loadKeys(LOCALE_DIR.resolve("en.yml"));
        assertTrue(keys.contains("gui.punish-theme.category-title"),
                "gui.punish-theme.category-title must exist (the punish UI reads it)");
        assertTrue(keys.contains("gui.punish-theme.close-tooltip"),
                "gui.punish-theme.close-tooltip must exist");
        assertTrue(keys.stream().noneMatch(k -> k.startsWith("gui.punish.punish-theme.")),
                "the punish theme block must not be nested under gui.punish");
        assertTrue(keys.stream().noneMatch(k -> k.startsWith("gui.punish-dialog.")),
                "the old gui.punish-dialog namespace must be gone");
    }

    @Test
    void renamedKeysUseTheirNewNames() throws IOException {
        Set<String> keys = loadKeys(LOCALE_DIR.resolve("en.yml"));
        // These were renamed because existing installations never receive
        // updated values for a key that is already present in their locale
        // file, so a new name is the only way to get the new text in.
        assertTrue(keys.contains("bulkpunish.scheduling-at"), "bulkpunish.scheduling-at must exist");
        assertTrue(keys.contains("chat.usage-commands"), "chat.usage-commands must exist");
        assertTrue(keys.contains("mutelist.entry-typed"), "mutelist.entry-typed must exist");
        assertTrue(keys.stream().noneMatch(k -> k.equals("bulkpunish.scheduling")),
                "the stale bulkpunish.scheduling key must be gone");
        assertTrue(keys.stream().noneMatch(k -> k.equals("chat.usage")),
                "the stale chat.usage key must be gone");
        assertTrue(keys.stream().noneMatch(k -> k.equals("mutelist.entry")),
                "the stale mutelist.entry key must be gone");
    }

    /**
     * The bundled locale carries the version marker that drives the
     * owner-aware update: without it the plugin could never tell an old
     * installation from an up-to-date one.
     */
    @Test
    void theLocaleCarriesAVersionMarker() throws IOException {
        String bundled = Files.readString(LOCALE_DIR.resolve("en.yml"), StandardCharsets.UTF_8);
        assertTrue(bundled.contains("locale-version:"),
                "locales/en.yml must contain the locale-version marker");
        YamlConfiguration parsed = YamlConfiguration.loadConfiguration(
                new java.io.StringReader(bundled));
        assertTrue(parsed.getInt("locale-version", 0) > 0,
                "the locale-version marker must be a positive number");
    }

    /**
     * The bundled locale must be a fixed point of the version sync: running
     * the sync on it may never change a single character, otherwise every
     * boot would rewrite the file.
     */
    @Test
    void theBundledLocaleIsAFixedPointOfTheVersionSync() throws IOException {
        String bundled = Files.readString(LOCALE_DIR.resolve("en.yml"), StandardCharsets.UTF_8);
        int version = YamlConfiguration.loadConfiguration(new java.io.StringReader(bundled))
                .getInt("locale-version", 1);
        java.util.Map<String, String> snapshot = VersionedFileSync.canonicalValues(
                bundled, java.util.Set.of(VersionedFileSync.LOCALE_MARKER));

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(new VersionedFileSync.Request(
                bundled,
                bundled,
                VersionedFileSync.LOCALE_MARKER,
                version,
                version,
                version,
                snapshot,
                true,
                false,
                java.util.Set.of()));

        assertEquals(VersionedFileSync.Mode.UP_TO_DATE, outcome.mode());
        assertEquals(bundled, outcome.text());
    }

    /** Reads a YAML file into the set of dotted key paths it defines. */
    private static Set<String> loadKeys(Path file) throws IOException {
        Set<String> keys = new LinkedHashSet<>();
        List<String> stack = new ArrayList<>(); // (indent, key)
        List<Integer> indents = new ArrayList<>();

        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (raw.isBlank() || raw.stripLeading().startsWith("#")) continue;

            int indent = 0;
            while (indent < raw.length() && raw.charAt(indent) == ' ') indent++;

            String line = raw.substring(indent);
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String key = line.substring(0, colon).trim();
            if (key.startsWith("- ")) continue; // list entry
            String value = line.substring(colon + 1).trim();

            while (!indents.isEmpty() && indents.get(indents.size() - 1) >= indent) {
                indents.remove(indents.size() - 1);
                stack.remove(stack.size() - 1);
            }

            StringBuilder path = new StringBuilder();
            for (String part : stack) path.append(part).append('.');
            path.append(key);
            keys.add(path.toString());

            if (value.isEmpty() || value.equals("[]") || value.equals("{}")) {
                indents.add(indent);
                stack.add(key);
            }
        }
        return keys;
    }
}
