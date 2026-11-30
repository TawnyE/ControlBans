package ret.tawny.controlbans.services;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the Discord webhook payload builder.
 *
 * <p>No live webhook is available, so the part that is easy to get wrong —
 * the embed: title, description, colour, fields, footer and the placeholder
 * replacement — is verified here instead.</p>
 */
class DiscordPayloadTest {

    private static YamlConfiguration messageConfig(String yaml) {
        YamlConfiguration configuration = new YamlConfiguration();
        try {
            configuration.loadFromString(yaml);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        return configuration;
    }

    @Test
    void buildsAnEmbedWithTitleDescriptionColourFieldsAndFooter() {
        YamlConfiguration config = messageConfig("""
                enabled: true
                channel: "ban-logs"
                color: "#DC2626"
                title: "Permanent Ban Issued"
                description: "**{player}** has been permanently banned."
                fields:
                  - { name: "Player", value: "{player}", inline: true }
                  - { name: "Staff", value: "{staff}", inline: true }
                  - { name: "Reason", value: "```{reason}```", inline: false }
                footer: "ID: {id}"
                """);

        Map<String, String> placeholders = new HashMap<>();
        placeholders.put("{player}", "Notch");
        placeholders.put("{staff}", "Tawny");
        placeholders.put("{reason}", "griefing");
        placeholders.put("{id}", "abc123");

        JsonObject payload = IntegrationService.buildWebhookPayload(config, placeholders);

        JsonArray embeds = payload.getAsJsonArray("embeds");
        assertNotNull(embeds);
        assertEquals(1, embeds.size());

        JsonObject embed = embeds.get(0).getAsJsonObject();
        assertEquals("Permanent Ban Issued", embed.get("title").getAsString());
        assertEquals("**Notch** has been permanently banned.", embed.get("description").getAsString());
        assertEquals(0xDC2626, embed.get("color").getAsInt());
        assertEquals("ID: abc123", embed.getAsJsonObject("footer").get("text").getAsString());

        JsonArray fields = embed.getAsJsonArray("fields");
        assertEquals(3, fields.size());
        assertEquals("Player", fields.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("Notch", fields.get(0).getAsJsonObject().get("value").getAsString());
        assertTrue(fields.get(0).getAsJsonObject().get("inline").getAsBoolean());
        assertEquals("Staff", fields.get(1).getAsJsonObject().get("name").getAsString());
        assertEquals("Tawny", fields.get(1).getAsJsonObject().get("value").getAsString());
        assertEquals("Reason", fields.get(2).getAsJsonObject().get("name").getAsString());
        assertEquals("```griefing```", fields.get(2).getAsJsonObject().get("value").getAsString());
        assertFalse(fields.get(2).getAsJsonObject().get("inline").getAsBoolean());
    }

    @Test
    void everyPlaceholderOfTheBundledBanMessageIsReplaced() {
        YamlConfiguration config = messageConfig("""
                title: "Permanent Ban Issued"
                description: "**{player}** has been permanently banned."
                fields:
                  - { name: "Player", value: "{player}", inline: true }
                  - { name: "Staff", value: "{staff}", inline: true }
                  - { name: "Reason", value: "```{reason}```", inline: false }
                footer: "ID: {id}"
                """);

        Map<String, String> placeholders = new HashMap<>();
        placeholders.put("{player}", "Steve");
        placeholders.put("{staff}", "Alex");
        placeholders.put("{reason}", "spam");
        placeholders.put("{id}", "id-1");

        JsonObject payload = IntegrationService.buildWebhookPayload(config, placeholders);
        String json = payload.toString();

        assertFalse(json.contains("{player}"));
        assertFalse(json.contains("{staff}"));
        assertFalse(json.contains("{reason}"));
        assertFalse(json.contains("{id}"));
        assertTrue(json.contains("Steve"));
        assertTrue(json.contains("Alex"));
    }

    @Test
    void aMessageWithoutFooterOrFieldsStillProducesAValidEmbed() {
        YamlConfiguration config = messageConfig("""
                title: "Player Unbanned"
                description: "{player} was unbanned."
                """);

        JsonObject payload = IntegrationService.buildWebhookPayload(config, new HashMap<>());
        JsonObject embed = payload.getAsJsonArray("embeds").get(0).getAsJsonObject();

        assertEquals("Player Unbanned", embed.get("title").getAsString());
        assertFalse(embed.has("footer"));
        assertEquals(0, embed.getAsJsonArray("fields").size());
    }

    @Test
    void anInvalidColourIsSkippedInsteadOfBreakingThePayload() {
        YamlConfiguration config = messageConfig("""
                title: "Broken colour"
                color: "not-a-colour"
                """);

        JsonObject payload = IntegrationService.buildWebhookPayload(config, new HashMap<>());
        JsonObject embed = payload.getAsJsonArray("embeds").get(0).getAsJsonObject();

        assertFalse(embed.has("color"));
        assertEquals("Broken colour", embed.get("title").getAsString());
    }

    @Test
    void placeholderReplacementLeavesUnknownTokensAlone() {
        assertEquals("hello {name}", IntegrationService.replacePlaceholders("hello {name}", Map.of("{other}", "x")));
        assertEquals("hello world", IntegrationService.replacePlaceholders("hello {name}", Map.of("{name}", "world")));
        assertEquals("", IntegrationService.replacePlaceholders(null, Map.of()));
    }
}
