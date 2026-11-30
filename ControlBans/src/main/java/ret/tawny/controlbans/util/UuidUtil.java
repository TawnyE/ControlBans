package ret.tawny.controlbans.util;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.logging.Level;
import java.util.regex.Pattern;

public final class UuidUtil {

    private static final Pattern VALID_USERNAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_]{3,16}$");
    private static final java.util.logging.Logger LOGGER = java.util.logging.Logger.getLogger("ControlBans");
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .build();

    private UuidUtil() {}

    public static UUID parseUuid(String input) {
        if (input == null || input.isBlank()) return null;
        if (input.length() == 36) {
            try {
                return UUID.fromString(input);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        } else if (input.length() == 32) {
            return parseUuidFromless(input);
        }
        return null;
    }

    public static boolean isValidUsername(String playerName) {
        return playerName != null && VALID_USERNAME_PATTERN.matcher(playerName).matches();
    }

    public static UUID lookupUuid(String playerName) {
        if (!isValidUsername(playerName)) return null;
        return fetchFromMojang(playerName);
    }

    /**
     * Computes the UUID used by Minecraft's offline-mode player algorithm.
     * The supplied name is intentionally case-sensitive: the UUID is derived
     * from the exact spelling used when the player joined.
     */
    public static UUID offlineUuid(String playerName) {
        return UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + playerName).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static UUID fetchFromMojang(String playerName) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mojang.com/users/profiles/minecraft/" + playerName))
                    .timeout(java.time.Duration.ofSeconds(5))
                    .header("User-Agent", "ControlBans/6.0")
                    .GET()
                    .build();

            HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
                if (json.has("id")) {
                    return parseUuidFromless(json.get("id").getAsString());
                }
            } else if (response.statusCode() == 429) {
                LOGGER.warning("[ControlBans] Mojang API Rate Limit reached while looking up: " + playerName);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "[ControlBans] Failed Mojang UUID lookup for: " + playerName, e);
        }
        return null;
    }

    public static UUID parseUuidFromless(String id) {
        if (id == null || id.length() != 32) return null;
        try {
            return UUID.fromString(
                    id.substring(0, 8) + "-" +
                            id.substring(8, 12) + "-" +
                            id.substring(12, 16) + "-" +
                            id.substring(16, 20) + "-" +
                            id.substring(20, 32)
            );
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
