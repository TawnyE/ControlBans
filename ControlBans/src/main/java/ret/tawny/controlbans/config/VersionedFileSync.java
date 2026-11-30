package ret.tawny.controlbans.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Versioned, owner-aware synchronisation of a YAML file with its bundled
 * counterpart.
 *
 * <p>The problem this solves: the plugin used to only ever <b>add</b> missing
 * keys. A wording change in the bundled locale or a changed default in
 * {@code config.yml} therefore never reached an existing installation — the
 * owner's copy simply shadowed the new default forever.</p>
 *
 * <p>The contract implemented here:</p>
 * <ul>
 *   <li>The bundled file carries a version marker ({@code config-version} /
 *       {@code locale-version}).</li>
 *   <li>A snapshot of the values that were last applied is kept on disk
 *       ({@code state/config-state.yml}, {@code state/locale-state.yml}).</li>
 *   <li>When the installed version is older than the bundled version, every
 *       key is compared three ways:
 *       <ul>
 *         <li>installed == snapshot → the owner did not touch it. If the
 *             bundled value changed, the new bundled value is applied.</li>
 *         <li>installed != snapshot → the owner customised it. The owner's
 *             value is kept and reported as "kept (customised)".</li>
 *       </ul>
 *   </li>
 *   <li>New upstream keys are inserted (the regular text merge does that).</li>
 *   <li>First run on an existing installation (no marker, no snapshot):
 *       nothing is changed. The currently installed values become the
 *       baseline and the marker is set to the bundled version.</li>
 * </ul>
 *
 * <p>The class is deliberately free of any Bukkit plugin instance so it can
 * be unit tested directly.</p>
 */
public final class VersionedFileSync {

    /** Marker key of the bundled {@code config.yml}. */
    public static final String CONFIG_MARKER = "config-version";
    /** Marker key of the bundled {@code locales/en.yml}. */
    public static final String LOCALE_MARKER = "locale-version";

    /** Separator between list items / map entries in a canonical value. */
    private static final char UNIT_SEPARATOR = '\u001F';
    /** Separator between a map key and its value in a canonical value. */
    private static final char RECORD_SEPARATOR = '\u001E';

    private VersionedFileSync() {
    }

    /** What the sync did. */
    public enum Mode {
        /** The installed file is already on the bundled version. */
        UP_TO_DATE,
        /** First run on an existing installation: nothing was changed. */
        FIRST_RUN,
        /** The bundled version is newer: values were updated/kept. */
        UPGRADE,
        /** A forced re-sync: every bundled value was re-applied. */
        RESYNC,
        /** The state file was missing: the current values became the baseline. */
        RECOVERED,
        /** Automatic updates are switched off. */
        DISABLED
    }

    /** The result of a sync run. */
    public record Outcome(
            String text,
            List<String> updatedKeys,
            List<String> keptKeys,
            int version,
            Mode mode) {
    }

    /** Everything the sync needs to know. */
    public record Request(
            String installedText,
            String bundledText,
            String markerKey,
            int bundledVersion,
            Integer installedVersion,
            Integer snapshotVersion,
            Map<String, String> snapshot,
            boolean autoUpdate,
            boolean forceResync,
            Set<String> ignoredKeys) {

        public Request {
            ignoredKeys = ignoredKeys == null ? Set.of() : Set.copyOf(ignoredKeys);
        }
    }

    // ------------------------------------------------------------------
    // Entry point
    // ------------------------------------------------------------------

