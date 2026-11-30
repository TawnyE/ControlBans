package ret.tawny.controlbans.ui;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ui.menu.MenuDefinition;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the parser of {@code menu.yml}.
 *
 * <p>The menu file is the owner's lever on the whole punishment UI, so every
 * value it can hold has to be read exactly as it was written.</p>
 */
class MenuManagerTest {

    private final List<String> warnings = new ArrayList<>();

    private MenuDefinition parse(String yaml) {
        YamlConfiguration configuration =
                YamlConfiguration.loadConfiguration(new StringReader(yaml));
        return MenuManager.parse(configuration, warnings::add);
    }

    @Test
    void anEmptyFileFallsBackToTheBuiltInLayout() {
        MenuDefinition definition = parse("");
        assertEquals(27, definition.categories().size());
        assertEquals(54, definition.offences().size());
        assertEquals(List.of(10, 11, 12, 13, 14, 15, 16), definition.categories().slots());
        assertEquals(Integer.valueOf(22), definition.categories().controlSlot("close"));
        assertEquals(Integer.valueOf(49), definition.offences().controlSlot("close"));
        assertEquals(250, definition.dialog().buttonWidth());
        assertEquals(24, definition.dialog().iconSize());
        assertEquals(2, definition.dialog().columns());
    }

    @Test
    void theScreenSizeTheSlotsAndTheControlSlotsAreRead() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    categories:
                      size: 54
                      slots: [1, 2, 3]
                      control-slots:
                        close: 50
                        back: 49
                """);
        assertEquals(54, definition.categories().size());
        assertEquals(List.of(1, 2, 3), definition.categories().slots());
        assertEquals(Integer.valueOf(50), definition.categories().controlSlot("close"));
        assertEquals(Integer.valueOf(49), definition.categories().controlSlot("back"));
        assertNull(definition.categories().controlSlot("next"));
    }

    @Test
    void aSlotRangeIsExpanded() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    offences:
                      slots: "10-13"
                """);
        assertEquals(List.of(10, 11, 12, 13), definition.offences().slots());
    }

    @Test
    void anInvalidScreenSizeFallsBackToTheDefault() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    categories:
                      size: 40
                """);
        assertEquals(27, definition.categories().size());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not a valid inventory size")));
    }

    @Test
    void theTitleAndTheBodyOverrideTheLocale() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    categories:
                      title: "<accent>My</accent> menu"
                      body: "<muted>Pick one.</muted>"
                """);
        assertEquals("<accent>My</accent> menu", definition.categories().title());
        assertEquals("<muted>Pick one.</muted>", definition.categories().body());
    }

    @Test
    void anEmptyTitleMeansTheLocaleIsUsed() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    categories:
                      title: ""
                      body: ""
                """);
        assertNull(definition.categories().title());
        assertNull(definition.categories().body());
    }

    @Test
    void theElementsCanBeSwitchedOff() {
        MenuDefinition definition = parse("""
                menu:
                  elements:
                    recommended-marker: false
                    locked-marker: false
                """);
        assertFalse(definition.element("recommended-marker"));
        assertFalse(definition.element("locked-marker"));
        assertTrue(definition.element("history-count"));
    }

    @Test
    void aControlCanBeSwitchedOff() {
        MenuDefinition definition = parse("""
                menu:
                  controls:
                    close:
                      enabled: false
                    back:
                      enabled: true
                      icon: ARROW
                """);
        assertFalse(definition.controlEnabled("close"));
        assertTrue(definition.controlEnabled("back"));
        assertEquals(Material.ARROW, definition.control("back").icon());
        assertNull(definition.control("back").name());
    }

    @Test
    void theAppearanceAndTheDialogLayoutAreRead() {
        MenuDefinition definition = parse("""
                menu:
                  appearance:
                    filler: GRAY_STAINED_GLASS_PANE
                    filler-name: "."
                  dialog:
                    button-width: 300
                    icon-size: 32
                    columns: 3
                """);
        assertEquals(Material.GRAY_STAINED_GLASS_PANE, definition.appearance().filler());
        assertEquals(".", definition.appearance().fillerName());
        assertEquals(300, definition.dialog().buttonWidth());
        assertEquals(32, definition.dialog().iconSize());
        assertEquals(3, definition.dialog().columns());
    }

    @Test
    void aCategoryOverrideIsRead() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    categories:
                      overrides:
                        chat:
                          name: "<text>Chat rules</text>"
                          icon: BOOK
                          hidden: true
                          slot: 4
                """);
        MenuDefinition.Entry override = definition.categoryOverride("chat");
        assertNotNull(override);
        assertEquals("<text>Chat rules</text>", override.name());
        assertEquals(Material.BOOK, override.icon());
        assertTrue(override.hidden());
        assertEquals(Integer.valueOf(4), override.slot());
        assertNull(override.description(), "a field that is not set is inherited");
    }

    @Test
    void anOffenceOverrideIsReadThroughTheNestedIds() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    offences:
                      overrides:
                        chat:
                          spamming:
                            name: "<text>Flooding</text>"
                            permission: ""
                """);
        MenuDefinition.Entry override = definition.offenceOverride("chat.spamming");
        assertNotNull(override);
        assertEquals("<text>Flooding</text>", override.name());
        assertEquals("", override.permission(), "an empty permission removes the one from offences.yml");
        assertNull(override.hidden());
    }

    @Test
    void aTierOverrideIsReadThroughTheNestedIds() {
        MenuDefinition definition = parse("""
                menu:
                  screens:
                    tiers:
                      overrides:
                        chat:
                          spamming:
                            0:
                              name: "First time"
                """);
        MenuDefinition.Entry override = definition.tierOverride("chat.spamming", 0);
        assertNotNull(override);
        assertEquals("First time", override.name());
        assertNull(definition.tierOverride("chat.spamming", 1));
    }

    @Test
    void theRemovedPathsAreRead() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader("""
                removed:
                  - menu.screens.categories.slots
                """));
        assertEquals(java.util.Set.of("menu.screens.categories.slots"),
                MenuManager.removedPaths(yaml));
    }

    @Test
    void aRemovedBlockIsNeverTakenFromTheBundledDefault() {
        String userText = """
                removed:
                  - menu.screens.categories.slots

                menu:
                  screens:
                    categories:
                      size: 27
                """;
        String defaultText = """
                removed: []

                menu:
                  screens:
                    categories:
                      size: 27
                      slots: "10-16"
                """;
        String merged = ret.tawny.controlbans.config.ConfigUpdater.mergeDefaultKeys(
                userText, defaultText, MenuManager.removedPaths(
                        YamlConfiguration.loadConfiguration(new StringReader(userText))));
        assertNull(merged, "nothing changed — the block was never inserted");
        assertFalse(hasSlotsKey(userText), "the block is really gone from the user's file");
    }

    @Test
    void aRemovedBlockIsTakenOutOfTheUserFileToo() {
        String userText = """
                removed:
                  - menu.screens.categories.slots

                menu:
                  screens:
                    categories:
                      size: 27
                      slots: "10-16"
                """;
        String defaultText = """
                removed: []

                menu:
                  screens:
                    categories:
                      size: 27
                      slots: "10-16"
                """;
        String merged = ret.tawny.controlbans.config.ConfigUpdater.mergeDefaultKeys(
                userText, defaultText, MenuManager.removedPaths(
                        YamlConfiguration.loadConfiguration(new StringReader(userText))));
        assertNotNull(merged, "the block was removed from the user's file");
        assertFalse(hasSlotsKey(merged), merged);
        assertTrue(merged.contains("size: 27"), "the rest of the section stays: " + merged);
    }

    /** Whether the text still holds the {@code slots:} key itself. */
    private static boolean hasSlotsKey(String text) {
        return text.lines().anyMatch(line -> line.trim().startsWith("slots:"));
    }

    @Test
    void theSlotListAcceptsBothForms() {
        assertEquals(List.of(1, 2), MenuManager.parseSlots(List.of(1, 2), List.of(9)));
        assertEquals(List.of(1, 2, 3), MenuManager.parseSlots("1-3", List.of(9)));
        assertEquals(List.of(4), MenuManager.parseSlots("4", List.of(9)));
        assertEquals(List.of(9), MenuManager.parseSlots(null, List.of(9)));
        assertEquals(List.of(9), MenuManager.parseSlots("not a slot", List.of(9)));
    }
}
