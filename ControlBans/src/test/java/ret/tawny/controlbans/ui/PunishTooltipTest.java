package ret.tawny.controlbans.ui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.locale.LocaleManager;

import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for the punish menu's tooltip.
 *
 * <p>The descriptions of a category and an offence are MiniMessage. They used
 * to be inserted as plain text, so the tooltip showed the tags themselves
 * ("<muted>Everything else</muted>") instead of the description.</p>
 */
class PunishTooltipTest {

    private DialogTheme theme;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        LocaleManager locale = mock(LocaleManager.class);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ControlBans-Test"));
        when(plugin.getLocaleManager()).thenReturn(locale);
        when(locale.getRawMessage("gui.punish-theme.preset-description"))
                .thenReturn("<muted><description></muted>");
        when(locale.hasMessage("gui.punish-theme.preset-description")).thenReturn(true);

        theme = new DialogTheme(plugin);
    }

    private Component tooltipLine(String description) {
        return theme.message("gui.punish-theme.preset-description",
                Placeholder.component("description", theme.description(description)));
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void aDescriptionIsShownAsTextAndNotAsTags() {
        String text = plain(tooltipLine("<muted>Everything else.</muted>"));
        assertEquals("Everything else.", text);
        assertFalse(text.contains("muted"), "the tooltip must not contain the raw tag: " + text);
        assertFalse(text.contains("<"), "the tooltip must not contain the raw tag: " + text);
    }

    @Test
    void aDescriptionWithoutTagsIsShownAsWell() {
        assertEquals("Everything else.", plain(tooltipLine("Everything else.")));
    }

    @Test
    void aDescriptionKeepsItsOwnColour() {
        Component line = tooltipLine("<muted>Everything else.</muted>");
        // The theme tag <muted> is replaced by a real colour, so the tooltip
        // line carries a colour and not a literal tag.
        assertNotNull(line.color(), "the tooltip line should be coloured");
    }
}
