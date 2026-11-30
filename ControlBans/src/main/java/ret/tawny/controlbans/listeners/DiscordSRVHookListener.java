package ret.tawny.controlbans.listeners;

import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.GameChatMessagePreProcessEvent;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;

public class DiscordSRVHookListener {

    private final ControlBansPlugin plugin;

    public DiscordSRVHookListener(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    @Subscribe
    public void onGameChatMessagePreProcess(GameChatMessagePreProcessEvent event) {
        Player player = event.getPlayer();
        if (player == null) return;

        if (plugin.getPlayerChatListener() != null
                && plugin.getPlayerChatListener().isMutedOrUnknown(player.getUniqueId())) {
            // The chat listener keeps a session snapshot containing both the
            // player mute and the IP mute state. Discord must use that
            // snapshot: reading a live address or doing a blocking database
            // lookup here can run on the wrong Folia region and delay the
            // Discord event.
            event.setCancelled(true);
        }
    }
}
