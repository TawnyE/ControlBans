package ret.tawny.controlbans.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the offence action format used in {@code offences.yml}.
 *
 * <p>The format is {@code "TYPE"} for a permanent punishment and
 * {@code "TYPE duration"} for a temporary one. Getting it wrong must fail
 * loudly (the loader skips the action) rather than silently punish the wrong
 * way, so every rejection path is pinned down here.</p>
 */
class OffenceActionTest {

    @Test
    void aPermanentTypeWithoutADurationIsPermanent() {
        OffenceAction action = OffenceAction.parse("MUTE");
        assertEquals(PunishmentType.MUTE, action.type());
        assertTrue(action.permanent());
        assertEquals(-1L, action.durationSeconds());
        assertEquals(-1L, action.effectiveDurationSeconds());
    }

    @Test
    void everyPermanentTypeIsAccepted() {
        assertEquals(PunishmentType.BAN, OffenceAction.parse("BAN").type());
        assertEquals(PunishmentType.MUTE, OffenceAction.parse("MUTE").type());
        assertEquals(PunishmentType.WARN, OffenceAction.parse("WARN").type());
        assertEquals(PunishmentType.KICK, OffenceAction.parse("KICK").type());
        assertEquals(PunishmentType.VOICEMUTE, OffenceAction.parse("VOICEMUTE").type());
        assertEquals(PunishmentType.IPBAN, OffenceAction.parse("IPBAN").type());
        assertEquals(PunishmentType.IPMUTE, OffenceAction.parse("IPMUTE").type());
    }

    @Test
    void aTemporaryTypeNeedsADuration() {
        OffenceAction action = OffenceAction.parse("TEMPBAN 7d");
        assertEquals(PunishmentType.TEMPBAN, action.type());
        assertFalse(action.permanent());
        assertEquals(7 * 24 * 60 * 60L, action.durationSeconds());
        assertEquals(7 * 24 * 60 * 60L, action.effectiveDurationSeconds());
    }

    @Test
    void everyTemporaryTypeIsAccepted() {
        assertEquals(PunishmentType.TEMPBAN, OffenceAction.parse("TEMPBAN 1h").type());
        assertEquals(PunishmentType.TEMPMUTE, OffenceAction.parse("TEMPMUTE 1h").type());
        assertEquals(PunishmentType.TEMPVOICEMUTE, OffenceAction.parse("TEMPVOICEMUTE 1h").type());
        assertEquals(PunishmentType.TEMPIPBAN, OffenceAction.parse("TEMPIPBAN 1h").type());
        assertEquals(PunishmentType.TEMPIPMUTE, OffenceAction.parse("TEMPIPMUTE 1h").type());
    }

    @Test
    void theTypeIsCaseInsensitive() {
        assertEquals(PunishmentType.TEMPMUTE, OffenceAction.parse("tempmute 1h").type());
        assertEquals(PunishmentType.MUTE, OffenceAction.parse("mute").type());
    }

    @Test
    void surroundingWhitespaceIsIgnored() {
        OffenceAction action = OffenceAction.parse("   TEMPBAN    12h   ");
        assertEquals(PunishmentType.TEMPBAN, action.type());
        assertEquals(12 * 60 * 60L, action.durationSeconds());
    }

    @Test
    void aBlankActionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> OffenceAction.parse(null));
        assertThrows(IllegalArgumentException.class, () -> OffenceAction.parse(""));
        assertThrows(IllegalArgumentException.class, () -> OffenceAction.parse("   "));
    }

    @Test
    void anUnknownTypeIsRejected() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> OffenceAction.parse("FLYHACK 7d"));
        assertTrue(error.getMessage().contains("FLYHACK"), error.getMessage());
    }

    @Test
    void aPermanentTypeWithADurationIsRejected() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> OffenceAction.parse("BAN 7d"));
        assertTrue(error.getMessage().toLowerCase(java.util.Locale.ROOT).contains("permanent"), error.getMessage());
    }

    @Test
    void aTemporaryTypeWithoutADurationIsRejected() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> OffenceAction.parse("TEMPMUTE"));
        assertTrue(error.getMessage().contains("duration"), error.getMessage());
    }

    @Test
    void anUnparsableDurationIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> OffenceAction.parse("TEMPBAN banana"));
        assertThrows(IllegalArgumentException.class, () -> OffenceAction.parse("TEMPBAN 0d"));
    }

    @Test
    void aNullTypeCannotBeConstructed() {
        assertThrows(IllegalArgumentException.class,
                () -> new OffenceAction(null, -1L, true));
    }

    @Test
    void aTemporaryActionNeedsAPositiveDuration() {
        assertThrows(IllegalArgumentException.class,
                () -> new OffenceAction(PunishmentType.TEMPMUTE, 0L, false));
        assertThrows(IllegalArgumentException.class,
                () -> new OffenceAction(PunishmentType.TEMPMUTE, -5L, false));
    }

    @Test
    void voiceActionsAreRecognised() {
        assertTrue(OffenceAction.parse("VOICEMUTE").isVoiceAction());
        assertTrue(OffenceAction.parse("TEMPVOICEMUTE 1h").isVoiceAction());
        assertFalse(OffenceAction.parse("MUTE").isVoiceAction());
        assertFalse(OffenceAction.parse("TEMPMUTE 1h").isVoiceAction());
    }

    @Test
    void textActionsAreRecognised() {
        assertTrue(OffenceAction.parse("MUTE").isTextAction());
        assertTrue(OffenceAction.parse("TEMPMUTE 1h").isTextAction());
        assertFalse(OffenceAction.parse("VOICEMUTE").isTextAction());
        // A ban is neither a text nor a voice action.
        assertFalse(OffenceAction.parse("BAN").isTextAction());
        assertFalse(OffenceAction.parse("BAN").isVoiceAction());
    }

    @Test
    void theFactoryMethodsProduceTheExpectedShape() {
        OffenceAction permanent = OffenceAction.permanent(PunishmentType.BAN);
        assertTrue(permanent.permanent());
        assertEquals(-1L, permanent.durationSeconds());

        OffenceAction temporary = OffenceAction.temporary(PunishmentType.TEMPMUTE, 3600L);
        assertFalse(temporary.permanent());
        assertEquals(3600L, temporary.durationSeconds());
    }
}
