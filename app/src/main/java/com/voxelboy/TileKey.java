package com.voxelboy;

/**
 * Canonical identity for a background/window tile.
 *
 * <p>A raw tile id from the tilemap is not an identity. LCDC bit 4 selects
 * signed or unsigned tile-data addressing, so id {@code 0x00} refers to
 * different graphics in each mode. On CGB the attribute byte additionally
 * selects the VRAM bank and the palette, so the same id can be several
 * distinct tiles on screen at once.
 *
 * <p>The key packs {@code (bank << 12) | (palette << 9) | index}, where
 * {@code index} is the 16-byte tile slot counted from {@code 0x8000} and
 * therefore spans {@code 0..383}. Flips and the BG-priority bit are
 * deliberately excluded: a mirrored wall is still the same wall, so folding
 * them in would fragment the key space without adding meaning.
 *
 * <p>Must stay in sync with the packing in {@code native_emulator.cpp}.
 */
final class TileKey {
    static final int INDEX_COUNT = 384;
    static final int PALETTE_SHIFT = 9;
    static final int BANK_SHIFT = 12;
    static final int INDEX_MASK = 0x1FF;
    static final int PALETTE_MASK = 0x07;
    /** One past the largest representable key, usable as an array size. */
    static final int KEY_SPACE = 1 << 13;

    private TileKey() {
    }

    /**
     * @param tileId raw byte from the tilemap
     * @param lcdc   the LCDC value live on the scanline that fetched the tile
     * @param attr   CGB attribute byte, or 0 on DMG
     * @param cgb    whether the core is running in CGB mode
     */
    static int of(int tileId, int lcdc, int attr, boolean cgb) {
        int index = indexOf(tileId, lcdc);
        int bank = cgb && (attr & 0x08) != 0 ? 1 : 0;
        int palette = cgb ? attr & PALETTE_MASK : 0;
        return (bank << BANK_SHIFT) | (palette << PALETTE_SHIFT) | index;
    }

    /** Tile-data slot from 0x8000, honouring LCDC.4 addressing. */
    static int indexOf(int tileId, int lcdc) {
        int id = tileId & 0xFF;
        if ((lcdc & 0x10) != 0) {
            return id;
        }
        // Signed mode addresses from 0x9000, which is slot 256.
        return 256 + (byte) id;
    }

    static int index(int key) {
        return key & INDEX_MASK;
    }

    static int palette(int key) {
        return (key >> PALETTE_SHIFT) & PALETTE_MASK;
    }

    static int bank(int key) {
        return (key >> BANK_SHIFT) & 1;
    }

    /** VRAM address of the tile's first byte. */
    static int address(int key) {
        return 0x8000 + index(key) * 16;
    }

    /**
     * Legacy authored profiles stored a raw tile id byte. Those profiles are all
     * DMG and were authored against unsigned addressing, where the id is the
     * slot index, bank and palette are 0, and the key is the index itself.
     */
    static int fromLegacyTileId(int tileId) {
        return tileId & 0xFF;
    }

    static String describe(int key) {
        return String.format(java.util.Locale.US, "bank%d/pal%d/$%04x",
                bank(key), palette(key), address(key));
    }
}
