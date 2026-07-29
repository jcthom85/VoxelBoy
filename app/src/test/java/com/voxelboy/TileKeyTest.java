package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

/**
 * The packing here must stay identical to native_emulator.cpp, and the
 * addressing rules are the whole point of the key, so they are pinned
 * explicitly rather than inferred.
 */
public class TileKeyTest {

    private static final int LCDC_UNSIGNED = 0x10;
    private static final int LCDC_SIGNED = 0x00;

    @Test
    public void unsignedModeIndexesFrom0x8000() {
        assertEquals(0x8000, TileKey.address(TileKey.of(0x00, LCDC_UNSIGNED, 0, false)));
        assertEquals(0x8010, TileKey.address(TileKey.of(0x01, LCDC_UNSIGNED, 0, false)));
        assertEquals(0x8FF0, TileKey.address(TileKey.of(0xFF, LCDC_UNSIGNED, 0, false)));
    }

    @Test
    public void signedModeIndexesFrom0x9000() {
        assertEquals(0x9000, TileKey.address(TileKey.of(0x00, LCDC_SIGNED, 0, false)));
        assertEquals(0x9010, TileKey.address(TileKey.of(0x01, LCDC_SIGNED, 0, false)));
        // 0x80 is -128, so it addresses backwards from 0x9000.
        assertEquals(0x8800, TileKey.address(TileKey.of(0x80, LCDC_SIGNED, 0, false)));
        assertEquals(0x8FF0, TileKey.address(TileKey.of(0xFF, LCDC_SIGNED, 0, false)));
    }

    @Test
    public void lowIdsDifferBetweenAddressingModes() {
        // This is the bug the key exists to fix: ids 0x00-0x7F are different
        // graphics depending on LCDC.4.
        for (int id = 0x00; id <= 0x7F; id++) {
            assertNotEquals("id " + id + " should differ across addressing modes",
                    TileKey.of(id, LCDC_UNSIGNED, 0, false),
                    TileKey.of(id, LCDC_SIGNED, 0, false));
        }
    }

    @Test
    public void highIdsAliasBetweenAddressingModes() {
        // Ids 0x80-0xFF land on the same slots in both modes, so they must
        // produce the same key.
        for (int id = 0x80; id <= 0xFF; id++) {
            assertEquals("id " + id + " should alias across addressing modes",
                    TileKey.of(id, LCDC_UNSIGNED, 0, false),
                    TileKey.of(id, LCDC_SIGNED, 0, false));
        }
    }

    @Test
    public void indexStaysInRange() {
        for (int id = 0; id <= 0xFF; id++) {
            for (int lcdc : new int[] {LCDC_UNSIGNED, LCDC_SIGNED}) {
                int index = TileKey.indexOf(id, lcdc);
                assertTrue("index " + index + " out of range", index >= 0 && index < TileKey.INDEX_COUNT);
            }
        }
    }

    @Test
    public void cgbBankIsPartOfIdentity() {
        int bank0 = TileKey.of(0x40, LCDC_UNSIGNED, 0x00, true);
        int bank1 = TileKey.of(0x40, LCDC_UNSIGNED, 0x08, true);
        assertNotEquals(bank0, bank1);
        assertEquals(0, TileKey.bank(bank0));
        assertEquals(1, TileKey.bank(bank1));
    }

    @Test
    public void cgbPaletteIsPartOfIdentity() {
        int pal0 = TileKey.of(0x40, LCDC_UNSIGNED, 0x00, true);
        int pal5 = TileKey.of(0x40, LCDC_UNSIGNED, 0x05, true);
        assertNotEquals(pal0, pal5);
        assertEquals(5, TileKey.palette(pal5));
    }

    @Test
    public void flipsAndPriorityAreNotPartOfIdentity() {
        // A mirrored wall is still the same wall; folding flips in would
        // fragment the key space without adding meaning.
        int plain = TileKey.of(0x40, LCDC_UNSIGNED, 0x00, true);
        int xflip = TileKey.of(0x40, LCDC_UNSIGNED, 0x20, true);
        int yflip = TileKey.of(0x40, LCDC_UNSIGNED, 0x40, true);
        int priority = TileKey.of(0x40, LCDC_UNSIGNED, 0x80, true);
        assertEquals(plain, xflip);
        assertEquals(plain, yflip);
        assertEquals(plain, priority);
    }

    @Test
    public void dmgIgnoresAttributeByte() {
        // On DMG there is no attribute byte, so a stray value must not leak in.
        assertEquals(TileKey.of(0x40, LCDC_UNSIGNED, 0x00, false),
                TileKey.of(0x40, LCDC_UNSIGNED, 0xFF, false));
    }

    @Test
    public void keysFitTheDeclaredKeySpace() {
        int max = 0;
        for (int bank = 0; bank <= 1; bank++) {
            for (int pal = 0; pal <= 7; pal++) {
                int attr = (bank << 3) | pal;
                for (int id = 0; id <= 0xFF; id++) {
                    max = Math.max(max, TileKey.of(id, LCDC_SIGNED, attr, true));
                    max = Math.max(max, TileKey.of(id, LCDC_UNSIGNED, attr, true));
                }
            }
        }
        assertTrue("max key " + max + " exceeds KEY_SPACE", max < TileKey.KEY_SPACE);
    }

    @Test
    public void distinctInputsStayDistinct() {
        Set<Integer> seen = new HashSet<>();
        int expected = 0;
        for (int bank = 0; bank <= 1; bank++) {
            for (int pal = 0; pal <= 7; pal++) {
                for (int index = 0; index < TileKey.INDEX_COUNT; index++) {
                    seen.add((bank << TileKey.BANK_SHIFT) | (pal << TileKey.PALETTE_SHIFT) | index);
                    expected++;
                }
            }
        }
        assertEquals("packing must be collision-free", expected, seen.size());
    }

    @Test
    public void legacyProfileIdsMapToUnsignedBank0Palette0() {
        // Existing authored profiles are DMG and were written against unsigned
        // addressing, so a stored byte is the slot index directly.
        for (int id = 0; id <= 0xFF; id++) {
            assertEquals(TileKey.of(id, LCDC_UNSIGNED, 0, false), TileKey.fromLegacyTileId(id));
        }
    }
}
