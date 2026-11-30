package ret.tawny.controlbans.model;

public enum PunishmentType {
    BAN("Ban", "banned", "controlbans_bans", "controlbans.ban"),
    TEMPBAN("Temporary Ban", "temporarily banned", "controlbans_bans", "controlbans.tempban"),
    MUTE("Mute", "muted", "controlbans_mutes", "controlbans.mute"),
    TEMPMUTE("Temporary Mute", "temporarily muted", "controlbans_mutes", "controlbans.tempmute"),
    WARN("Warning", "warned", "controlbans_warnings", "controlbans.warn"),
    KICK("Kick", "kicked", "controlbans_kicks", "controlbans.kick"),
    IPBAN("IP Ban", "IP banned", "controlbans_bans", "controlbans.ban.ip"),
    TEMPIPBAN("Temporary IP Ban", "temporarily IP banned", "controlbans_bans", "controlbans.ban.ip"),
    VOICEMUTE("Voice Mute", "voice muted", "controlbans_voicemutes", "controlbans.voicemute"),
    TEMPVOICEMUTE("Temporary Voice Mute", "temporarily voice muted", "controlbans_voicemutes", "controlbans.tempvoicemute"),
    IPMUTE("IP Mute", "IP muted", "controlbans_mutes", "controlbans.mute.ip"),
    TEMPIPMUTE("Temporary IP Mute", "temporarily IP muted", "controlbans_mutes", "controlbans.mute.ip");

    private final String displayName;
    private final String verb;
    private final String tableName;
    private final String permissionNode;

    PunishmentType(String displayName, String verb, String tableName, String permissionNode) {
        this.displayName = displayName;
        this.verb = verb;
        this.tableName = tableName;
        this.permissionNode = permissionNode;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getVerb() {
        return verb;
    }

    public String getTableName() {
        return tableName;
    }

    /**
     * The permission node a staff member needs for this punishment.
     *
     * <p>It is the very same node the dedicated commands use
     * ({@code /ban} → {@code controlbans.ban}, {@code /mute} →
     * {@code controlbans.mute}, …), so the punish UI cannot hand out a
     * punishment that the same staff member would not be allowed to issue
     * with the command.</p>
     */
    public String permissionNode() {
        return permissionNode;
    }

    public boolean isBan() {
        return this == BAN || this == TEMPBAN || this == IPBAN || this == TEMPIPBAN;
    }

    /** Chat / text mutes only — voice mutes are tracked separately. */
    public boolean isMute() {
        return this == MUTE || this == TEMPMUTE || this == IPMUTE || this == TEMPIPMUTE;
    }

    /** Voice-chat mutes only. */
    public boolean isVoiceMute() {
        return this == VOICEMUTE || this == TEMPVOICEMUTE;
    }

    /**
     * Every kind of mute. Used by list/report surfaces (history GUI, mutelist)
     * so a voice-muted player is not invisible just because they are not
     * chat-muted.
     */
    public boolean isAnyMute() {
        return isMute() || isVoiceMute();
    }

    public boolean isTemporary() {
        return this == TEMPBAN || this == TEMPMUTE || this == TEMPVOICEMUTE || this == TEMPIPBAN || this == TEMPIPMUTE;
    }
}