package ret.tawny.controlbans.ui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Theme for the punishment UI (Paper dialogs and the inventory fallback).
 *
 * <p>The whole UI is built around a <b>single accent colour</b>. Every other
 * shade ({@code text}, {@code muted}, {@code warning}, {@code danger},
 * {@code success}) is derived from that accent by adjusting its lightness and
 * saturation, so the UI never turns into a multi-colour mess. Individual
 * colours can still be pinned to an exact hex value in {@code config.yml}.</p>
 *
 * <p>Symbols are real Minecraft items: the dialogs render them as item icons
 * and the inventory GUI puts them straight into the slots. The material for
 * every symbol is configurable under {@code dialog.icons}.</p>
 *
 * <p><b>This class deliberately lives outside the {@code ui.dialog} package</b>
 * so it can be loaded on servers without the Paper dialog API.</p>
 */
public class DialogTheme {

    /** Named single-hue palettes. The value is the accent colour of the family. */
    private static final Map<String, String> PRESET_ACCENTS = Map.of(
            "arctic", "#4FA8FF",
            "ember", "#FF7A3D",
            "toxic", "#7FD86B",
            "royal", "#9B7BFF",
            "crimson", "#FF4D6D",
            "mono", "#C8CDD4"
    );

    /** Default item symbols. Every entry can be overridden in config.yml. */
    private static final Map<String, String> DEFAULT_ICONS = Map.ofEntries(
            Map.entry("chat", "WRITABLE_BOOK"),
            Map.entry("voice", "JUKEBOX"),
            Map.entry("both", "NOTE_BLOCK"),
            Map.entry("warning", "REDSTONE_TORCH"),
            Map.entry("ban", "BARRIER"),
            Map.entry("tempban", "BARRIER"),
            Map.entry("mute", "WRITABLE_BOOK"),
            Map.entry("tempmute", "WRITABLE_BOOK"),
            Map.entry("kick", "LEATHER_BOOTS"),
            Map.entry("warn", "YELLOW_DYE"),
            Map.entry("voicemute", "JUKEBOX"),
            Map.entry("tempvoicemute", "JUKEBOX"),
            Map.entry("ipban", "BEACON"),
            Map.entry("tempipban", "BEACON"),
            Map.entry("ipmute", "JUKEBOX"),
            Map.entry("tempipmute", "JUKEBOX"),
            Map.entry("freeze", "PACKED_ICE"),
            Map.entry("history", "BOOK"),
            Map.entry("appeal", "ENDER_CHEST"),
            Map.entry("report", "SPYGLASS"),
            Map.entry("close", "BARRIER"),
            Map.entry("back", "ARROW"),
            Map.entry("prev", "ARROW"),
            Map.entry("next", "ARROW")
    );

    /** Text glyphs used where an item cannot be rendered (dialog button labels). */
    private static final Map<String, String> DEFAULT_SYMBOLS = Map.of(
            "chat", "✎",
            "voice", "♪",
            "both", "✎♪",
            "warning", "⚠"
    );

    private final ControlBansPlugin plugin;

    private volatile TextColor accent = TextColor.color(0x4F, 0xA8, 0xFF);
    private volatile TextColor text = TextColor.color(0xEA, 0xF4, 0xFF);
    private volatile TextColor muted = TextColor.color(0x8F, 0xA8, 0xBF);
    private volatile TextColor warning = TextColor.color(0x7F, 0xD8, 0xFF);
    private volatile TextColor danger = TextColor.color(0x3D, 0x7D, 0xBF);
    private volatile TextColor success = TextColor.color(0x6F, 0xD3, 0xA0);

    private volatile Map<String, Material> icons = Map.of();
    private volatile Map<String, String> symbols = Map.of();
    private volatile String presetName = "arctic";

