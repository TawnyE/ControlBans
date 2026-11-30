package ret.tawny.controlbans.ui;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceAction;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.ui.menu.MenuDefinition;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Tests the single permission-resolution path shared by both UIs and final application. */
class MenuPermissionOverrideTest {

    private static MenuManager manager(String yaml) throws Exception {
        MenuDefinition definition = MenuManager.parse(
                YamlConfiguration.loadConfiguration(new StringReader(yaml)), warning -> {
                    throw new AssertionError(warning);
                });
        MenuManager manager = new MenuManager(null);
        Field field = MenuManager.class.getDeclaredField("definition");
        field.setAccessible(true);
        field.set(manager, definition);
        return manager;
    }

    private static OffenceCategory category(String id, String permission) {
        return new OffenceCategory(id, id, "", org.bukkit.Material.PAPER,
                null, null, permission, true, false, 0);
    }

    private static Offence offence(String id, String permission) {
        return new Offence(id, "chat", id, "", org.bukkit.Material.PAPER, null, null, permission, id,
                null, List.of(new OffenceTier(0, null, List.of(OffenceAction.permanent(PunishmentType.WARN)))),
                -1, true, true, false, 0);
    }

    @Test
    void overrideReplacesPermissionAndEmptyOverrideRemovesIt() throws Exception {
        MenuManager manager = manager("""
                menu:
                  screens:
                    categories:
                      overrides:
                        chat:
                          permission: "menu.category"
                        game:
                          permission: ""
                    offences:
                      overrides:
                        chat:
                          spam:
                            permission: "menu.offence"
                          caps:
                            permission: ""
                """);

        assertEquals("menu.category", manager.categoryPermission(category("chat", "taxonomy.category")));
        assertEquals("", manager.categoryPermission(category("game", "taxonomy.game")));
        assertEquals("taxonomy.misc", manager.categoryPermission(category("misc", "taxonomy.misc")));

        assertEquals("menu.offence", manager.offencePermission(offence("chat.spam", "taxonomy.spam")));
        assertEquals("", manager.offencePermission(offence("chat.caps", "taxonomy.caps")));
        assertEquals("taxonomy.flood", manager.offencePermission(offence("chat.flood", "taxonomy.flood")));
    }

    @Test
    void resolvedDisplayEntriesExposeTheSameEffectivePermissions() throws Exception {
        MenuManager manager = manager("""
                menu:
                  screens:
                    categories:
                      overrides:
                        chat:
                          permission: ""
                    offences:
                      overrides:
                        chat:
                          spam:
                            permission: "menu.offence"
                """);
        OffenceCategory category = category("chat", "taxonomy.category");
        Offence offence = offence("chat.spam", "taxonomy.spam");

        assertEquals("", manager.resolveCategory(category).permission());
        assertEquals("menu.offence", manager.resolveOffence(offence).permission());
        assertEquals(manager.categoryPermission(category), manager.resolveCategory(category).permission());
        assertEquals(manager.offencePermission(offence), manager.resolveOffence(offence).permission());
    }
}
