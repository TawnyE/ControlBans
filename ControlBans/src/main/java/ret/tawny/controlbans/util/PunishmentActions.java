package ret.tawny.controlbans.util;

import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.model.ScheduledPunishment;

import java.util.Locale;
import java.util.Set;

/**
 * Shared mapping between the action names used by the punishment commands
 * ({@code ban}, {@code tempban}, {@code ipmute}, ...) and the internal
 * {@link ScheduledPunishment.ScheduledAction} / {@link PunishmentType} values.
 */
public final class PunishmentActions {

    public static final Set<String> VALID_ACTIONS = Set.of(
            "ban", "tempban", "mute", "tempmute", "kick", "warn",
            "voicemute", "tempvoicemute", "ipban", "tempipban", "ipmute", "tempipmute"
    );

    private PunishmentActions() {
    }

    public static ScheduledPunishment.ScheduledAction mapAction(String name) {
        return switch (normalize(name)) {
            case "ban" -> ScheduledPunishment.ScheduledAction.BAN;
            case "tempban" -> ScheduledPunishment.ScheduledAction.TEMPBAN;
            case "mute" -> ScheduledPunishment.ScheduledAction.MUTE;
            case "tempmute" -> ScheduledPunishment.ScheduledAction.TEMPMUTE;
            case "kick" -> ScheduledPunishment.ScheduledAction.KICK;
            case "warn" -> ScheduledPunishment.ScheduledAction.WARN;
            case "voicemute" -> ScheduledPunishment.ScheduledAction.VOICEMUTE;
            case "tempvoicemute" -> ScheduledPunishment.ScheduledAction.TEMPVOICEMUTE;
            case "ipban" -> ScheduledPunishment.ScheduledAction.IPBAN;
            case "tempipban" -> ScheduledPunishment.ScheduledAction.TEMPIPBAN;
            case "ipmute" -> ScheduledPunishment.ScheduledAction.IPMUTE;
            case "tempipmute" -> ScheduledPunishment.ScheduledAction.TEMPIPMUTE;
            default -> throw new IllegalArgumentException("Unknown action: " + name);
        };
    }

    public static PunishmentType mapActionToType(String name) {
        return switch (normalize(name)) {
            case "ban" -> PunishmentType.BAN;
            case "tempban" -> PunishmentType.TEMPBAN;
            case "mute" -> PunishmentType.MUTE;
            case "tempmute" -> PunishmentType.TEMPMUTE;
            case "kick" -> PunishmentType.KICK;
            case "warn" -> PunishmentType.WARN;
            case "voicemute" -> PunishmentType.VOICEMUTE;
            case "tempvoicemute" -> PunishmentType.TEMPVOICEMUTE;
            case "ipban" -> PunishmentType.IPBAN;
            case "tempipban" -> PunishmentType.TEMPIPBAN;
            case "ipmute" -> PunishmentType.IPMUTE;
            case "tempipmute" -> PunishmentType.TEMPIPMUTE;
            default -> throw new IllegalArgumentException("Unknown action: " + name);
        };
    }

    /** Permission node required to run the given action. */
    public static String mapActionToPermission(String name) {
        return switch (normalize(name)) {
            case "ban" -> "controlbans.ban";
            case "tempban" -> "controlbans.tempban";
            case "mute" -> "controlbans.mute";
            case "tempmute" -> "controlbans.tempmute";
            case "kick" -> "controlbans.kick";
            case "warn" -> "controlbans.warn";
            case "voicemute" -> "controlbans.voicemute";
            case "tempvoicemute" -> "controlbans.tempvoicemute";
            case "ipban", "tempipban" -> "controlbans.ban.ip";
            case "ipmute", "tempipmute" -> "controlbans.mute.ip";
            default -> "controlbans.bulkpunish";
        };
    }

    /** Whether the action is a temporary punishment (and therefore needs a duration). */
    public static boolean isTemporary(String name) {
        return normalize(name).contains("temp");
    }

    private static String normalize(String name) {
        if (name == null) throw new IllegalArgumentException("Action cannot be null");
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
