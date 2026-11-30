package ret.tawny.controlbans.config;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the versioned, owner-aware file sync.
 *
 * <p>The contract under test: a value that changed upstream is applied, a
 * value the owner changed is kept, a first run changes nothing and missing
 * keys are still inserted.</p>
 */
class VersionedFileSyncTest {

    private static final String MARKER = VersionedFileSync.CONFIG_MARKER;

    private static VersionedFileSync.Request request(String installed, String bundled,
                                                     Integer installedVersion,
                                                     Map<String, String> snapshot) {
        return new VersionedFileSync.Request(
                installed,
                bundled,
                MARKER,
                2,
                installedVersion,
                snapshot == null ? null : 1,
                snapshot,
                true,
                false,
                Set.of());
    }

    private static Map<String, String> snapshotOf(String yaml) {
        return VersionedFileSync.canonicalValues(yaml, Set.of(MARKER));
    }

    // ------------------------------------------------------------------
    // The four cases named in the plan
    // ------------------------------------------------------------------

    @Test
    void versionBumpAppliesUpstreamChanges() {
        String installed = """
                config-version: 1
                dialog:
                  accent: "old"
                  preset: arctic
                """;
        String bundled = """
                config-version: 2
                dialog:
                  accent: "new"
                  preset: arctic
                """;
        Map<String, String> snapshot = snapshotOf("""
                dialog:
                  accent: "old"
                  preset: arctic
                """);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, snapshot));

        assertEquals(VersionedFileSync.Mode.UPGRADE, outcome.mode());
        assertEquals(List.of("dialog.accent"), outcome.updatedKeys());
        assertTrue(outcome.keptKeys().isEmpty());
        assertTrue(outcome.text().contains("accent: \"new\""), outcome.text());
        assertFalse(outcome.text().contains("accent: \"old\""), outcome.text());
        assertTrue(outcome.text().contains("config-version: 2"), outcome.text());
    }

    @Test
    void customisedKeysSurvive() {
        String installed = """
                config-version: 1
                dialog:
                  accent: "mine"
                  preset: arctic
                """;
        String bundled = """
                config-version: 2
                dialog:
                  accent: "new"
                  preset: arctic
                """;
        Map<String, String> snapshot = snapshotOf("""
                dialog:
                  accent: "old"
                  preset: arctic
                """);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, snapshot));

        assertEquals(VersionedFileSync.Mode.UPGRADE, outcome.mode());
        assertTrue(outcome.updatedKeys().isEmpty());
        assertEquals(List.of("dialog.accent"), outcome.keptKeys());
        assertTrue(outcome.text().contains("accent: \"mine\""), outcome.text());
        assertFalse(outcome.text().contains("accent: \"new\""), outcome.text());
        assertTrue(outcome.text().contains("config-version: 2"), outcome.text());
    }

    @Test
    void firstRunChangesNothing() {
        String installed = """
                language: "en"
                dialog:
                  accent: "mine"
                """;
        String bundled = """
                config-version: 2
                language: "en"
                dialog:
                  accent: "new"
                """;

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, null, null));

        assertEquals(VersionedFileSync.Mode.FIRST_RUN, outcome.mode());
        assertTrue(outcome.updatedKeys().isEmpty());
        assertTrue(outcome.keptKeys().isEmpty());
        // No existing value was touched ...
        assertTrue(outcome.text().contains("accent: \"mine\""), outcome.text());
        assertFalse(outcome.text().contains("accent: \"new\""), outcome.text());
        // ... only the version marker was added.
        assertTrue(outcome.text().contains("config-version: 2"), outcome.text());
    }

    @Test
    void missingKeysAreStillInserted() {
        String installed = """
                config-version: 1
                language: "en"
                """;
        String bundled = """
                config-version: 2
                language: "en"
                dialog:
                  accent: "new"
                """;
        Map<String, String> snapshot = snapshotOf("""
                language: "en"
                """);

        // The text merge inserts the missing section ...
        String merged = ConfigUpdater.mergeDefaultKeys(installed, bundled);
        assertNotNull(merged);
        assertTrue(merged.contains("accent: \"new\""), merged);

        // ... and the version sync leaves the freshly inserted key alone
        // (it is new upstream, not an updated value).
        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(merged, bundled, 1, snapshot));
        assertEquals(VersionedFileSync.Mode.UPGRADE, outcome.mode());
        assertTrue(outcome.updatedKeys().isEmpty());
        assertTrue(outcome.keptKeys().isEmpty());
        assertTrue(outcome.text().contains("accent: \"new\""), outcome.text());
    }

    // ------------------------------------------------------------------
    // Supporting behaviour
    // ------------------------------------------------------------------

    @Test
    void commentsAndInlineCommentsSurviveAnUpdate() {
        String installed = """
                # my header
                config-version: 1

                dialog:
                  # which shade to use
                  accent: "old"   # inline comment stays
                  preset: arctic
                """;
        String bundled = """
                config-version: 2
                dialog:
                  accent: "new"
                  preset: arctic
                """;
        Map<String, String> snapshot = snapshotOf("""
                dialog:
                  accent: "old"
                  preset: arctic
                """);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, snapshot));

        assertTrue(outcome.text().contains("# my header"), outcome.text());
        assertTrue(outcome.text().contains("# which shade to use"), outcome.text());
        assertTrue(outcome.text().contains("accent: \"new\"   # inline comment stays"), outcome.text());
        assertTrue(outcome.text().contains("preset: arctic"), outcome.text());
    }

    @Test
    void unchangedUpstreamValuesAreNotReported() {
        String installed = """
                config-version: 1
                language: "en"
                """;
        String bundled = """
                config-version: 2
                language: "en"
                """;
        Map<String, String> snapshot = snapshotOf("language: \"en\"");

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, snapshot));

        assertEquals(VersionedFileSync.Mode.UPGRADE, outcome.mode());
        assertTrue(outcome.updatedKeys().isEmpty());
        assertTrue(outcome.keptKeys().isEmpty());
    }

    @Test
    void upToDateFilesAreLeftAlone() {
        String installed = """
                config-version: 2
                language: "en"
                """;
        String bundled = """
                config-version: 2
                language: "en"
                """;
        Map<String, String> snapshot = snapshotOf("language: \"en\"");

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 2, snapshot));

        assertEquals(VersionedFileSync.Mode.UP_TO_DATE, outcome.mode());
        assertEquals(installed, outcome.text());
    }

    @Test
    void optingOutLeavesEverythingAlone() {
        String installed = """
                config-version: 1
                language: "en"
                """;
        String bundled = """
                config-version: 2
                language: "de"
                """;
        Map<String, String> snapshot = snapshotOf("language: \"en\"");

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(new VersionedFileSync.Request(
                installed, bundled, MARKER, 2, 1, 1, snapshot, false, false, Set.of()));

        assertEquals(VersionedFileSync.Mode.DISABLED, outcome.mode());
        assertEquals(installed, outcome.text());
    }

    @Test
    void forcedResyncOverwritesEverything() {
        String installed = """
                config-version: 1
                language: "mine"
                dialog:
                  accent: "mine"
                """;
        String bundled = """
                config-version: 2
                language: "en"
                dialog:
                  accent: "new"
                """;
        Map<String, String> snapshot = snapshotOf("""
                language: "en"
                dialog:
                  accent: "old"
                """);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(new VersionedFileSync.Request(
                installed, bundled, MARKER, 2, 1, 1, snapshot, true, true, Set.of()));

        assertEquals(VersionedFileSync.Mode.RESYNC, outcome.mode());
        assertTrue(outcome.text().contains("language: \"en\""), outcome.text());
        assertTrue(outcome.text().contains("accent: \"new\""), outcome.text());
        assertFalse(outcome.text().contains("mine"), outcome.text());
        assertTrue(outcome.text().contains("config-version: 2"), outcome.text());
    }

    @Test
    void aMissingStateFileDoesNotTouchAnything() {
        String installed = """
                config-version: 1
                language: "mine"
                """;
        String bundled = """
                config-version: 2
                language: "en"
                """;

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, null));

        assertEquals(VersionedFileSync.Mode.RECOVERED, outcome.mode());
        assertEquals(installed, outcome.text());
    }

    @Test
    void localeValuesAreComparedAsRawStrings() {
        String installed = """
                locale-version: 1
                prefix: "<red>old</red>"
                """;
        String bundled = """
                locale-version: 2
                prefix: "<red>new</red>"
                """;
        Map<String, String> snapshot = snapshotOf("prefix: \"<red>old</red>\"");

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(new VersionedFileSync.Request(
                installed, bundled, VersionedFileSync.LOCALE_MARKER, 2, 1, 1, snapshot, true, false, Set.of()));

        assertEquals(List.of("prefix"), outcome.updatedKeys());
        assertTrue(outcome.text().contains("prefix: \"<red>new</red>\""), outcome.text());
    }

    @Test
    void listValuesAreComparedAsAWhole() {
        String installed = """
                config-version: 1
                freeze:
                  allowed-commands:
                    - "msg"
                    - "r"
                """;
        String bundled = """
                config-version: 2
                freeze:
                  allowed-commands:
                    - "msg"
                """;
        Map<String, String> snapshot = snapshotOf("""
                freeze:
                  allowed-commands:
                    - "msg"
                    - "r"
                """);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, snapshot));

        assertEquals(List.of("freeze.allowed-commands"), outcome.updatedKeys());
        assertFalse(outcome.text().contains("- \"r\""), outcome.text());
        assertTrue(outcome.text().contains("- \"msg\""), outcome.text());
    }

    @Test
    void bundledConfigIsAFixedPointOfTheSync() throws Exception {
        String bundled;
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in, "bundled config.yml not on test classpath");
            bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        Map<String, String> snapshot = VersionedFileSync.canonicalValues(bundled, Set.of(MARKER));
        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(new VersionedFileSync.Request(
                bundled, bundled, MARKER, 1, 1, 1, snapshot, true, false, Set.of()));

        assertEquals(VersionedFileSync.Mode.UP_TO_DATE, outcome.mode());
        assertEquals(bundled, outcome.text());
    }

    @Test
    void bundledConfigMergesWithItselfUnchanged() throws Exception {
        String bundled;
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in, "bundled config.yml not on test classpath");
            bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertNull(ConfigUpdater.mergeDefaultKeys(bundled, bundled));
    }

    @Test
    void theVersionMarkerIsNeverCompared() {
        Map<String, String> values = VersionedFileSync.canonicalValues("config-version: 7\nlanguage: \"en\"\n", Set.of(MARKER));
        assertFalse(values.containsKey("config-version"));
        assertEquals("en", values.get("language"));
    }

    // ------------------------------------------------------------------
    // Wrapped (multi-line) scalars
    // ------------------------------------------------------------------

    /**
     * Regression test: a plain scalar that was wrapped over two lines must be
     * replaced as a whole. Replacing only its first line left the continuation
     * line behind as orphaned garbage, which broke the YAML of the owner's
     * locale file (the plugin then loaded an empty locale).
     */
    @Test
    void aWrappedScalarIsReplacedCompletely() {
        String installed = """
                locale-version: 1
                gui:
                  punish-theme:
                    category-body: <muted>Select a category. Options outside your rank or duration
                      limit are disabled.</muted>
                    other: "<muted>untouched</muted>"
                """;
        String bundled = """
                locale-version: 2
                gui:
                  punish-theme:
                    category-body: "<muted>Select a category. Options outside your rank or duration limit are locked.</muted>"
                    other: "<muted>untouched</muted>"
                """;
        Map<String, String> snapshot = snapshotOf("""
                gui:
                  punish-theme:
                    category-body: <muted>Select a category. Options outside your rank or duration limit are disabled.</muted>
                    other: "<muted>untouched</muted>"
                """);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, snapshot));

        assertEquals(VersionedFileSync.Mode.UPGRADE, outcome.mode());
        assertEquals(List.of("gui.punish-theme.category-body"), outcome.updatedKeys());
        assertFalse(outcome.text().contains("limit are disabled"), outcome.text());
        assertTrue(outcome.text().contains("are locked"), outcome.text());
        // The continuation line must be gone, not left behind as garbage.
        assertFalse(outcome.text().contains("\n      limit are disabled."), outcome.text());
        // The result must still be valid YAML.
        assertNull(YamlHealth.validate(outcome.text()), outcome.text());
    }

    @Test
    void aWrappedBundledScalarIsCopiedCompletely() {
        String installed = """
                locale-version: 1
                gui:
                  punish-theme:
                    category-body: "<muted>old</muted>"
                """;
        String bundled = """
                locale-version: 2
                gui:
                  punish-theme:
                    category-body: <muted>Select a category. Options outside your rank or duration
                      limit are locked.</muted>
                """;
        Map<String, String> snapshot = snapshotOf("""
                gui:
                  punish-theme:
                    category-body: "<muted>old</muted>"
                """);

        VersionedFileSync.Outcome outcome = VersionedFileSync.sync(request(installed, bundled, 1, snapshot));

        assertTrue(outcome.text().contains("limit are locked"), outcome.text());
        assertNull(YamlHealth.validate(outcome.text()), outcome.text());
    }

    @Test
    void aWrappedScalarIsDetectedAsOneValue() {
        List<String> lines = YamlText.splitLines("""
                key: first line
                  second line
                other: value
                """);
        assertEquals(0, YamlText.findKeyLine(lines, "key"));
        assertEquals(2, YamlText.scalarValueEnd(lines, 0));
    }

    @Test
    void aQuotedScalarIsOneLineOnly() {
        List<String> lines = YamlText.splitLines("""
                key: "one line"
                other: value
                """);
        assertEquals(1, YamlText.scalarValueEnd(lines, 0));
    }
}
