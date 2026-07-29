package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

public class ProfileMatcherTest {

    private static byte[] rom(String title) {
        byte[] data = new byte[0x8000];
        byte[] titleBytes = title.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(titleBytes, 0, data, 0x134, Math.min(titleBytes.length, 0x0F));
        return data;
    }

    private static RomProfile matchOf(String fileName, String title) {
        return ProfileMatcher.match(RomInfo.fromBytes(fileName, rom(title)));
    }

    @Test
    public void matchesAdventureByTitle() {
        assertEquals("Top-down adventure profile", matchOf("la.gbc", "ZELDA").name);
    }

    @Test
    public void matchesRpgByTitle() {
        assertEquals("Top-down RPG profile", matchOf("p.gbc", "POKEMON RED").name);
    }

    @Test
    public void matchesSideScrollerByTitle() {
        assertEquals("Side-scroller profile stub", matchOf("sml.gb", "SUPER MARIOLAND").name);
    }

    @Test
    public void matchesPuzzleByTitle() {
        assertEquals("Puzzle profile stub", matchOf("t.gb", "TETRIS").name);
    }

    @Test
    public void matchesOnFileNameWhenHeaderTitleIsUnhelpful() {
        // The header title is blank, so only the file name can carry the signal.
        assertEquals("Top-down adventure profile", matchOf("Links Awakening.gbc", "").name);
    }

    @Test
    public void adventureTakesPrecedenceOverRpg() {
        // "ZELDA" is checked before "FINAL FANTASY"; a title containing both
        // must resolve to the earlier branch.
        assertEquals("Top-down adventure profile", matchOf("x.gb", "ZELDA FINAL FANTASY").name);
    }

    @Test
    public void unknownTitleFallsBackToGeneric() {
        assertSame(RomProfile.GENERIC, matchOf("unknown.gb", "SOMEGAME"));
    }

    @Test
    public void matchingIsCaseInsensitive() {
        assertEquals("Puzzle profile stub", matchOf("tetris.gb", "tetris").name);
    }
}
