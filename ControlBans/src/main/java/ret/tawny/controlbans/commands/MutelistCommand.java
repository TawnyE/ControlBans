package ret.tawny.controlbans.commands;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.Punishment;

import java.util.ArrayList;
import java.util.List;

public class MutelistCommand extends CommandBase {

    private static final int ENTRIES_PER_PAGE = 10;

    public MutelistCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("mutelist");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.mutelist")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }

        int page = 1;
        if (args.length > 0) {
            try {
                page = Integer.parseInt(args[0]);
                if (page < 1) page = 1;
            } catch (NumberFormatException ignored) {
                sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " [page]")));
                return true;
            }
        }

        final int finalPage = page;

        SenderSnapshot feedbackSender = snapshotSender(sender);
        plugin.getStorage().getActiveMutes().thenAccept(mutes -> {
            List<Punishment> activeMutes = mutes.stream()
                    .filter(p -> p.getType().isAnyMute() && p.isActive() && !p.isExpired())
                    .sorted((a, b) -> Long.compare(b.getCreatedTime(), a.getCreatedTime()))
                    .toList();

            int maxPage = Math.max(1, (int) Math.ceil((double) activeMutes.size() / ENTRIES_PER_PAGE));
            int currentPage = Math.min(finalPage, maxPage);

            int startIndex = (currentPage - 1) * ENTRIES_PER_PAGE;
            int endIndex = Math.min(startIndex + ENTRIES_PER_PAGE, activeMutes.size());

            List<Component> lines = new ArrayList<>();
            lines.add(locale.getMessage("mutelist.header",
                    Placeholder.unparsed("count", String.valueOf(activeMutes.size()))));
            lines.add(Component.empty());

            if (activeMutes.isEmpty()) {
                lines.add(locale.getMessage("mutelist.empty"));
            } else {
                for (int i = startIndex; i < endIndex; i++) {
                    Punishment p = activeMutes.get(i);
                    String reason = p.getReason() != null ? p.getReason() : "Unspecified";
                    String staff = p.getStaffName() != null ? p.getStaffName() : "Console";
                    String target = p.getTargetName() != null ? p.getTargetName()
                            : (p.getTargetIp() != null ? ret.tawny.controlbans.util.IpUtil.maskIp(p.getTargetIp()) : "Unknown");
                    lines.add(locale.getMessage("mutelist.entry-typed",
                            Placeholder.unparsed("player", target),
                            Placeholder.unparsed("reason", reason),
                            Placeholder.unparsed("staff", staff),
                            Placeholder.unparsed("type", p.getType().name())));
                }
            }

            lines.add(Component.empty());
            lines.add(locale.getMessage("mutelist.page-info",
                    Placeholder.unparsed("page", String.valueOf(currentPage)),
                    Placeholder.unparsed("maxpage", String.valueOf(maxPage))));

            runForSender(feedbackSender, liveSender -> lines.forEach(liveSender::sendMessage));
        }).exceptionally(throwable -> {
            handlePunishmentError(throwable, feedbackSender, null);
            return null;
        });

        return true;
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return List.of("1", "2", "3");
        }
        return List.of();
    }
}
