package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.zip.CRC32;

public class RomInfoTest {

    /** Builds a ROM image with a header title at 0x134 and a CGB flag at 0x143. */
    private static byte[] rom(String title, int cgbFlag) {
        byte[] data = new byte[0x8000];
        byte[] titleBytes = title.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(titleBytes, 0, data, 0x134, Math.min(titleBytes.length, 0x0F));
        data[0x143] = (byte) cgbFlag;
        return data;
    }

    @Test
    public void readsTitleUppercasedAndTrimmed() {
        RomInfo info = RomInfo.fromBytes("tetris.gb", rom("Tetris", 0x00));
        assertEquals("TETRIS", info.title);
    }

    @Test
    public void titleStopsAtNulTerminator() {
        byte[] data = rom("ZELDA", 0x00);
        // Bytes after the NUL must not leak into the title.
        data[0x134 + 5] = 0;
        data[0x134 + 6] = 'X';
        assertEquals("ZELDA", RomInfo.fromBytes("z.gb", data).title);
    }

    @Test
    public void titleSkipsNonPrintableBytes() {
        byte[] data = rom("AB", 0x00);
        data[0x134 + 2] = 0x07;
        data[0x134 + 3] = 'C';
        assertEquals("ABC", RomInfo.fromBytes("a.gb", data).title);
    }

    @Test
    public void shortRomFallsBackToUnknownTitle() {
        assertEquals("Unknown ROM", RomInfo.fromBytes("tiny.gb", new byte[0x100]).title);
    }

    @Test
    public void blankTitleFallsBackToUnknownTitle() {
        assertEquals("Unknown ROM", RomInfo.fromBytes("blank.gb", new byte[0x8000]).title);
    }

    @Test
    public void detectsColorCapableFlags() {
        // 0x80 = CGB-enhanced, 0xC0 = CGB-only. Anything else is DMG.
        assertTrue(RomInfo.fromBytes("a.gbc", rom("A", 0x80)).colorCapable);
        assertTrue(RomInfo.fromBytes("a.gbc", rom("A", 0xC0)).colorCapable);
        assertFalse(RomInfo.fromBytes("a.gb", rom("A", 0x00)).colorCapable);
        assertFalse(RomInfo.fromBytes("a.gb", rom("A", 0x42)).colorCapable);
    }

    @Test
    public void crc32MatchesJavaUtilZip() {
        byte[] data = rom("TETRIS", 0x00);
        CRC32 expected = new CRC32();
        expected.update(data);
        assertEquals(expected.getValue(), RomInfo.fromBytes("tetris.gb", data).crc32);
    }

    @Test
    public void stableBaseNameStripsExtensionAndSanitises() {
        assertEquals("Link_s_Awakening_DX",
                RomInfo.fromBytes("Link's Awakening DX.gbc", rom("ZELDA", 0x80)).stableBaseName());
    }

    @Test
    public void stableBaseNameFallsBackToTitleWhenFileNameMissing() {
        assertEquals("TETRIS", RomInfo.fromBytes("", rom("Tetris", 0x00)).stableBaseName());
    }
}
