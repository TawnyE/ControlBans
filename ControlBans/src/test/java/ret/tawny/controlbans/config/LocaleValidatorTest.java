package ret.tawny.controlbans.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

class LocaleValidatorTest {

    @Test
    void missingTopLevelSectionIsReportedInsteadOfThrowing() throws Exception {
        YamlConfiguration reference = new YamlConfiguration();
        reference.set("screens.ban", "Ban message");
        reference.set("screens.mute", "Mute message");
        reference.set("other.value", "Other");
        YamlConfiguration partial = new YamlConfiguration();
        for (int index = 0; index < 12; index++) {
            partial.set("unrelated.key" + index, index);
        }

        Method method = LocaleValidator.class.getDeclaredMethod("findMissingKeys",
                org.bukkit.configuration.ConfigurationSection.class,
                org.bukkit.configuration.ConfigurationSection.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<String> missing = (Set<String>) method.invoke(null, reference, partial);

        assertTrue(missing.contains("screens.ban"));
        assertTrue(missing.contains("screens.mute"));
        assertTrue(missing.contains("other.value"));
    }
}
