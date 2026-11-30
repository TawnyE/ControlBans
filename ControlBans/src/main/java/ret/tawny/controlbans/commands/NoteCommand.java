package ret.tawny.controlbans.commands;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.services.NoteService.PlayerNote;
import ret.tawny.controlbans.util.TimeUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class NoteCommand extends CommandBase {

    public NoteCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("note");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.note")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (!plugin.getConfigManager().isNotesEnabled()) {
            sender.sendMessage(locale.getMessage("notes.disabled"));
            return true;
        }

        if (args.length < 1) {
            sender.sendMessage(locale.getMessage("notes.usage-view"));
            return true;
        }

        String targetName = args[0];
        SenderSnapshot feedbackSender = snapshotSender(sender);
        String staffName = sender.getName();
        resolveUuid(targetName).thenAccept(targetUuid -> {
            if (targetUuid == null) {
                sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(targetName)));
                return;
            }

            if (args.length >= 2 && args[1].equalsIgnoreCase("add")) {
                if (args.length < 3) {
                    sendToSender(feedbackSender, locale.getMessage("notes.usage-add"));
                    return;
                }
                StringJoiner noteJoiner = new StringJoiner(" ");
                for (int i = 2; i < args.length; i++) {
                    noteJoiner.add(args[i]);
                }
                String noteText = noteJoiner.toString();
                plugin.getNoteService().addNote(targetUuid, staffName, noteText).whenComplete((unused, throwable) -> {
                    if (throwable != null) {
                        if (throwable.getMessage() != null && throwable.getMessage().contains("notes-limit")) {
                            sendToSender(feedbackSender, locale.getMessage("notes.limit",
                                    Placeholder.unparsed("player", targetName)));
                        } else if (throwable.getMessage() != null && throwable.getMessage().contains("notes-disabled")) {
                            sendToSender(feedbackSender, locale.getMessage("notes.disabled"));
                        } else {
                            handlePunishmentError(throwable, feedbackSender, targetName);
                        }
                    } else {
                        sendToSender(feedbackSender, locale.getMessage("notes.added",
                                Placeholder.unparsed("player", targetName)));
                    }
                });
                return;
            }

            if (args.length >= 3 && args[1].equalsIgnoreCase("remove")) {
                int index;
                try {
                    index = Integer.parseInt(args[2]);
                } catch (NumberFormatException e) {
                    sendToSender(feedbackSender, locale.getMessage("notes.usage-remove"));
                    return;
                }
                plugin.getNoteService().removeNote(targetUuid, index).whenComplete((removed, throwable) -> {
                    if (throwable != null) {
                        handlePunishmentError(throwable, feedbackSender, targetName);
                    } else if (Boolean.TRUE.equals(removed)) {
                        sendToSender(feedbackSender, locale.getMessage("notes.removed",
                                Placeholder.unparsed("player", targetName),
                                Placeholder.unparsed("index", String.valueOf(index))));
                    } else {
                        sendToSender(feedbackSender, locale.getMessage("notes.invalid-index"));
                    }
                });
                return;
            }

            plugin.getNoteService().getNotes(targetUuid).whenComplete((playerNotes, throwable) -> {
                if (throwable != null) {
                    handlePunishmentError(throwable, feedbackSender, targetName);
                    return;
                }
                if (playerNotes.isEmpty()) {
                    sendToSender(feedbackSender, locale.getMessage("notes.no-notes",
                            Placeholder.unparsed("player", targetName)));
                    return;
                }

                List<Component> lines = new ArrayList<>();
                lines.add(locale.getMessage("notes.header",
                        Placeholder.unparsed("player", targetName)));
                lines.add(Component.empty());

                for (int i = 0; i < playerNotes.size(); i++) {
                    PlayerNote note = playerNotes.get(i);
                    String date = TimeUtil.formatDate(note.timestamp());
                    lines.add(locale.getMessage("notes.entry",
                            Placeholder.unparsed("index", String.valueOf(i + 1)),
                            Placeholder.unparsed("note", note.noteText()),
                            Placeholder.unparsed("staff", note.staffName()),
                            Placeholder.unparsed("date", date)));
                }

                runForSender(feedbackSender, liveSender -> lines.forEach(liveSender::sendMessage));
            });
        });

        return true;
    }

    private CompletableFuture<UUID> resolveUuid(String name) {
        return plugin.getPunishmentService().getPlayerResolver().getPlayerUuid(name);
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return getPlayerSuggestions(args[0]);
        }
        if (args.length == 2) {
            return List.of("add", "remove");
        }
        return List.of();
    }
}
