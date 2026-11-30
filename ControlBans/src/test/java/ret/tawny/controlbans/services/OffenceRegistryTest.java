package ret.tawny.controlbans.services;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.PunishmentType;

import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the {@code offences.yml} parser.
 *
 * <p>The parser is the only thing standing between a typo in the user's config
 * and a broken punishment menu, so every rejection path gets a test. The
 * parsing methods are package-private statics on purpose — they are pure and
 * need no server.</p>
 */
class OffenceRegistryTest {

    private final List<String> warnings = new ArrayList<>();

    private Consumer<String> sink() {
        return warnings::add;
    }

    private void clearWarnings() {
        warnings.clear();
    }

    private static ConfigurationSection section(String yaml, String path) {
        return YamlConfiguration.loadConfiguration(new StringReader(yaml)).getConfigurationSection(path);
    }

    // =========================================================================
    //  Categories
    // =========================================================================

    @Test
    void categoriesAreParsedWithAllTheirFields() {
        clearWarnings();
        String yaml = """
                categories:
                  chat:
                    name: "<text>Chat</text>"
                    description: "<muted>Chat offences</muted>"
                    icon: BOOK
                    sprite: "item/book"
                    head: Notch
                    permission: "controlbans.offence.chat"
                    order: 2
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());

        assertEquals(1, parsed.size());
        assertTrue(warnings.isEmpty(), "no warnings expected: " + warnings);
        OffenceCategory category = parsed.get("chat");
        assertNotNull(category);
        assertEquals("chat", category.id());
        assertEquals("<text>Chat</text>", category.name());
        assertEquals("<muted>Chat offences</muted>", category.description());
        assertEquals(Material.BOOK, category.icon());
        assertEquals("item/book", category.sprite());
        assertEquals("Notch", category.head());
        assertEquals("controlbans.offence.chat", category.permission());
        assertEquals(2, category.order());
    }

    @Test
    void categoryIdsAreLowerCased() {
        clearWarnings();
        String yaml = """
                categories:
                  CHAT:
                    name: "Chat"
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertTrue(parsed.containsKey("chat"), "expected lower-cased key, got: " + parsed.keySet());
    }

    @Test
    void aHiddenCategoryIsParsedAndKeptOutOfTheMenu() {
        clearWarnings();
        String yaml = """
                categories:
                  chat:
                    name: "Chat"
                  staff:
                    name: "Staff"
                    hidden: true
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertEquals(2, parsed.size());
        assertFalse(parsed.get("chat").hidden(), "a category is visible by default");
        assertTrue(parsed.get("chat").isVisible());
        assertTrue(parsed.get("staff").hidden(), "hidden: true must be read");
        assertFalse(parsed.get("staff").isVisible());
    }

    @Test
    void missingCategoryNameFallsBackToTheId() {
        clearWarnings();
        String yaml = """
                categories:
                  game:
                    description: "Gameplay"
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertEquals("game", parsed.get("game").name());
    }

    @Test
    void categoriesAreSortedByOrder() {
        clearWarnings();
        String yaml = """
                categories:
                  third:
                    name: "Third"
                    order: 30
                  first:
                    name: "First"
                    order: 10
                  second:
                    name: "Second"
                    order: 20
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertEquals(List.of("first", "second", "third"), List.copyOf(parsed.keySet()));
    }

    @Test
    void aMissingCategoriesSectionWarnsAndYieldsNothing() {
        clearWarnings();
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(null, sink());
        assertTrue(parsed.isEmpty());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("missing the 'categories' section"));
    }

    @Test
    void aJunkCategoryEntryIsSkippedWithAWarning() {
        clearWarnings();
        String yaml = """
                categories:
                  not-a-section: "hello"
                  good:
                    name: "Good"
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertEquals(1, parsed.size());
        assertTrue(parsed.containsKey("good"));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not-a-section")));
    }

