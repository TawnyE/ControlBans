package ret.tawny.controlbans.ui;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ui.menu.MenuDefinition;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the bundled {@code menu.yml}.
 *
 * <p>The file is the owner's lever on the whole punishment UI. Its defaults
 * have to describe exactly the menu that shipped before the file existed —
 * otherwise every existing installation would look different after the
 * update.</p>
 */
class BundledMenuTest {

    private static final Path PROJECT_ROOT = Path.of("").toAbsolutePath();
    private static final Path MENU = PROJECT_ROOT.resolve("src/main/resources/menu.yml");

    private static MenuDefinition bundled() throws IOException {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(
                Files.readString(MENU, StandardCharsets.UTF_8)));
        List<String> warnings = new ArrayList<>();
        MenuDefinition definition = MenuManager.parse(yaml, warnings::add);
        assertTrue(warnings.isEmpty(), "the bundled menu.yml must not produce warnings: " + warnings);
        return definition;
    }

    @Test
    void theBundledFileHasNoWarnings() throws IOException {
        assertNotNull(bundled());
    }

    @Test
    void theCategoryScreenKeepsItsOldLayout() throws IOException {
        MenuDefinition definition = bundled();
        MenuDefinition.Screen screen = definition.categories();
        assertEquals(27, screen.size());
        assertEquals(List.of(10, 11, 12, 13, 14, 15, 16), screen.slots());
        assertEquals(Integer.valueOf(22), screen.controlSlot("close"));
        assertNull(screen.controlSlot("back"));
    }

    @Test
    void theOffenceScreenKeepsItsOldLayout() throws IOException {
        MenuDefinition definition = bundled();
        MenuDefinition.Screen screen = definition.offences();
        assertEquals(54, screen.size());
        assertEquals(45, screen.slots().size());
        assertEquals(Integer.valueOf(45), screen.controlSlot("previous"));
        assertEquals(Integer.valueOf(48), screen.controlSlot("back"));
        assertEquals(Integer.valueOf(49), screen.controlSlot("close"));
        assertEquals(Integer.valueOf(53), screen.controlSlot("next"));
    }

    @Test
    void theTierScreenKeepsItsOldLayout() throws IOException {
        MenuDefinition definition = bundled();
        MenuDefinition.Screen screen = definition.tiers();
        assertEquals(54, screen.size());
        assertEquals(Integer.valueOf(48), screen.controlSlot("back"));
        assertEquals(Integer.valueOf(49), screen.controlSlot("close"));
    }

    @Test
    void theDialogLayoutKeepsItsOldValues() throws IOException {
        MenuDefinition definition = bundled();
        assertEquals(250, definition.dialog().buttonWidth());
        assertEquals(24, definition.dialog().iconSize());
        assertEquals(2, definition.dialog().columns());
    }

    @Test
    void everyControlAndEveryElementIsPresent() throws IOException {
        MenuDefinition definition = bundled();
        for (String control : List.of("back", "close", "previous", "next")) {
            assertNotNull(definition.control(control), "the control '" + control + "' is missing");
            assertTrue(definition.controlEnabled(control));
        }
        for (String element : List.of("recommended-marker", "locked-marker", "history-count",
                "offence-count", "tier-ladder", "notes-prompt", "click-hint")) {
            assertTrue(definition.element(element), "the element '" + element + "' is missing");
        }
    }

    @Test
    void theTitlesComeFromTheLocaleFileByDefault() throws IOException {
        MenuDefinition definition = bundled();
        assertNull(definition.categories().title());
        assertNull(definition.categories().body());
        assertNull(definition.offences().title());
        assertNull(definition.tiers().title());
    }
}
