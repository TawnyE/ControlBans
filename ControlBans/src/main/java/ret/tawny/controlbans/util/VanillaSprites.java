package ret.tawny.controlbans.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The list of vanilla textures that can be used as an inline item sprite.
 *
 * <p>Minecraft 1.21.9 can draw a texture inside a text component, but only if
 * the texture actually exists in the client. A path that does not exist makes
 * the client draw the "missing texture" box — the sprite looks broken without
 * any error on the server.</p>
 *
 * <p>That is easy to get wrong: several very common textures are not item
 * textures at all. The jukebox, the TNT and the command block live in the
 * <i>block</i> folder, so {@code item/juke_box} (a name that never existed in
 * any version) renders as a broken box while {@code block/jukebox_side} works
 * on every version from 1.21.9 to 26.2.</p>
 *
 * <p>This class loads {@code vanilla-sprites.txt} — a list generated from the
 * real client jars of 1.21.9, 1.21.11 and 26.2 — and uses it to:</p>
 * <ul>
 *   <li>correct a path whose folder is wrong ({@code item/cobweb} →
 *       {@code block/cobweb}),</li>
 *   <li>report a path that does not exist at all, so the owner sees it in the
 *       console instead of wondering why an icon looks broken.</li>
 * </ul>
 *
 * <p>The index is version aware: a texture that was added in 1.21.11 is not
 * accepted on 1.21.9, and a texture that was removed in 26.2 is not accepted
 * on 26.2 either.</p>
 */
public final class VanillaSprites {

    private static final Logger LOGGER = Logger.getLogger("ControlBans-Sprite");

    /** The bundled index. */
    private static final String RESOURCE = "/vanilla-sprites.txt";

    /** The textures that exist in every supported version. */
    private static final Set<String> BASE = new LinkedHashSet<>();

    /** The per-version changes: version → (added, removed). */
    private static final Map<ServerVersion, Change> CHANGES = new LinkedHashMap<>();

    /** The paths that were already reported, so the console does not repeat itself. */
    private static final Set<String> WARNED = Collections.synchronizedSet(new HashSet<>());

    /**
     * The wrong paths that shipped with ControlBans 6.3 and the texture that
     * was meant.
     *
     * <p>These are corrected automatically, so an existing installation gets
     * working icons after the update without the owner having to touch
     * {@code offences.yml}.</p>
     */
    private static final Map<String, String> KNOWN_TYPOS = Map.of(
            "item/juke_box", "block/jukebox_side",
            "item/tnt", "block/tnt_side",
            "item/command_block", "block/command_block_front",
            "item/note_block", "block/note_block",
            "item/target", "block/target_side",
            "item/clock", "item/clock_00",
            "item/compass", "item/compass_00"
    );

    private static volatile boolean loaded;

    private VanillaSprites() {
    }

    /** A version's additions and removals. */
    private record Change(Set<String> added, Set<String> removed) {
    }

    // ------------------------------------------------------------------
    // Loading
    // ------------------------------------------------------------------

