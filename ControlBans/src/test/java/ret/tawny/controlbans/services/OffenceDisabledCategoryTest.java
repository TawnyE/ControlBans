package ret.tawny.controlbans.services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ret.tawny.controlbans.ControlBansPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Regression tests for removing a disabled category's offences from the public registry. */
class OffenceDisabledCategoryTest {

    @TempDir
    Path tempDir;

    @Test
    void disabledCategoryOffencesCannotBeFoundById() throws Exception {
        Files.writeString(tempDir.resolve("offences.yml"), """
                categories:
                  chat:
                    name: Chat
                  staff:
                    name: Staff
                    enabled: false
                offences:
                  chat:
                    spam:
                      tiers:
                        - actions: ["WARN"]
                  staff:
                    secret:
                      tiers:
                        - actions: ["WARN"]
                """);

        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("OffenceDisabledCategoryTest"));

        OffenceRegistry registry = new OffenceRegistry(plugin);
        assertTrue(registry.reload());

        assertEquals(2, registry.getCategories().size(), "category definitions remain available for reloads");
        assertEquals(1, registry.getOffences().size());
        assertTrue(registry.byId("chat.spam").isPresent());
        assertFalse(registry.byId("staff.secret").isPresent(),
                "a disabled category must not remain reachable through the direct command lookup");
        assertTrue(registry.getOffences("staff").isEmpty());
    }
}
