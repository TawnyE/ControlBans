package ret.tawny.controlbans.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the sprite reference parser.
 *
 * <p>The atlas is the part that is easy to get wrong: Minecraft 1.21.11 moved
 * the item textures out of the {@code minecraft:blocks} atlas into a new
 * {@code minecraft:items} atlas. A sprite that points at the wrong atlas
 * renders as nothing, so the version-dependent choice is pinned down here.</p>
 */
class SpriteRefTest {

    private static final ServerVersion V_1_21_8 = ServerVersion.parse("1.21.8");
    private static final ServerVersion V_1_21_9 = ServerVersion.parse("1.21.9");
    private static final ServerVersion V_1_21_10 = ServerVersion.parse("1.21.10");
    private static final ServerVersion V_1_21_11 = ServerVersion.parse("1.21.11");

    // =========================================================================
    //  Item sprites — the atlas changed in 1.21.11
    // =========================================================================

    @Test
    void itemSpritesUseTheBlocksAtlasOn1_21_9() {
        SpriteRef ref = SpriteRef.parse("item/paper", V_1_21_9);
        assertNotNull(ref);
        assertEquals("minecraft:blocks", ref.atlas());
        assertEquals("minecraft:item/paper", ref.sprite());
    }

    @Test
    void itemSpritesUseTheBlocksAtlasOn1_21_10() {
        SpriteRef ref = SpriteRef.parse("item/paper", V_1_21_10);
        assertNotNull(ref);
        assertEquals("minecraft:blocks", ref.atlas());
    }

    @Test
    void itemSpritesUseTheItemsAtlasOn1_21_11() {
        SpriteRef ref = SpriteRef.parse("item/paper", V_1_21_11);
        assertNotNull(ref);
        assertEquals("minecraft:items", ref.atlas());
        assertEquals("minecraft:item/paper", ref.sprite());
    }

    @Test
    void itemSpritesFallBackToTheItemsAtlasWithoutAVersion() {
        SpriteRef ref = SpriteRef.parse("item/paper", null);
        assertNotNull(ref);
        assertEquals("minecraft:items", ref.atlas());
    }

    // =========================================================================
    //  Block and GUI sprites
    // =========================================================================

    @Test
    void blockSpritesAlwaysUseTheBlocksAtlas() {
        assertEquals("minecraft:blocks", SpriteRef.parse("block/stone", V_1_21_9).atlas());
        assertEquals("minecraft:blocks", SpriteRef.parse("block/stone", V_1_21_11).atlas());
        assertEquals("minecraft:block/stone", SpriteRef.parse("block/stone", V_1_21_11).sprite());
    }

    @Test
    void everythingElseIsTreatedAsAGuiSprite() {
        SpriteRef ref = SpriteRef.parse("gui/hud/heart/full", V_1_21_11);
        assertNotNull(ref);
        assertEquals("minecraft:gui", ref.atlas());
        assertEquals("minecraft:gui/hud/heart/full", ref.sprite());
    }

    // =========================================================================
    //  Explicit form
    // =========================================================================

    @Test
    void anExplicitAtlasWins() {
        SpriteRef ref = SpriteRef.parse("minecraft:items:item/paper", V_1_21_9);
        assertNotNull(ref);
        assertEquals("minecraft:items", ref.atlas());
        assertEquals("minecraft:item/paper", ref.sprite());
    }

    @Test
    void anExplicitNonMinecraftNamespaceIsKept() {
        SpriteRef ref = SpriteRef.parse("custom:blocks:item/paper", V_1_21_11);
        assertNotNull(ref);
        assertEquals("custom:blocks", ref.atlas());
        assertEquals("custom:item/paper", ref.sprite());
    }

    // =========================================================================
    //  Rejection — a broken sprite can stop a dialog from opening
    // =========================================================================

    @Test
    void blankValuesAreRejected() {
        assertNull(SpriteRef.parse(null, V_1_21_11));
        assertNull(SpriteRef.parse("", V_1_21_11));
        assertNull(SpriteRef.parse("   ", V_1_21_11));
    }

    @Test
    void aPathWithoutASlashIsRejected() {
        assertNull(SpriteRef.parse("paper", V_1_21_11));
    }

    @Test
    void anUppercasePathIsNormalisedToLowercase() {
        // The client only accepts lowercase sprite paths, so the parser
        // normalises instead of rejecting.
        SpriteRef ref = SpriteRef.parse("item/Paper", V_1_21_11);
        assertNotNull(ref);
        assertEquals("minecraft:item/paper", ref.sprite());
        assertEquals("minecraft:items", ref.atlas());
    }

    @Test
    void anExplicitFormWithoutAPathIsRejected() {
        assertNull(SpriteRef.parse("minecraft:items", V_1_21_11));
        assertNull(SpriteRef.parse("minecraft:items:", V_1_21_11));
    }

    @Test
    void aPathWithIllegalCharactersIsRejected() {
        assertNull(SpriteRef.parse("item/paper!", V_1_21_11));
        assertNull(SpriteRef.parse("item/paper?x", V_1_21_11));
    }

    // =========================================================================
    //  The vanilla texture index
    // =========================================================================

    @Test
    void aSpriteInTheWrongFolderIsCorrected() {
        // The cobweb texture is a block texture, so "item/cobweb" would draw
        // the client's missing-texture box.
        SpriteRef ref = SpriteRef.parse("item/cobweb", V_1_21_11);
        assertNotNull(ref);
        assertEquals("minecraft:block/cobweb", ref.sprite());
        assertEquals("minecraft:blocks", ref.atlas());
    }

    @Test
    void aCorrectedBlockSpriteStaysInTheBlocksAtlas() {
        SpriteRef ref = SpriteRef.parse("block/cobweb", V_1_21_11);
        assertNotNull(ref);
        assertEquals("minecraft:block/cobweb", ref.sprite());
        assertEquals("minecraft:blocks", ref.atlas());
    }

    @Test
    void thePathIsExposedWithoutTheNamespace() {
        assertEquals("item/paper", SpriteRef.parse("item/paper", V_1_21_11).path());
        assertEquals("block/stone", SpriteRef.parse("block/stone", V_1_21_11).path());
    }

    // =========================================================================
    //  Helpers
    // =========================================================================

    @Test
    void theAtlasNameIsWithoutTheNamespace() {
        assertEquals("items", SpriteRef.parse("item/paper", V_1_21_11).atlasName());
        assertEquals("blocks", SpriteRef.parse("item/paper", V_1_21_9).atlasName());
    }

    @Test
    void aParsedReferenceIsValid() {
        assertTrue(SpriteRef.parse("item/paper", V_1_21_11).isValid());
        assertFalse(new SpriteRef(null, null).isValid());
    }

    @Test
    void theVersionDrivesTheAtlasChoice() {
        assertEquals("minecraft:blocks", V_1_21_8.itemSpriteAtlas());
        assertEquals("minecraft:blocks", V_1_21_9.itemSpriteAtlas());
        assertEquals("minecraft:blocks", V_1_21_10.itemSpriteAtlas());
        assertEquals("minecraft:items", V_1_21_11.itemSpriteAtlas());
    }

    @Test
    void theObjectComponentIsOnlyAvailableFrom1_21_9() {
        assertFalse(V_1_21_8.supportsObjectComponent());
        assertTrue(V_1_21_9.supportsObjectComponent());
        assertTrue(V_1_21_11.supportsObjectComponent());
    }
}
