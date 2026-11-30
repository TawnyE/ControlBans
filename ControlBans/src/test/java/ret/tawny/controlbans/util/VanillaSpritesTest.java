package ret.tawny.controlbans.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the bundled vanilla texture index.
 *
 * <p>The index is what keeps the /punish menu from showing the client's
 * "missing texture" box. It was generated from the real client jars, so these
 * tests pin down the behaviour that matters: a real texture is accepted, a
 * texture that never existed is not, and a texture in the wrong folder is
 * corrected.</p>
 */
class VanillaSpritesTest {

    private static final ServerVersion V_1_21_8 = ServerVersion.parse("1.21.8");
    private static final ServerVersion V_1_21_9 = ServerVersion.parse("1.21.9");
    private static final ServerVersion V_1_21_11 = ServerVersion.parse("1.21.11");
    private static final ServerVersion V_26_2 = ServerVersion.parse("26.2");

    @Test
    void theIndexIsNotEmpty() {
        assertTrue(VanillaSprites.size() > 1500,
                "the bundled index should know every vanilla texture, got " + VanillaSprites.size());
    }

    @Test
    void realTexturesAreKnown() {
        assertTrue(VanillaSprites.isKnown("item/paper", V_1_21_11));
        assertTrue(VanillaSprites.isKnown("item/diamond_sword", V_1_21_11));
        assertTrue(VanillaSprites.isKnown("block/cobweb", V_1_21_11));
        assertTrue(VanillaSprites.isKnown("block/jukebox_side", V_1_21_11));
        assertTrue(VanillaSprites.isKnown("block/tnt_side", V_1_21_11));
        assertTrue(VanillaSprites.isKnown("block/command_block_front", V_1_21_11));
    }

    @Test
    void texturesThatNeverExistedAreUnknown() {
        // These are the paths that made the menu look broken.
        assertFalse(VanillaSprites.isKnown("item/juke_box", V_1_21_11));
        assertFalse(VanillaSprites.isKnown("item/cobweb", V_1_21_11));
        assertFalse(VanillaSprites.isKnown("item/tnt", V_1_21_11));
        assertFalse(VanillaSprites.isKnown("item/command_block", V_1_21_11));
        assertFalse(VanillaSprites.isKnown("item/note_block", V_1_21_11));
    }

    @Test
    void aTextureInTheWrongFolderIsCorrected() {
        assertEquals("block/cobweb", VanillaSprites.correct("item/cobweb", V_1_21_11));
        assertEquals("item/hopper", VanillaSprites.correct("block/hopper", V_1_21_11));
        assertEquals("block/jukebox_side", VanillaSprites.correct("block/jukebox_side", V_1_21_11));
    }

    @Test
    void aPathThatDoesNotExistIsKeptButReported() {
        // It is up to the caller to drop it (punish.sprite-strict), the index
        // only reports it.
        assertEquals("item/does_not_exist", VanillaSprites.correct("item/does_not_exist", V_1_21_11));
        assertFalse(VanillaSprites.isKnown("item/does_not_exist", V_1_21_11));
    }

    @Test
    void theWrongPathsOfOlderVersionsAreCorrected() {
        // These shipped with ControlBans 6.3 and broke the icons of every
        // existing installation.
        assertEquals("block/jukebox_side", VanillaSprites.correct("item/juke_box", V_1_21_11));
        assertEquals("block/tnt_side", VanillaSprites.correct("item/tnt", V_1_21_11));
        assertEquals("block/command_block_front", VanillaSprites.correct("item/command_block", V_1_21_11));
    }

    @Test
    void guiSpritesAreNotChecked() {
        // The index only covers the item and block atlases.
        assertEquals("gui/hud/heart/full", VanillaSprites.correct("gui/hud/heart/full", V_1_21_11));
        assertFalse(VanillaSprites.isKnown("gui/hud/heart/full", V_1_21_11));
    }

    @Test
    void texturesAddedLaterAreOnlyKnownFromThatVersion() {
        // The copper spear was added in 1.21.11.
        assertFalse(VanillaSprites.isKnown("item/copper_spear", V_1_21_9));
        assertTrue(VanillaSprites.isKnown("item/copper_spear", V_1_21_11));
        assertTrue(VanillaSprites.isKnown("item/copper_spear", V_26_2));
    }

    @Test
    void removedTexturesAreNotKnownOnNewerVersions() {
        // The purpur and quartz pillar textures were removed in 26.2.
        assertTrue(VanillaSprites.isKnown("block/purpur_pillar", V_1_21_11));
        assertFalse(VanillaSprites.isKnown("block/purpur_pillar", V_26_2));
        assertTrue(VanillaSprites.isKnown("block/quartz_pillar", V_1_21_8));
        assertFalse(VanillaSprites.isKnown("block/quartz_pillar", V_26_2));
    }
}
