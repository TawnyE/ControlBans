package ret.tawny.controlbans.services;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry of the names of currently connected players.
 *
 * <p>Folia forbids reading a live {@link Player} from a region other than the
 * one that owns it. Tab completion is synchronous and therefore cannot wait
 * for a per-player region capture on every keystroke. Names are immutable for
 * the lifetime of a Minecraft session, so they can safely be copied into this
 * registry when a player joins and removed when that player quits.</p>
 */
public final class OnlinePlayerRegistry {

    private final Map<UUID, String> namesByUuid = new ConcurrentHashMap<>();

    /** Records the name captured for an online player. */
    public void track(UUID playerId, String playerName) {
        if (playerId == null || playerName == null || playerName.isBlank()) {
            return;
        }
        namesByUuid.put(playerId, playerName);
    }

    /** Removes a player who disconnected. */
    public void untrack(UUID playerId) {
        if (playerId != null) {
            namesByUuid.remove(playerId);
        }
    }

    /** Returns an immutable snapshot of the currently known player UUIDs. */
    public List<UUID> uuids() {
        return List.copyOf(namesByUuid.keySet());
    }

    /** Returns all currently known online names in case-insensitive order. */
    public List<String> names() {
        List<String> names = new ArrayList<>(namesByUuid.values());
        names.sort(Comparator.comparing(name -> name.toLowerCase(Locale.ROOT)));
        return names;
    }

    /** Returns the known online names that start with {@code prefix}. */
    public List<String> namesStartingWith(String prefix) {
        String normalized = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        for (String name : namesByUuid.values()) {
            if (name.toLowerCase(Locale.ROOT).startsWith(normalized)) {
                names.add(name);
            }
        }
        names.sort(Comparator.comparing(name -> name.toLowerCase(Locale.ROOT)));
        return names;
    }

    /**
     * Populates the registry for players who were already online when the
     * plugin was enabled. Their names are read in each player's own region.
     */
    public void initializeExistingPlayers(ControlBansPlugin plugin) {
        if (plugin == null || plugin.getSchedulerAdapter() == null) {
            return;
        }

        plugin.getSchedulerAdapter()
                .callSync(() -> Bukkit.getOnlinePlayers().stream().map(Player::getUniqueId).toList())
                .thenAccept(playerIds -> {
                    for (UUID playerId : playerIds) {
                        plugin.getSchedulerAdapter().runTaskForPlayer(playerId, (Player player) ->
                                track(player.getUniqueId(), player.getName()));
                    }
                });
    }

    /** Clears all cached names. */
    public void clear() {
        namesByUuid.clear();
    }
}