    /**
     * Loads the bundled index. Safe to call more than once — the index is only
     * read the first time.
     */
    public static synchronized void load() {
        if (loaded) return;
        loaded = true;
        try (InputStream in = VanillaSprites.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                LOGGER.warning("[Sprite] The vanilla sprite index is missing from the plugin JAR — "
                        + "sprite paths are no longer checked.");
                return;
            }
            parse(in);
            LOGGER.info("[Sprite] Vanilla sprite index loaded (" + BASE.size() + " textures, "
                    + CHANGES.size() + " version change(s)).");
        } catch (IOException | RuntimeException e) {
            LOGGER.warning("[Sprite] Could not read the vanilla sprite index: " + e.getMessage());
        }
    }

    private static void parse(InputStream in) throws IOException {
        ServerVersion currentVersion = null;
        Set<String> added = null;
        Set<String> removed = null;
        int sectionIndex = -1;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;

                if (trimmed.startsWith("@")) {
                    // A new section: flush the previous one and start a new one.
                    flush(currentVersion, added, removed);
                    sectionIndex++;
                    currentVersion = ServerVersion.parse(trimmed.substring(1));
                    added = new LinkedHashSet<>();
                    removed = new LinkedHashSet<>();
                    continue;
                }

                if (trimmed.startsWith("+")) {
                    if (added != null) added.add(trimmed.substring(1));
                } else if (trimmed.startsWith("-")) {
                    if (removed != null) removed.add(trimmed.substring(1));
                } else if (sectionIndex == 0) {
                    // The first section is the base list: the textures that
                    // exist in every supported version.
                    BASE.add(trimmed);
                }
            }
        }
        flush(currentVersion, added, removed);
    }

    private static void flush(ServerVersion version, Set<String> added, Set<String> removed) {
        if (version == null || added == null || removed == null) return;
        if (added.isEmpty() && removed.isEmpty()) return;
        CHANGES.put(version, new Change(Set.copyOf(added), Set.copyOf(removed)));
    }

    // ------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------

    /**
     * Whether the texture exists on the given server version.
     *
     * @param path    the sprite path without the namespace, e.g. {@code item/paper}
     * @param version the server version, {@code null} for "the newest known version"
     */
    public static boolean isKnown(String path, ServerVersion version) {
        if (path == null || path.isBlank()) return false;
        load();
        String key = path.trim().toLowerCase(Locale.ROOT);

        boolean known = BASE.contains(key);
        // The sections are read in ascending order, so a texture that was
        // added and later removed ends up removed.
        for (Map.Entry<ServerVersion, Change> entry : CHANGES.entrySet()) {
            ServerVersion section = entry.getKey();
            if (version != null && !version.atLeast(section.getMajor(), section.getMinor(), section.getPatch())) {
                continue;
            }
            if (entry.getValue().added().contains(key)) known = true;
            if (entry.getValue().removed().contains(key)) known = false;
        }
        return known;
    }

    /**
     * Checks a sprite path and corrects the folder when it is wrong.
     *
     * <p>Only the {@code item/} and {@code block/} folders are checked: a GUI
     * sprite ({@code gui/hud/heart/full}) or a path of a resource pack is left
     * alone, because those are not covered by the vanilla index.</p>
     *
     * @param path    the configured path, e.g. {@code item/cobweb}
     * @param version the server version
     * @return the corrected path, or {@code null} when the path is unusable
     */
    public static String correct(String path, ServerVersion version) {
        if (path == null || path.isBlank()) return null;
        load();
        String key = path.trim().toLowerCase(Locale.ROOT);

        if (isKnown(key, version)) return key;

        if (key.startsWith("item/") || key.startsWith("block/")) {
            // The paths that shipped with older versions of the plugin.
            String known = KNOWN_TYPOS.get(key);
            if (known != null && isKnown(known, version)) {
                warnOnce(key, "it is spelled '" + known + "' — using that instead.");
                return known;
            }

            // The texture simply lives in the other folder.
            String other = key.startsWith("item/")
                    ? "block/" + key.substring("item/".length())
                    : "item/" + key.substring("block/".length());
            if (isKnown(other, version)) {
                warnOnce(key, "the texture is a " + other.substring(0, other.indexOf('/'))
                        + " texture — using '" + other + "' instead.");
                return other;
            }
            warnOnce(key, "there is no vanilla texture with that path.");
        }

        // The path is returned unchanged: whether an unknown path is used or
        // dropped is decided by the caller (see punish.sprite-strict).
        return key;
    }

    /**
     * Reports a broken path once, so the console stays readable.
     *
     * @param path    the configured path
     * @param message what is wrong with it
     */
    public static void warnOnce(String path, String message) {
        if (path == null) return;
        if (WARNED.add(path)) {
            LOGGER.warning("[Sprite] The sprite '" + path + "' cannot be rendered: " + message);
        }
    }

    /** How many textures the index knows. Used by the tests. */
    public static int size() {
        load();
        return BASE.size();
    }
}