    public DialogTheme(ControlBansPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    /** Re-reads the {@code dialog} section of config.yml. */
    public void reload() {
        try {
            var config = plugin.getConfigManager();

            String preset = config.getString("dialog.preset", "arctic");
            preset = preset == null ? "arctic" : preset.trim().toLowerCase(Locale.ROOT);
            if (!PRESET_ACCENTS.containsKey(preset)) {
                plugin.getLogger().warning("[Dialog] Unknown theme preset '" + preset + "' — using 'arctic'. "
                        + "Available: " + String.join(", ", PRESET_ACCENTS.keySet()));
                preset = "arctic";
            }
            this.presetName = preset;

            TextColor presetAccent = parseColor(PRESET_ACCENTS.get(preset), TextColor.color(0x4F, 0xA8, 0xFF));
            TextColor resolvedAccent = parseColor(config.getString("dialog.accent", "auto"), presetAccent);
            this.accent = resolvedAccent;

            this.text = resolve(config.getString("dialog.colors.text", "auto"), resolvedAccent, 0.94, 0.30);
            this.muted = resolve(config.getString("dialog.colors.muted", "auto"), resolvedAccent, 0.58, 0.40);
            this.warning = resolve(config.getString("dialog.colors.warning", "auto"), resolvedAccent, 0.78, 1.00);
            this.danger = resolve(config.getString("dialog.colors.danger", "auto"), resolvedAccent, 0.45, 1.15);
            this.success = resolve(config.getString("dialog.colors.success", "auto"), resolvedAccent, 0.68, 0.80);

            Map<String, Material> resolvedIcons = new HashMap<>();
            for (Map.Entry<String, String> entry : DEFAULT_ICONS.entrySet()) {
                String configured = config.getString("dialog.icons." + entry.getKey(), entry.getValue());
                Material material = parseMaterial(configured);
                if (material == null) {
                    material = parseMaterial(entry.getValue());
                    plugin.getLogger().warning("[Dialog] Unknown material '" + configured + "' for icon '"
                            + entry.getKey() + "' — using " + entry.getValue() + ".");
                }
                if (material != null) resolvedIcons.put(entry.getKey(), material);
            }
            this.icons = Map.copyOf(resolvedIcons);

            Map<String, String> resolvedSymbols = new HashMap<>();
            for (Map.Entry<String, String> entry : DEFAULT_SYMBOLS.entrySet()) {
                String configured = config.getString("dialog.symbols." + entry.getKey(), entry.getValue());
                resolvedSymbols.put(entry.getKey(), configured == null ? entry.getValue() : configured);
            }
            this.symbols = Map.copyOf(resolvedSymbols);
        } catch (Exception e) {
            plugin.getLogger().warning("[Dialog] Failed to load the dialog theme: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Colours
    // ------------------------------------------------------------------

    public TextColor accent() {
        return accent;
    }

    public TextColor text() {
        return text;
    }

    public TextColor muted() {
        return muted;
    }

    public TextColor warning() {
        return warning;
    }

    public TextColor danger() {
        return danger;
    }

    public TextColor success() {
        return success;
    }

    public String presetName() {
        return presetName;
    }

    private TextColor resolve(String configured, TextColor base, double lightness, double saturationScale) {
        if (configured == null || configured.isBlank() || "auto".equalsIgnoreCase(configured.trim())) {
            return derive(base, lightness, saturationScale);
        }
        TextColor parsed = parseColor(configured, null);
        return parsed != null ? parsed : derive(base, lightness, saturationScale);
    }

    /** Parses {@code #RRGGBB} (or a named Minecraft colour) into a {@link TextColor}. */
    public static TextColor parseColor(String raw, TextColor fallback) {
        if (raw == null) return fallback;
        String value = raw.trim();
        if (value.isEmpty() || "auto".equalsIgnoreCase(value)) return fallback;

        if (value.startsWith("#")) {
            String hex = value.substring(1);
            if (hex.length() == 3) {
                StringBuilder expanded = new StringBuilder();
                for (char c : hex.toCharArray()) expanded.append(c).append(c);
                hex = expanded.toString();
            }
            if (hex.length() != 6) return fallback;
            try {
                TextColor parsed = TextColor.fromHexString("#" + hex);
                return parsed != null ? parsed : fallback;
            } catch (Exception e) {
                return fallback;
            }
        }

        TextColor named = NamedTextColor.NAMES.value(value.toLowerCase(Locale.ROOT));
        return named != null ? named : fallback;
    }

    /**
     * Derives a shade of the accent colour: the hue is kept, the lightness and
     * saturation are adjusted. This is what keeps the UI single-coloured.
     */
    public static TextColor derive(TextColor base, double lightness, double saturationScale) {
        if (base == null) return TextColor.color(0xEA, 0xF4, 0xFF);
        int rgb = base.value();
        float[] hsl = rgbToHsl((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
        double saturation = Math.max(0, Math.min(1, hsl[1] * saturationScale));
        int[] out = hslToRgb(hsl[0], saturation, Math.max(0, Math.min(1, lightness)));
        return TextColor.color(out[0], out[1], out[2]);
    }

    private static float[] rgbToHsl(int r, int g, int b) {
        float rf = r / 255f, gf = g / 255f, bf = b / 255f;
        float max = Math.max(rf, Math.max(gf, bf));
        float min = Math.min(rf, Math.min(gf, bf));
        float l = (max + min) / 2f;
        float h = 0f, s = 0f;
        if (max != min) {
            float d = max - min;
            s = l > 0.5f ? d / (2f - max - min) : d / (max + min);
            if (max == rf) h = (gf - bf) / d + (gf < bf ? 6f : 0f);
            else if (max == gf) h = (bf - rf) / d + 2f;
            else h = (rf - gf) / d + 4f;
            h /= 6f;
        }
        return new float[]{h, s, l};
    }

    private static int[] hslToRgb(double h, double s, double l) {
        if (s <= 0.0001) {
            int v = (int) Math.round(l * 255);
            return new int[]{v, v, v};
        }
        double q = l < 0.5 ? l * (1 + s) : l + s - l * s;
        double p = 2 * l - q;
        int r = clamp(hueToRgb(p, q, h + 1.0 / 3.0));
        int g = clamp(hueToRgb(p, q, h));
        int b = clamp(hueToRgb(p, q, h - 1.0 / 3.0));
        return new int[]{r, g, b};
    }

    private static double hueToRgb(double p, double q, double t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1.0 / 6.0) return p + (q - p) * 6 * t;
        if (t < 1.0 / 2.0) return q;
        if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6;
        return p;
    }

    private static int clamp(double value) {
        return (int) Math.max(0, Math.min(255, Math.round(value * 255)));
    }

    // ------------------------------------------------------------------
    // Icons and symbols
    // ------------------------------------------------------------------

    /** The item used as a symbol for the given key. */
    public Material icon(String key) {
        Material material = icons.get(key.toLowerCase(Locale.ROOT));
        return material != null ? material : Material.PAPER;
    }

    /** The text glyph used where an item cannot be rendered. */
    public String symbol(String key) {
        return symbols.getOrDefault(key.toLowerCase(Locale.ROOT), "");
    }

    private static Material parseMaterial(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String normalised = raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        try {
            Material material = Material.matchMaterial(normalised);
            if (material != null && material.isItem()) return material;
        } catch (Exception | LinkageError ignored) {
            // Fall through to the null return below. The material registry is
            // not available in every environment (unit tests, a server that
            // is still starting up), and a broken icon must never take the
            // whole theme down.
        }
        return null;
    }

    // ------------------------------------------------------------------
    // MiniMessage integration
    // ------------------------------------------------------------------

    /**
     * Replaces the theme tags ({@code <accent>}, {@code <text>}, ...) in a
     * raw locale string with real MiniMessage colour tags.
     *
     * <p>Doing the replacement on the raw string (instead of using a
     * {@link TagResolver}) keeps the tags usable as <b>wrapping</b> tags:
     * {@code <accent>Hello</accent>} colours the whole word, which an
     * inserting placeholder could not do.</p>
     */
    public String applyThemeTags(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String result = raw;
        result = replaceThemeTag(result, "accent", accent);
        result = replaceThemeTag(result, "text", text);
        result = replaceThemeTag(result, "muted", muted);
        result = replaceThemeTag(result, "warning", warning);
        result = replaceThemeTag(result, "danger", danger);
        result = replaceThemeTag(result, "success", success);
        return result;
    }

    private static String replaceThemeTag(String input, String tag, TextColor color) {
        if (color == null) return input;
        return input
                .replace("<" + tag + ">", "<color:" + color.asHexString() + ">")
                .replace("</" + tag + ">", "</color>");
    }

    /**
     * Resolver that exposes the symbol glyphs as MiniMessage tags:
     * {@code <symbol_chat>}, {@code <symbol_voice>}, {@code <symbol_both>} and
     * {@code <symbol_warning>}.
     */
    public TagResolver resolver(TagResolver... extra) {
        TagResolver.Builder builder = TagResolver.builder();
        builder.resolver(Placeholder.unparsed("symbol_chat", symbol("chat")));
        builder.resolver(Placeholder.unparsed("symbol_voice", symbol("voice")));
        builder.resolver(Placeholder.unparsed("symbol_both", symbol("both")));
        builder.resolver(Placeholder.unparsed("symbol_warning", symbol("warning")));
        if (extra != null) {
            for (TagResolver resolver : extra) {
                if (resolver != null) builder.resolver(resolver);
            }
        }
        return builder.build();
    }

    /** Convenience helper: resolves a locale message with the theme applied. */
    public Component message(String key, TagResolver... extra) {
        String raw = plugin.getLocaleManager().getRawMessage(key);
        return MiniMessage.miniMessage().deserialize(applyThemeTags(raw), extra);
    }

    /**
     * Parses a description that comes from the owner's configuration.
     *
     * <p>Descriptions are MiniMessage, so they have to be parsed — inserting
     * them as plain text would show the tags themselves ({@code <muted>…})
     * in the tooltip.</p>
     *
     * @param raw the configured description, may be {@code null}
     */
    public Component description(String raw) {
        if (raw == null || raw.isBlank()) return Component.empty();
        return MiniMessage.miniMessage().deserialize(applyThemeTags(raw));
    }

    /** Whether a translation key exists (used for the optional UI parts). */
    public boolean hasMessage(String key) {
        return plugin.getLocaleManager().hasMessage(key);
    }

    /**
     * Convenience helper: the raw locale string with the theme tags applied.
     *
     * <p>Useful when the string is deserialized later (exception messages,
     * chat input comparisons) instead of being sent straight away.</p>
     */
    public String raw(String key) {
        return applyThemeTags(plugin.getLocaleManager().getRawMessage(key));
    }
}