    public static Outcome sync(Request request) {
        String installedText = request.installedText() == null ? "" : request.installedText();
        String bundledText = request.bundledText() == null ? "" : request.bundledText();

        Set<String> ignored = new LinkedHashSet<>(request.ignoredKeys());
        ignored.add(request.markerKey());

        Map<String, String> bundledValues = canonicalValues(bundledText, ignored);
        Map<String, String> installedValues = canonicalValues(installedText, ignored);

        // A forced re-sync is an explicit owner action and therefore wins
        // over the "automatic updates off" switch.
        if (request.forceResync()) {
            List<String> all = new ArrayList<>(bundledValues.keySet());
            String text = replaceValues(installedText, bundledText, all);
            text = YamlText.setMarker(text, request.markerKey(), request.bundledVersion());
            return new Outcome(text, all, List.of(), request.bundledVersion(), Mode.RESYNC);
        }

        if (!request.autoUpdate()) {
            int version = effectiveInstalledVersion(request);
            return new Outcome(installedText, List.of(), List.of(), version, Mode.DISABLED);
        }

        Map<String, String> snapshot = request.snapshot();
        if (snapshot == null) {
            if (request.installedVersion() == null) {
                // First run on an existing installation: change nothing, just
                // adopt the current values as the baseline.
                String text = YamlText.setMarker(installedText, request.markerKey(), request.bundledVersion());
                return new Outcome(text, List.of(), List.of(), request.bundledVersion(), Mode.FIRST_RUN);
            }
            // The marker is there but the state file is gone: we cannot tell
            // which values the owner changed, so nothing is touched.
            return new Outcome(installedText, List.of(), List.of(), request.installedVersion(), Mode.RECOVERED);
        }

        int installedVersion = effectiveInstalledVersion(request);
        if (installedVersion >= request.bundledVersion()) {
            return new Outcome(installedText, List.of(), List.of(), installedVersion, Mode.UP_TO_DATE);
        }

        List<String> updated = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        for (Map.Entry<String, String> entry : bundledValues.entrySet()) {
            String path = entry.getKey();
            String bundledValue = entry.getValue();
            String installedValue = installedValues.get(path);
            if (installedValue == null) {
                continue; // missing key — the text merge inserts it
            }
            String snapshotValue = snapshot.get(path);
            if (snapshotValue == null) {
                continue; // new upstream key — inserted, not "updated"
            }
            boolean changedUpstream = !bundledValue.equals(snapshotValue);
            if (installedValue.equals(snapshotValue)) {
                if (changedUpstream) {
                    updated.add(path);
                }
            } else if (changedUpstream) {
                kept.add(path);
            }
        }

        String text = replaceValues(installedText, bundledText, updated);
        text = YamlText.setMarker(text, request.markerKey(), request.bundledVersion());
        return new Outcome(text, updated, kept, request.bundledVersion(), Mode.UPGRADE);
    }

    private static int effectiveInstalledVersion(Request request) {
        if (request.installedVersion() != null) {
            return request.installedVersion();
        }
        if (request.snapshotVersion() != null) {
            return request.snapshotVersion();
        }
        return 0;
    }

    // ------------------------------------------------------------------
    // Value replacement (text level — comments and order survive)
    // ------------------------------------------------------------------

