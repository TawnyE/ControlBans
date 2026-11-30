package ret.tawny.controlbans.services;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.DynamicTest;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.util.VanillaSprites;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the bundled {@code offences.yml}.
 *
 * <p>The menu looked broken because a few sprite paths pointed at textures that
 * never existed ({@code item/juke_box}, {@code item/tnt}, …): the client
 * draws its "missing texture" box for them. Every bundled sprite is therefore
 * checked against the list of real vanilla textures.</p>
 */
class BundledOffencesTest {

    private static final Path PROJECT_ROOT = Path.of("").toAbsolutePath();
    private static final Path OFFENCES = PROJECT_ROOT.resolve("src/main/resources/offences.yml");
    private static final Path CONFIG = PROJECT_ROOT.resolve("src/main/resources/config.yml");
    private static final Path ESCALATION = PROJECT_ROOT.resolve("src/main/resources/escalation.yml");

    private static YamlConfiguration bundled(Path file) throws IOException {
        return YamlConfiguration.loadConfiguration(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
    }

    @TestFactory
    Stream<DynamicTest> everyBundledSpriteIsARealVanillaTexture() throws IOException {
        YamlConfiguration yaml = bundled(OFFENCES);
        Map<String, OffenceCategory> categories =
                OffenceRegistry.parseCategories(yaml.getConfigurationSection("categories"), warning -> {
                    throw new AssertionError("the bundled offences.yml must not produce warnings: " + warning);
                });
        Map<String, Offence> offences =
                OffenceRegistry.parseOffences(yaml.getConfigurationSection("offences"), categories, warning -> {
                    throw new AssertionError("the bundled offences.yml must not produce warnings: " + warning);
                });

        List<DynamicTest> tests = new ArrayList<>();
        for (OffenceCategory category : categories.values()) {
            if (category.sprite() != null) {
                tests.add(DynamicTest.dynamicTest("category " + category.id(), () ->
                        assertRealSprite(category.sprite())));
            }
        }
        for (Offence offence : offences.values()) {
            if (offence.sprite() != null) {
                tests.add(DynamicTest.dynamicTest("offence " + offence.id(), () ->
                        assertRealSprite(offence.sprite())));
            }
        }
        return tests.stream();
    }

    private static void assertRealSprite(String sprite) {
        assertTrue(VanillaSprites.isKnown(sprite, null),
                "the sprite '" + sprite + "' is not a vanilla texture — the client would draw the missing-texture box");
        assertEquals(sprite, VanillaSprites.correct(sprite, null),
                "the sprite '" + sprite + "' is in the wrong folder");
    }

    @Test
    void theBundledFileHasNoBrokenSprites() throws IOException {
        YamlConfiguration yaml = bundled(OFFENCES);
        ConfigurationSection categories = yaml.getConfigurationSection("categories");
        assertNotNull(categories);
        for (String id : categories.getKeys(false)) {
            String sprite = categories.getConfigurationSection(id).getString("sprite");
            if (sprite == null) continue;
            assertTrue(VanillaSprites.isKnown(sprite, null), "broken sprite in category " + id + ": " + sprite);
        }
    }

    @Test
    void theLegacyMenuIsOffByDefault() throws IOException {
        YamlConfiguration yaml = bundled(CONFIG);
        assertFalse(yaml.getBoolean("punish.legacy-presets-enabled", true),
                "the legacy preset menu must be off by default");
    }

    @Test
    void theBundledEscalationFileShipsNoPresets() throws IOException {
        YamlConfiguration yaml = bundled(ESCALATION);
        ConfigurationSection presets = yaml.getConfigurationSection("presets");
        assertNotNull(presets, "escalation.yml must have a presets section (it may be empty)");
        assertTrue(presets.getKeys(false).isEmpty(),
                "the bundled escalation.yml must not ship presets any more: " + presets.getKeys(false));
    }
}