    @Test
    void anUnknownCategoryIconFallsBackToPaper() {
        clearWarnings();
        String yaml = """
                categories:
                  chat:
                    name: "Chat"
                    icon: "NOT_A_MATERIAL"
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertEquals(Material.PAPER, parsed.get("chat").icon());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("unknown icon material")));
    }

    @Test
    void anInvalidHeadNameIsDropped() {
        clearWarnings();
        String yaml = """
                categories:
                  chat:
                    name: "Chat"
                    head: "not a valid name!"
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertNull(parsed.get("chat").head());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not a valid player name")));
    }

    @Test
    void aBlankHeadIsSimplyAbsent() {
        clearWarnings();
        String yaml = """
                categories:
                  chat:
                    name: "Chat"
                    head: "   "
                """;
        Map<String, OffenceCategory> parsed = OffenceRegistry.parseCategories(section(yaml, "categories"), sink());
        assertNull(parsed.get("chat").head());
        assertTrue(warnings.isEmpty(), "no warnings expected: " + warnings);
    }

    // =========================================================================
    //  Offences
    // =========================================================================

    private static Map<String, OffenceCategory> oneCategory() {
        return Map.of("chat", new OffenceCategory("chat", "Chat", "", Material.BOOK, null, null, "", true, false, 0));
    }

