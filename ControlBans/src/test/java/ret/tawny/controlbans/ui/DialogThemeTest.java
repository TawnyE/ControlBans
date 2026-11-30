package ret.tawny.controlbans.ui;

import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DialogThemeTest {

    @Test
    void hexColoursAreParsed() {
        TextColor parsed = DialogTheme.parseColor("#4FA8FF", null);
        assertNotNull(parsed);
        assertEquals(0x4FA8FF, parsed.value());
    }

    @Test
    void shortHexIsExpanded() {
        TextColor parsed = DialogTheme.parseColor("#abc", null);
        assertNotNull(parsed);
        assertEquals(0xAABBCC, parsed.value());
    }

    @Test
    void namedColoursAreParsed() {
        TextColor parsed = DialogTheme.parseColor("red", null);
        assertNotNull(parsed);
        assertEquals(NamedTextColor.RED.value(), parsed.value());
    }

    @Test
    void autoAndGarbageFallBack() {
        assertNull(DialogTheme.parseColor("auto", null));
        assertNull(DialogTheme.parseColor("nonsense", null));
        TextColor fallback = TextColor.color(1, 2, 3);
        assertEquals(fallback, DialogTheme.parseColor("auto", fallback));
        assertEquals(fallback, DialogTheme.parseColor("nonsense", fallback));
        assertEquals(fallback, DialogTheme.parseColor("#ZZZZZZ", fallback));
    }

    @Test
    void derivedShadesKeepTheAccentHue() {
        TextColor accent = TextColor.color(0x4F, 0xA8, 0xFF);
        TextColor text = DialogTheme.derive(accent, 0.94, 0.30);
        TextColor muted = DialogTheme.derive(accent, 0.58, 0.40);

        // All three must stay in the blue family (hue roughly 205-225 degrees).
        for (TextColor colour : new TextColor[]{accent, text, muted}) {
            double hue = hueOf(colour);
            assertTrue(hue > 190 && hue < 230, "expected a blue hue, got " + hue);
        }

        // Different shades, same family.
        assertTrue(text.value() != accent.value());
        assertTrue(muted.value() != accent.value());
        assertTrue(text.value() != muted.value());
    }

    @Test
    void derivedTextIsLighterThanTheAccent() {
        TextColor accent = TextColor.color(0x4F, 0xA8, 0xFF);
        TextColor text = DialogTheme.derive(accent, 0.94, 0.30);
        assertTrue(luminance(text) > luminance(accent), "text shade must be lighter than the accent");
    }

    private static double luminance(TextColor colour) {
        int rgb = colour.value();
        double r = ((rgb >> 16) & 0xFF) / 255.0;
        double g = ((rgb >> 8) & 0xFF) / 255.0;
        double b = (rgb & 0xFF) / 255.0;
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double hueOf(TextColor colour) {
        int rgb = colour.value();
        double r = ((rgb >> 16) & 0xFF) / 255.0;
        double g = ((rgb >> 8) & 0xFF) / 255.0;
        double b = (rgb & 0xFF) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double delta = max - min;
        if (delta == 0) return 0;
        double hue;
        if (max == r) hue = ((g - b) / delta) % 6;
        else if (max == g) hue = ((b - r) / delta) + 2;
        else hue = ((r - g) / delta) + 4;
        hue *= 60;
        if (hue < 0) hue += 360;
        return hue;
    }
}
