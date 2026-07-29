package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Heuristic heights have to be steady over time or the scene visibly boils.
 * These tests drive many frames and assert the model settles, rather than
 * checking a single frame in isolation.
 */
public class SceneModelStabilityTest {

    private static final int LCDC_UNSIGNED = 0x10;
    private static final int OPAQUE_MID = 0xFF808080;
    private static final int OPAQUE_DARK = 0xFF202020;

    private static void put(int[] data, int x, int y, int tileId, int color) {
        int o = NativeEmulator.SCENE_HEADER_INTS
                + (y * SceneModel.TILES_WIDE + x) * NativeEmulator.SCENE_TILE_INTS;
        data[o] = tileId;
        data[o + 4] = color;
        data[o + 6] = TileKey.of(tileId, LCDC_UNSIGNED, 0, false);
    }

    /** A frame where {@code count} tiles use {@code tileId} and the rest use filler. */
    private static int[] frameWith(int tileId, int count, int fillerId) {
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        int placed = 0;
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                boolean useTarget = placed < count;
                put(data, x, y, useTarget ? tileId : fillerId, useTarget ? OPAQUE_MID : OPAQUE_DARK);
                if (useTarget) {
                    placed++;
                }
            }
        }
        return data;
    }

    private static int[] uniformFrame(int tileId) {
        return frameWith(tileId, SceneModel.TILE_COUNT, tileId);
    }

    @Test
    public void repeatedIdenticalFramesSettleToAConstantHeight() {
        SceneModel m = new SceneModel();
        int[] frame = uniformFrame(0x40);
        for (int i = 0; i < 60; i++) {
            m.update(frame, SceneProfile.NONE, RomProfile.GENERIC);
        }
        float settled = m.heightAt(3, 3);

        for (int i = 0; i < 20; i++) {
            m.update(frame, SceneProfile.NONE, RomProfile.GENERIC);
            assertEquals("height must not drift once settled", settled, m.heightAt(3, 3), 1e-6f);
        }
    }

    @Test
    public void tilesSharingAKeyShareAHeight() {
        // Neighbour contrast is per-position, so without settling per key the
        // same tile could be two different heights on screen at once.
        SceneModel m = new SceneModel();
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                // Checkerboard so contrast differs wildly between positions.
                put(data, x, y, ((x + y) & 1) == 0 ? 0x50 : 0x51,
                        ((x + y) & 1) == 0 ? OPAQUE_MID : OPAQUE_DARK);
            }
        }
        m.update(data, SceneProfile.NONE, RomProfile.GENERIC);

        float first = m.heightAt(0, 0);
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                if (((x + y) & 1) == 0) {
                    assertEquals("same key must mean same height at " + x + "," + y,
                            first, m.heightAt(x, y), 1e-6f);
                }
            }
        }
    }

    @Test
    public void heightApproachesGraduallyRatherThanJumping() {
        SceneModel m = new SceneModel();
        // Settle on a bright uniform screen.
        int[] bright = uniformFrame(0x60);
        for (int i = 0; i < 40; i++) {
            m.update(bright, SceneProfile.NONE, RomProfile.GENERIC);
        }
        float before = m.heightAt(5, 5);

        // Same tile key, but now surrounded by very different content.
        int[] contrasty = frameWith(0x60, SceneModel.TILE_COUNT / 2, 0x61);
        m.update(contrasty, SceneProfile.NONE, RomProfile.GENERIC);
        float afterOneFrame = m.heightAt(0, 0);

        float target = before;
        for (int i = 0; i < 60; i++) {
            m.update(contrasty, SceneProfile.NONE, RomProfile.GENERIC);
            target = m.heightAt(0, 0);
        }

        if (Math.abs(target - before) > 0.004f) {
            float movedInOneFrame = Math.abs(afterOneFrame - before);
            float totalMove = Math.abs(target - before);
            assertTrue("a single frame must not cover the whole change",
                    movedInOneFrame < totalMove * 0.9f);
        }
    }

    @Test
    public void floorStatusDoesNotFlapAcrossTheThreshold() {
        // A tile hovering either side of the floor threshold used to change role
        // and height every frame.
        SceneModel m = new SceneModel();
        int[] above = frameWith(0x70, 30, 0x71);
        int[] below = frameWith(0x70, 22, 0x71);

        m.update(above, SceneProfile.NONE, RomProfile.GENERIC);
        assertEquals(SceneModel.ROLE_FLOOR, m.roleAt(0, 0));

        for (int i = 0; i < 10; i++) {
            m.update(below, SceneProfile.NONE, RomProfile.GENERIC);
            assertEquals("22 occurrences is above the exit threshold, so floor must stick",
                    SceneModel.ROLE_FLOOR, m.roleAt(0, 0));
            m.update(above, SceneProfile.NONE, RomProfile.GENERIC);
            assertEquals(SceneModel.ROLE_FLOOR, m.roleAt(0, 0));
        }
    }

    @Test
    public void floorStatusIsGivenUpWhenFrequencyReallyDrops() {
        SceneModel m = new SceneModel();
        m.update(frameWith(0x72, 30, 0x73), SceneProfile.NONE, RomProfile.GENERIC);
        assertEquals(SceneModel.ROLE_FLOOR, m.roleAt(0, 0));

        // Well below the exit threshold, and no longer the most common tile.
        m.update(frameWith(0x72, 5, 0x73), SceneProfile.NONE, RomProfile.GENERIC);
        assertNotEquals("hysteresis must not make floor permanent",
                SceneModel.ROLE_FLOOR, m.roleAt(0, 0));
    }

    @Test
    public void authoredHeightsAreExactImmediately() {
        // Smoothing applies to heuristics only; an authored height is a
        // statement of fact and must not ease into place.
        SceneProfile p = SceneProfile.forRom(null);
        p.solid.add(TileKey.fromLegacyTileId(0x80));

        SceneModel m = new SceneModel();
        m.update(uniformFrame(0x80), p, RomProfile.GENERIC);
        assertEquals(SceneModel.HEIGHT_SOLID, m.heightAt(0, 0), 1e-6f);
    }

    @Test
    public void resetHistoryDropsSettledState() {
        SceneModel m = new SceneModel();
        int[] frame = frameWith(0x90, 30, 0x91);
        for (int i = 0; i < 40; i++) {
            m.update(frame, SceneProfile.NONE, RomProfile.GENERIC);
        }
        assertEquals(SceneModel.ROLE_FLOOR, m.roleAt(0, 0));

        m.resetHistory();
        m.update(frameWith(0x90, 5, 0x91), SceneProfile.NONE, RomProfile.GENERIC);
        assertFalse("floor history must not survive a ROM change",
                m.roleAt(0, 0) == SceneModel.ROLE_FLOOR && m.keyAt(0, 0) != m.commonFloorKey());
    }

    @Test
    public void heightsStayInRangeWhileSettling() {
        SceneModel m = new SceneModel();
        int[] a = frameWith(0xA0, 40, 0xA1);
        int[] b = frameWith(0xA0, 4, 0xA2);
        for (int i = 0; i < 50; i++) {
            m.update((i & 1) == 0 ? a : b, SceneProfile.NONE, RomProfile.GENERIC);
            for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
                for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                    float h = m.heightAt(x, y);
                    assertTrue("height " + h + " out of range", h >= 0f && h <= 0.090f);
                }
            }
        }
    }
}