    @Test
    void offencesAreParsedWithAllTheirFields() {
        clearWarnings();
        String yaml = """
                offences:
                  chat:
                    spam:
                      name: "<text>Spam</text>"
                      description: "<muted>Too much chat</muted>"
                      icon: HOPPER
                      sprite: "item/hopper"
                      head: Steve
                      permission: "controlbans.offence.spam"
                      reason: "Spam"
                      reason-template: "{offence} ({tier}): {reason}"
                      decay-days: 30
                      counts-towards-history: false
                      tiers:
                        - tier: 0
                          label: "First offence"
                          actions: ["TEMPMUTE 1h"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());

        assertEquals(1, parsed.size());
        assertTrue(warnings.isEmpty(), "no warnings expected: " + warnings);
        Offence offence = parsed.get("chat.spam");
        assertNotNull(offence);
        assertEquals("chat.spam", offence.id());
        assertEquals("chat", offence.categoryId());
        assertEquals("<text>Spam</text>", offence.name());
        assertEquals("<muted>Too much chat</muted>", offence.description());
        assertEquals(Material.HOPPER, offence.icon());
        assertEquals("item/hopper", offence.sprite());
        assertEquals("Steve", offence.head());
        assertEquals("controlbans.offence.spam", offence.permission());
        assertEquals("Spam", offence.reason());
        assertEquals("{offence} ({tier}): {reason}", offence.reasonTemplate());
        assertEquals(30, offence.decayDays());
        assertFalse(offence.countsTowardsHistory());
        assertEquals(1, offence.tierCount());
    }

    @Test
    void theOffenceIdIsTheCategoryAndTheOffenceName() {
        clearWarnings();
        String yaml = """
                offences:
                  chat:
                    spam:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());
        assertTrue(parsed.containsKey("chat.spam"), "expected chat.spam, got: " + parsed.keySet());
    }

    @Test
    void anOffenceUnderAnUnknownCategoryIsSkipped() {
        clearWarnings();
        String yaml = """
                offences:
                  nope:
                    broken:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());
        assertTrue(parsed.isEmpty());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("unknown category")));
    }

    @Test
    void anOffenceWithoutUsableTiersIsSkipped() {
        clearWarnings();
        String yaml = """
                offences:
                  chat:
                    broken:
                      tiers:
                        - tier: 0
                          actions: ["NOT_A_PUNISHMENT"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());
        assertTrue(parsed.isEmpty());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("no usable tier")));
    }

    @Test
    void aMissingOffencesSectionWarnsAndYieldsNothing() {
        clearWarnings();
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(null, oneCategory(), sink());
        assertTrue(parsed.isEmpty());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("missing the 'offences' section"));
    }

    @Test
    void offenceIdsAreLowerCased() {
        clearWarnings();
        String yaml = """
                offences:
                  CHAT:
                    SPAM:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());
        assertTrue(parsed.containsKey("chat.spam"), "expected lower-cased key, got: " + parsed.keySet());
    }

    @Test
    void theDecayWindowDefaultsToTheGlobalValue() {
        clearWarnings();
        String yaml = """
                offences:
                  chat:
                    spam:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());
        assertEquals(-1, parsed.get("chat.spam").decayDays());
        assertTrue(parsed.get("chat.spam").countsTowardsHistory());
    }

    @Test
    void aJunkOffenceEntryIsSkippedWithAWarning() {
        clearWarnings();
        String yaml = """
                offences:
                  chat:
                    not-a-section: "hello"
                    good:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());
        assertEquals(1, parsed.size());
        assertTrue(parsed.containsKey("chat.good"));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not-a-section")));
    }

    @Test
    void aJunkCategoryUnderOffencesIsSkippedWithAWarning() {
        clearWarnings();
        String yaml = """
                offences:
                  not-a-section: "hello"
                  chat:
                    spam:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        Map<String, Offence> parsed = OffenceRegistry.parseOffences(section(yaml, "offences"), oneCategory(), sink());
        assertEquals(1, parsed.size());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not-a-section")));
    }

    // =========================================================================
    //  Tiers
    // =========================================================================

    @Test
    void tiersAreParsedWithTheirActions() {
        clearWarnings();
        String yaml = """
                tiers:
                  - tier: 0
                    label: "First offence"
                    actions: ["TEMPMUTE 1h"]
                  - tier: 1
                    label: "Repeat offence"
                    actions: ["TEMPBAN 7d", "WARN"]
                """;
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam",
                YamlConfiguration.loadConfiguration(new StringReader(yaml)).getMapList("tiers"), sink());

        assertEquals(2, tiers.size());
        assertTrue(warnings.isEmpty(), "no warnings expected: " + warnings);
        assertEquals(0, tiers.get(0).tier());
        assertEquals("First offence", tiers.get(0).label());
        assertEquals(PunishmentType.TEMPMUTE, tiers.get(0).actions().get(0).type());
        assertEquals(3600L, tiers.get(0).actions().get(0).durationSeconds());
        assertFalse(tiers.get(0).actions().get(0).permanent());

        assertEquals(1, tiers.get(1).tier());
        assertEquals(2, tiers.get(1).actions().size());
        assertEquals(PunishmentType.TEMPBAN, tiers.get(1).actions().get(0).type());
        assertEquals(604800L, tiers.get(1).actions().get(0).durationSeconds());
        assertEquals(PunishmentType.WARN, tiers.get(1).actions().get(1).type());
        assertTrue(tiers.get(1).actions().get(1).permanent());
    }

    @Test
    void aTierWithoutAnExplicitIndexUsesItsPosition() {
        clearWarnings();
        String yaml = """
                tiers:
                  - label: "First"
                    actions: ["KICK"]
                  - label: "Second"
                    actions: ["BAN"]
                """;
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam",
                YamlConfiguration.loadConfiguration(new StringReader(yaml)).getMapList("tiers"), sink());
        assertEquals(2, tiers.size());
        assertEquals(0, tiers.get(0).tier());
        assertEquals(1, tiers.get(1).tier());
    }

    @Test
    void aTierIndexGivenAsTextIsParsed() {
        clearWarnings();
        String yaml = """
                tiers:
                  - tier: "2"
                    actions: ["BAN"]
                """;
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam",
                YamlConfiguration.loadConfiguration(new StringReader(yaml)).getMapList("tiers"), sink());
        assertEquals(1, tiers.size());
        assertEquals(2, tiers.get(0).tier());
    }

    @Test
    void aNonNumericTierIndexFallsBackToThePosition() {
        clearWarnings();
        String yaml = """
                tiers:
                  - tier: "banana"
                    actions: ["KICK"]
                """;
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam",
                YamlConfiguration.loadConfiguration(new StringReader(yaml)).getMapList("tiers"), sink());
        assertEquals(1, tiers.size());
        assertEquals(0, tiers.get(0).tier());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("is not a number")));
    }

    @Test
    void aSingleActionMayBeGivenAsAString() {
        clearWarnings();
        String yaml = """
                tiers:
                  - tier: 0
                    actions: "TEMPMUTE 1h"
                """;
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam",
                YamlConfiguration.loadConfiguration(new StringReader(yaml)).getMapList("tiers"), sink());
        assertEquals(1, tiers.size());
        assertEquals(PunishmentType.TEMPMUTE, tiers.get(0).actions().get(0).type());
    }

    @Test
    void anInvalidActionIsSkippedButTheTierSurvives() {
        clearWarnings();
        String yaml = """
                tiers:
                  - tier: 0
                    actions: ["NOT_A_PUNISHMENT", "TEMPMUTE 1h"]
                """;
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam",
                YamlConfiguration.loadConfiguration(new StringReader(yaml)).getMapList("tiers"), sink());
        assertEquals(1, tiers.size());
        assertEquals(1, tiers.get(0).actions().size());
        assertEquals(PunishmentType.TEMPMUTE, tiers.get(0).actions().get(0).type());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("is invalid")));
    }

    @Test
    void aTierWithoutAnyValidActionIsSkipped() {
        clearWarnings();
        String yaml = """
                tiers:
                  - tier: 0
                    actions: ["NOT_A_PUNISHMENT"]
                  - tier: 1
                    actions: ["KICK"]
                """;
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam",
                YamlConfiguration.loadConfiguration(new StringReader(yaml)).getMapList("tiers"), sink());
        assertEquals(1, tiers.size());
        assertEquals(1, tiers.get(0).tier());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("has no valid action")));
    }

    @Test
    void anOffenceWithoutTiersWarns() {
        clearWarnings();
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam", List.of(), sink());
        assertTrue(tiers.isEmpty());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("has no 'tiers'"));
    }

    @Test
    void aNullTierListWarns() {
        clearWarnings();
        List<OffenceTier> tiers = OffenceRegistry.parseTiers("chat.spam", null, sink());
        assertTrue(tiers.isEmpty());
        assertEquals(1, warnings.size());
    }

    // =========================================================================
    //  The bundled offences.yml
    // =========================================================================

    /**
     * The shipped default file must actually load.
     *
     * <p>Regression guard: a "." inside a YAML key is a path separator for
     * Bukkit, so a flat {@code chat.spamming:} key is read as a nested
     * {@code chat -> spamming} path. When the offences were flat, the file
     * parsed into zero offences and the whole punishment menu came up empty.
     * </p>
     */
    @Test
    void theBundledOffencesFileLoadsEveryOffence() throws Exception {
        String text;
        try (InputStream in = getClass().getResourceAsStream("/offences.yml")) {
            assertNotNull(in, "bundled offences.yml not on test classpath");
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(text));
        List<String> warnings = new ArrayList<>();
        Map<String, OffenceCategory> categories =
                OffenceRegistry.parseCategories(yaml.getConfigurationSection("categories"), warnings::add);
        Map<String, Offence> offences =
                OffenceRegistry.parseOffences(yaml.getConfigurationSection("offences"), categories, warnings::add);

        assertTrue(warnings.isEmpty(), "the bundled file must not produce warnings: " + warnings);
        assertEquals(4, categories.size(), "the bundled file ships four categories");
        assertTrue(offences.size() >= 15, "expected the full offence taxonomy, got: " + offences.keySet());

        // Every offence must belong to a known category and carry a ladder.
        for (Offence offence : offences.values()) {
            assertTrue(categories.containsKey(offence.categoryId()),
                    offence.id() + " points at an unknown category");
            assertTrue(offence.tierCount() > 0, offence.id() + " has no tiers");
        }

        // Spot-check a few ids that the UI and the database use.
        assertTrue(offences.containsKey("chat.spamming"), "missing chat.spamming");
        assertTrue(offences.containsKey("voice.toxicity"), "missing voice.toxicity");
        assertTrue(offences.containsKey("game.cheating"), "missing game.cheating");
        assertTrue(offences.containsKey("misc.ban-evasion"), "missing misc.ban-evasion");
    }
}