    /**
     * Replaces the given dotted key paths in {@code installedText} with the
     * values from {@code bundledText}. Only the touched lines change.
     */
    static String replaceValues(String installedText, String bundledText, List<String> paths) {
        if (paths.isEmpty()) {
            return installedText;
        }
        List<String> userLines = YamlText.splitLines(installedText);
        List<String> bundledLines = YamlText.splitLines(bundledText);
        String newline = YamlText.detectNewline(installedText);
        boolean trailingNewline = installedText.endsWith("\n") || userLines.isEmpty();

        List<int[]> pairs = new ArrayList<>();
        for (String path : paths) {
            int userIndex = YamlText.findKeyLine(userLines, path);
            int bundledIndex = YamlText.findKeyLine(bundledLines, path);
            if (userIndex < 0 || bundledIndex < 0) {
                continue;
            }
            pairs.add(new int[]{userIndex, bundledIndex});
        }
        // Bottom-up so that the line numbers of the not-yet-processed keys stay valid.
        pairs.sort((a, b) -> Integer.compare(b[0], a[0]));

        for (int[] pair : pairs) {
            int userIndex = pair[0];
            int bundledIndex = pair[1];
            boolean bundledIsBlock = YamlText.isBlockValue(bundledLines, bundledIndex);
            boolean userIsBlock = YamlText.isBlockValue(userLines, userIndex);

            if (bundledIsBlock) {
                int userEnd = userIsBlock ? YamlText.sectionEnd(userLines, userIndex) : userIndex + 1;
                List<String> block = new ArrayList<>(
                        bundledLines.subList(bundledIndex, YamlText.sectionEnd(bundledLines, bundledIndex)));
                int delta = YamlText.indentOf(userLines.get(userIndex)) - YamlText.indentOf(bundledLines.get(bundledIndex));
                YamlText.shiftIndent(block, delta);
                userLines = YamlText.replaceRange(userLines, userIndex, userEnd, block);
            } else {
                String rawValue = YamlText.splitValueAndComment(YamlText.valuePart(bundledLines.get(bundledIndex)))[0];
                // A scalar may be wrapped over several lines. Replacing only
                // the first line would leave the continuation lines behind as
                // orphaned garbage, which breaks the YAML — so the complete
                // scalar is replaced as one unit.
                int userEnd = userIsBlock
                        ? YamlText.sectionEnd(userLines, userIndex)
                        : YamlText.scalarValueEnd(userLines, userIndex);

                List<String> replacement = new ArrayList<>();
                replacement.add(YamlText.replaceScalarLine(userLines.get(userIndex), rawValue));

                int bundledEnd = YamlText.scalarValueEnd(bundledLines, bundledIndex);
                if (bundledEnd > bundledIndex + 1) {
                    // The bundled value is wrapped too: copy its continuation
                    // lines and re-indent them to the user's indentation.
                    List<String> continuation = new ArrayList<>(
                            bundledLines.subList(bundledIndex + 1, bundledEnd));
                    int delta = YamlText.indentOf(userLines.get(userIndex))
                            - YamlText.indentOf(bundledLines.get(bundledIndex));
                    YamlText.shiftIndent(continuation, delta);
                    replacement.addAll(continuation);
                }
                userLines = YamlText.replaceRange(userLines, userIndex, userEnd, replacement);
            }
        }
        return YamlText.joinLines(userLines, newline, trailingNewline);
    }

    // ------------------------------------------------------------------
    // Canonical values
    // ------------------------------------------------------------------

    /**
     * Reads every leaf value of a YAML text and returns it as a canonical
     * string keyed by its dotted path. Strings keep their exact content
     * (MiniMessage markup is never reformatted).
     */
    public static Map<String, String> canonicalValues(String yamlText, Set<String> ignoredKeys) {
        Map<String, String> values = new LinkedHashMap<>();
        if (yamlText == null || yamlText.isEmpty()) {
            return values;
        }
        YamlConfiguration configuration = YamlConfiguration.loadConfiguration(new StringReader(yamlText));
        collect(configuration, "", values);
        if (ignoredKeys != null) {
            values.keySet().removeAll(ignoredKeys);
        }
        return values;
    }

    private static void collect(ConfigurationSection section, String path, Map<String, String> out) {
        for (String key : section.getKeys(false)) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            if (section.isConfigurationSection(key)) {
                ConfigurationSection child = section.getConfigurationSection(key);
                if (child != null) {
                    collect(child, childPath, out);
                }
            } else {
                out.put(childPath, canonicalValue(section.get(key)));
            }
        }
    }

    /** Canonical, comparable representation of a YAML value. */
    public static String canonicalValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String string) {
            return string;
        }
        if (value instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (!Double.isInfinite(d) && !Double.isNaN(d) && d == Math.rint(d)) {
                return String.valueOf(number.longValue());
            }
            return String.valueOf(d);
        }
        if (value instanceof List<?> list) {
            StringBuilder builder = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    builder.append(UNIT_SEPARATOR);
                }
                builder.append(canonicalValue(list.get(i)));
            }
            return builder.append(']').toString();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new LinkedHashMap<>();
            List<String> keys = new ArrayList<>();
            for (Object key : map.keySet()) {
                keys.add(String.valueOf(key));
            }
            Collections.sort(keys);
            for (String key : keys) {
                Object raw = null;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (String.valueOf(entry.getKey()).equals(key)) {
                        raw = entry.getValue();
                        break;
                    }
                }
                sorted.put(key, raw);
            }
            StringBuilder builder = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                if (!first) {
                    builder.append(UNIT_SEPARATOR);
                }
                first = false;
                builder.append(entry.getKey()).append(RECORD_SEPARATOR).append(canonicalValue(entry.getValue()));
            }
            return builder.append('}').toString();
        }
        return String.valueOf(value);
    }
}
