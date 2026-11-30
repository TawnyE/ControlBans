package ret.tawny.controlbans.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * On-disk baseline for the versioned file sync.
 *
 * <p>The plugin keeps one state file per synced file:
 * {@code plugins/ControlBans/state/config-state.yml} and
 * {@code plugins/ControlBans/state/locale-state.yml}. Each file records the
 * bundled version that was last applied plus the values that were applied
 * back then. Comparing the owner's file with this baseline is what makes it
 * possible to tell "the owner changed this" from "the plugin shipped a new
 * default".</p>
 */
public final class SyncStateStore {

    private SyncStateStore() {
    }

    /** The persisted baseline. */
    public record State(int version, Map<String, String> values) {
    }

    /** Reads the baseline, or {@code null} when the state file does not exist. */
    public static State read(File stateFile) {
        if (stateFile == null || !stateFile.isFile()) {
            return null;
        }
        try {
            YamlConfiguration state = YamlConfiguration.loadConfiguration(stateFile);
            int version = state.getInt("version", -1);
            Map<String, String> values = new LinkedHashMap<>();
            ConfigurationSection section = state.getConfigurationSection("values");
            if (section != null) {
                for (String key : section.getKeys(true)) {
                    if (section.isConfigurationSection(key)) {
                        continue;
                    }
                    String value = section.getString(key);
                    values.put(key, value == null ? "" : value);
                }
            }
            return new State(version, values);
        } catch (Exception exception) {
            Logger.getLogger("ControlBans-Sync").log(Level.WARNING,
                    "Could not read the sync state file " + stateFile.getName() + ": " + exception.getMessage());
            return null;
        }
    }

    /** Writes the baseline. */
    public static void write(File stateFile, int version, Map<String, String> values) {
        if (stateFile == null) {
            return;
        }
        try {
            File parent = stateFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                Logger.getLogger("ControlBans-Sync").warning(
                        "Could not create the state folder " + parent.getAbsolutePath());
                return;
            }
            YamlConfiguration state = new YamlConfiguration();
            state.options().setHeader(List.of(
                    "ControlBans file-sync state — generated automatically, do not edit.",
                    "",
                    "It remembers which bundled values were last applied to your file so the",
                    "plugin can tell your own edits apart from upstream changes.",
                    "",
                    "Delete this file to reset the baseline: the next boot adopts your current",
                    "values as the new baseline and changes nothing."));
            state.set("version", version);
            state.createSection("values");
            for (Map.Entry<String, String> entry : values.entrySet()) {
                state.set("values." + entry.getKey(), entry.getValue());
            }
            state.save(stateFile);
        } catch (IOException exception) {
            Logger.getLogger("ControlBans-Sync").log(Level.WARNING,
                    "Could not write the sync state file " + stateFile.getName() + ": " + exception.getMessage());
        }
    }
}
