package ret.tawny.controlbans.util;

import org.bukkit.Bukkit;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Single source of truth for "which Minecraft version is this server".
 *
 * <p>The UI has to render differently depending on what the server (and the
 * connected client) can actually display:</p>
 * <ul>
 *   <li><b>1.21.9+</b> — Minecraft added the <i>object</i> text component
 *       (Adventure 4.25.0). That is what makes inline item sprites
 *       ({@code <sprite:atlas:sprite>}) and player heads ({@code <head:name>})
 *       possible inside a dialog button label.</li>
 *   <li><b>1.21.11+</b> — Mojang split the item textures out of the
 *       {@code blocks} atlas into a new {@code items} atlas. A sprite path that
 *       works on 1.21.9/1.21.10 renders as nothing on 1.21.11 and vice versa,
 *       so the atlas has to be chosen per server version.</li>
 *   <li><b>1.21.5+</b> — added the {@code minecraft:profile} data component,
 *       which is how a player head is rendered as an <i>item</i> (the fallback
 *       path for servers without the object component).</li>
 * </ul>
 *
 * <p>Deliberately has no compile-time dependency on anything version specific so
 * it can be used from every layer of the plugin, including on servers older
 * than the compile target.</p>
 */
public final class ServerVersion {

    /** Matches "1.21.11", "1.21.8-R0.1-SNAPSHOT", "1.21.11-132" and friends. */
    private static final Pattern VERSION = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    private static volatile ServerVersion cached;

    private final int major;
    private final int minor;
    private final int patch;
    private final String raw;

    private ServerVersion(int major, int minor, int patch, String raw) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.raw = raw;
    }

    /**
     * The detected server version. Cached because the result cannot change while
     * the server is running.
     */
    public static ServerVersion get() {
        ServerVersion local = cached;
        if (local == null) {
            synchronized (ServerVersion.class) {
                local = cached;
                if (local == null) {
                    local = detect();
                    cached = local;
                }
            }
        }
        return local;
    }

    /** Clears the cache. Only used by tests and by a full plugin reload. */
    public static void reset() {
        cached = null;
    }

    private static ServerVersion detect() {
        String raw = null;
        try {
            // "1.21.8-R0.1-SNAPSHOT" — present on every Bukkit version the plugin supports.
            raw = Bukkit.getBukkitVersion();
        } catch (Throwable ignored) {
            // Server not ready (unit tests) — fall through.
        }
        if (raw == null || raw.isBlank()) {
            try {
                raw = Bukkit.getMinecraftVersion();
            } catch (Throwable ignored) {
                // ignored
            }
        }
        if (raw == null || raw.isBlank()) {
            raw = "unknown";
        }

        Matcher matcher = VERSION.matcher(raw.trim());
        if (!matcher.find()) {
            // Unknown version: assume the oldest supported feature set so we never
            // emit a component the client cannot render.
            return new ServerVersion(1, 21, 6, raw);
        }
        int major = Integer.parseInt(matcher.group(1));
        int minor = Integer.parseInt(matcher.group(2));
        int patch = matcher.group(3) != null ? Integer.parseInt(matcher.group(3)) : 0;
        return new ServerVersion(major, minor, patch, raw);
    }

    /** {@code true} when the server is at least the given version. */
    public boolean atLeast(int major, int minor, int patch) {
        if (this.major != major) return this.major > major;
        if (this.minor != minor) return this.minor > minor;
        return this.patch >= patch;
    }

    /**
     * {@code true} when the server supports the 1.21.9 object component, i.e.
     * inline item sprites and player heads inside text.
     */
    public boolean supportsObjectComponent() {
        return atLeast(1, 21, 9);
    }

    /**
     * {@code true} when the server supports the {@code minecraft:profile} data
     * component, i.e. a player head rendered as an item (1.21.5+).
     */
    public boolean supportsProfileComponent() {
        return atLeast(1, 21, 5);
    }

    /**
     * The atlas that holds the vanilla item textures on this server version.
     *
     * <ul>
     *   <li>1.21.9 - 1.21.10: item textures live in {@code minecraft:blocks}</li>
     *   <li>1.21.11+:        item textures live in {@code minecraft:items}</li>
     * </ul>
     *
     * <p>The default atlas in vanilla is {@code minecraft:blocks}, so an explicit
     * atlas is always used — omitting it would silently break on 1.21.11.</p>
     */
    public String itemSpriteAtlas() {
        return atLeast(1, 21, 11) ? "minecraft:items" : "minecraft:blocks";
    }

    /**
     * The atlas that holds the vanilla block textures on this server version.
     * Blocks stayed in {@code minecraft:blocks} across 1.21.9 - 1.21.11.
     */
    public String blockSpriteAtlas() {
        return "minecraft:blocks";
    }

    public int getMajor() {
        return major;
    }

    public int getMinor() {
        return minor;
    }

    public int getPatch() {
        return patch;
    }

    /** The raw version string the server reported. */
    public String getRaw() {
        return raw;
    }

    /** A short human readable form, e.g. {@code 1.21.11}. */
    public String getDisplay() {
        return major + "." + minor + "." + patch;
    }

    @Override
    public String toString() {
        return "ServerVersion[" + getDisplay() + " (" + raw + ")]";
    }

    /**
     * Builds a version from a raw string without touching Bukkit. Used by the
     * unit tests and by anything that needs to reason about a client version
     * that is not the server version.
     */
    public static ServerVersion parse(String raw) {
        if (raw == null || raw.isBlank()) return new ServerVersion(1, 21, 6, "unknown");
        Matcher matcher = VERSION.matcher(raw.trim().toLowerCase(Locale.ROOT));
        if (!matcher.find()) return new ServerVersion(1, 21, 6, raw);
        int major = Integer.parseInt(matcher.group(1));
        int minor = Integer.parseInt(matcher.group(2));
        int patch = matcher.group(3) != null ? Integer.parseInt(matcher.group(3)) : 0;
        return new ServerVersion(major, minor, patch, raw);
    }
}
