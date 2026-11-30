package ret.tawny.controlbans.util;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A parsed reference to a Minecraft texture atlas sprite.
 *
 * <p>Minecraft 1.21.9 introduced the <i>object</i> text component, which can
 * draw an inline texture (an "item sprite") inside a text component. The
 * texture lives in an <b>atlas</b>, and the atlas a texture belongs to changed
 * in 1.21.11: item textures moved from {@code minecraft:blocks} to
 * {@code minecraft:items}. Because the default atlas is {@code minecraft:blocks},
 * an explicit atlas is always used here.</p>
 *
 * <p>Three forms are accepted in {@code offences.yml}:</p>
 * <pre>
 *   "item/paper"                  → an item texture; the atlas is chosen for the server version
 *   "block/stone"                 → a block texture (always in minecraft:blocks)
 *   "gui/hud/heart/full"          → a GUI texture (minecraft:gui)
 *   "minecraft:items:item/paper"  → an explicit atlas and sprite path
 * </pre>
 *
 * <p>Malformed references never reach the client: a broken sprite can stop a
 * dialog from opening at all, so anything that does not match the expected
 * shape is rejected here and the caller falls back to the Bukkit material.</p>
 *
 * <p>A syntactically valid path can still be wrong: several textures live in
 * the {@code block/} folder although they look like items. The bundled vanilla
 * texture index ({@link VanillaSprites}) knows every real texture, so the
 * parser corrects the folder before the sprite is sent to the client.</p>
 */
public record SpriteRef(String atlas, String sprite) {

    /** Sprite paths look like {@code item/paper} or {@code hud/heart/full}. */
    private static final Pattern PATH_PATTERN = Pattern.compile("^[a-z0-9_.-]+/[a-z0-9_./-]+$");

    /** Namespaces look like {@code minecraft}. */
    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("^[a-z0-9_.-]+$");

    public SpriteRef {
        if (atlas != null) atlas = atlas.toLowerCase(Locale.ROOT);
        if (sprite != null) sprite = sprite.toLowerCase(Locale.ROOT);
    }

    /**
     * Parses a sprite reference for the given server version.
     *
     * <p>The path is checked against the bundled vanilla texture index
     * ({@link VanillaSprites}): a path whose folder is wrong is corrected
     * automatically, so {@code item/cobweb} becomes {@code block/cobweb}.</p>
     *
     * @param raw     the configured value, may be {@code null}
     * @param version the server version — decides which atlas item textures live in
     * @return the parsed reference, or {@code null} when the value is unusable
     */
    public static SpriteRef parse(String raw, ServerVersion version) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return null;

        // Explicit form: namespace:atlas:path
        int firstColon = value.indexOf(':');
        if (firstColon > 0) {
            String namespace = value.substring(0, firstColon);
            String rest = value.substring(firstColon + 1);
            int secondColon = rest.indexOf(':');
            if (secondColon <= 0) return null;
            String atlas = namespace + ":" + rest.substring(0, secondColon);
            String path = rest.substring(secondColon + 1);
            if (!NAMESPACE_PATTERN.matcher(namespace).matches()) return null;
            if (!PATH_PATTERN.matcher(path).matches()) return null;
            return new SpriteRef(atlas, namespace + ":" + path);
        }

        if (!PATH_PATTERN.matcher(value).matches()) return null;

        if (value.startsWith("item/") || value.startsWith("block/")) {
            String corrected = VanillaSprites.correct(value, version);
            if (corrected == null) return null;
            if (corrected.startsWith("item/")) {
                String atlas = version != null ? version.itemSpriteAtlas() : "minecraft:items";
                return new SpriteRef(atlas, "minecraft:" + corrected);
            }
            String atlas = version != null ? version.blockSpriteAtlas() : "minecraft:blocks";
            return new SpriteRef(atlas, "minecraft:" + corrected);
        }
        // Everything else is treated as a GUI texture.
        return new SpriteRef("minecraft:gui", "minecraft:" + value);
    }

    /** {@code true} when this reference can be turned into a component. */
    public boolean isValid() {
        return atlas != null && !atlas.isBlank() && sprite != null && !sprite.isBlank();
    }

    /** The atlas without the namespace, e.g. {@code items}. */
    public String atlasName() {
        if (atlas == null) return "";
        int colon = atlas.indexOf(':');
        return colon >= 0 ? atlas.substring(colon + 1) : atlas;
    }

    /** The sprite path without the namespace, e.g. {@code item/paper}. */
    public String path() {
        if (sprite == null) return "";
        int colon = sprite.indexOf(':');
        return colon >= 0 ? sprite.substring(colon + 1) : sprite;
    }
}
