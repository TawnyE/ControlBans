package ret.tawny.controlbans.services;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.config.ConfigUpdater;
import ret.tawny.controlbans.config.YamlText;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceCategory;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the "make it configurable" layer of the offence taxonomy.
 *
 * <p>Three things are checked here:</p>
 * <ul>
 *   <li>the per-offence switches {@code enabled}, {@code hidden} and
 *       {@code order},</li>
 *   <li>the {@code removed} list, which keeps a deleted offence deleted,</li>
 *   <li>the text-level removal the list relies on.</li>
 * </ul>
 */
class OffenceCustomisationTest {

    private final List<String> warnings = new ArrayList<>();

    private Map<String, OffenceCategory> categories() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader("""
                categories:
                  chat:
                    name: "Chat"
                  game:
                    name: "Game"
                """));
        return OffenceRegistry.parseCategories(yaml.getConfigurationSection("categories"), warnings::add);
    }

    private Map<String, Offence> offences(String yamlText) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(yamlText));
        return OffenceRegistry.parseOffences(yaml.getConfigurationSection("offences"), categories(), warnings::add);
    }

    // ------------------------------------------------------------------
    //  The per-offence switches
    // ------------------------------------------------------------------

    @Test
    void anOffenceIsEnabledAndVisibleByDefault() {
        Map<String, Offence> parsed = offences("""
                offences:
                  chat:
                    spam:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """);
        Offence offence = parsed.get("chat.spam");
        assertNotNull(offence);
        assertTrue(offence.enabled());
        assertFalse(offence.hidden());
        assertTrue(offence.isVisible());
    }

    @Test
    void aDisabledOffenceIsNotVisible() {
        Map<String, Offence> parsed = offences("""
                offences:
                  chat:
                    spam:
                      enabled: false
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """);
        Offence offence = parsed.get("chat.spam");
        assertNotNull(offence, "a disabled offence is still parsed — only the catalogue leaves it out");
        assertFalse(offence.enabled());
        assertFalse(offence.isVisible());
    }

    @Test
    void aHiddenOffenceIsNotVisibleButStaysUsable() {
        Map<String, Offence> parsed = offences("""
                offences:
                  chat:
                    spam:
                      hidden: true
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """);
        Offence offence = parsed.get("chat.spam");
        assertNotNull(offence);
        assertTrue(offence.enabled());
        assertTrue(offence.hidden());
        assertFalse(offence.isVisible());
        assertTrue(parsed.containsKey("chat.spam"), "a hidden offence stays in the registry");
    }

    @Test
    void theOffencesOfACategoryAreSortedByTheirOrder() {
        Map<String, Offence> parsed = offences("""
                offences:
                  chat:
                    third:
                      order: 30
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                    first:
                      order: 10
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                    second:
                      order: 20
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """);
        assertEquals(List.of("chat.first", "chat.second", "chat.third"), List.copyOf(parsed.keySet()));
    }

    @Test
    void offencesWithoutAnOrderKeepTheirFileOrder() {
        Map<String, Offence> parsed = offences("""
                offences:
                  chat:
                    alpha:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                    beta:
                      order: 0
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                    gamma:
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """);
        // alpha has the default order 0, beta the explicit order 0 — the tie
        // keeps the file order, so alpha stays in front of beta.
        assertEquals(List.of("chat.alpha", "chat.beta", "chat.gamma"), List.copyOf(parsed.keySet()));
    }

    @Test
    void aCategoryCanBeDisabledAndHidden() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader("""
                categories:
                  switched_off:
                    enabled: false
                  concealed:
                    hidden: true
                  normal:
                    name: "Normal"
                """));
        Map<String, OffenceCategory> parsed =
                OffenceRegistry.parseCategories(yaml.getConfigurationSection("categories"), warnings::add);
        assertFalse(parsed.get("switched_off").isVisible());
        assertFalse(parsed.get("concealed").isVisible());
        assertTrue(parsed.get("normal").isVisible());
    }

    // ------------------------------------------------------------------
    //  The removed list
    // ------------------------------------------------------------------

    @Test
    void theRemovedPathsAreCollected() {
        Set<String> paths = OffenceRegistry.removedPaths("""
                removed:
                  categories:
                    - old_category
                  offences:
                    - game.griefing
                    - game.teaming
                """);
        assertTrue(paths.contains("categories.old_category"));
        assertTrue(paths.contains("offences.old_category"));
        assertTrue(paths.contains("offences.game.griefing"));
        assertTrue(paths.contains("offences.game.teaming"));
    }

    @Test
    void withoutARemovedSectionNothingIsSkipped() {
        assertTrue(OffenceRegistry.removedPaths("categories: {}").isEmpty());
    }

    @Test
    void aRemovedOffenceIsNotTakenFromTheBundledDefault() {
        String userText = """
                offences:
                  game:
                    cheating:
                      name: "Cheating"
                      tiers:
                        - tier: 0
                          actions: ["BAN"]
                """;
        String defaultText = """
                offences:
                  game:
                    cheating:
                      name: "Cheating"
                      tiers:
                        - tier: 0
                          actions: ["BAN"]
                    griefing:
                      name: "Griefing"
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        String merged = ConfigUpdater.mergeDefaultKeys(userText, defaultText,
                Set.of("offences.game.griefing"));
        // The merge returns null when nothing changed — and nothing has to
        // change, because the removed offence is never taken from the default.
        String result = merged == null ? userText : merged;
        assertFalse(result.contains("griefing"),
                "a removed offence must not come back: " + result);
        assertTrue(result.contains("cheating"));
    }

    @Test
    void aRemovedOffenceIsRemovedFromTheUserFileToo() {
        String userText = """
                offences:
                  game:
                    griefing:
                      name: "Griefing"
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        String defaultText = """
                offences:
                  game:
                    cheating:
                      name: "Cheating"
                      tiers:
                        - tier: 0
                          actions: ["BAN"]
                """;
        String merged = ConfigUpdater.mergeDefaultKeys(userText, defaultText,
                Set.of("offences.game.griefing"));
        assertNotNull(merged);
        assertFalse(merged.contains("griefing"));
        assertTrue(merged.contains("cheating"), "the other offences are still back-filled");
    }

    @Test
    void aRemovedOffenceStaysGoneWhenTheWholeCategoryIsDeleted() {
        String userText = """
                categories:
                  chat:
                    name: "Chat"

                offences:
                  chat:
                    spam:
                      name: "Spam"
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        String defaultText = """
                categories:
                  chat:
                    name: "Chat"
                  game:
                    name: "Game"

                offences:
                  chat:
                    spam:
                      name: "Spam"
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                  game:
                    griefing:
                      name: "Griefing"
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        String merged = ConfigUpdater.mergeDefaultKeys(userText, defaultText,
                Set.of("offences.game.griefing"));
        assertNotNull(merged);
        assertFalse(merged.contains("griefing"),
                "the removed offence must not come back: " + merged);
        assertFalse(merged.contains("Griefing"),
                "the removed offence must not come back: " + merged);
    }

    @Test
    void theParentOfARemovedOffenceIsCleanedUpWhenItBecomesEmpty() {
        String userText = """
                offences:
                  game:
                    griefing:
                      name: "Griefing"
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                """;
        String defaultText = """
                offences:
                  game:
                    griefing:
                      name: "Griefing"
                      tiers:
                        - tier: 0
                          actions: ["KICK"]
                    cheating:
                      name: "Cheating"
                      tiers:
                        - tier: 0
                          actions: ["BAN"]
                """;
        String merged = ConfigUpdater.mergeDefaultKeys(userText, defaultText,
                Set.of("offences.game.griefing", "offences.game.cheating"));
        assertNotNull(merged);
        assertFalse(merged.contains("griefing"));
        assertFalse(merged.contains("cheating"));
        // "offences" itself stays, so the file never loses its section.
        assertTrue(merged.contains("offences:"));
    }

    // ------------------------------------------------------------------
    //  The text-level removal
    // ------------------------------------------------------------------

    @Test
    void aKeyIsRemovedWithItsCommentBlock() {
        String text = """
                categories:
                  chat:
                    name: "Chat"
                  game:
                    name: "Game"
                """;
        String result = YamlText.removeKey(text, "categories.game");
        assertFalse(result.contains("Game"));
        assertTrue(result.contains("Chat"));
        assertTrue(result.contains("categories:"));
    }

    @Test
    void removingAMissingKeyChangesNothing() {
        String text = "categories:\n  chat:\n    name: \"Chat\"\n";
        assertEquals(text, YamlText.removeKey(text, "categories.nope"));
    }

    @Test
    void theNewlineConventionIsKept() {
        String text = "categories:\r\n  chat:\r\n    name: \"Chat\"\r\n";
        String result = YamlText.removeKey(text, "categories.chat");
        assertFalse(result.contains("Chat"));
        assertTrue(result.contains("\r\n"));
    }
}
