package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * SceneModel is the single place tile semantics are decided, so its rules are
 * pinned here. It is pure given a scene array, which is why it can be tested on
 * the JVM at all - the renderer logic it replaces could not be.
 */
public class SceneModelTest {

    private static final int OPAQUE_MID = 0xFF808080;
    private static final int OPAQUE_DARK = 0xFF101010;
    private static final int LCDC_UNSIGNED = 0x10;

    /** Builds a scene array where every tile has the given raw id. */
    private static int[] scene(int fillTileId) {
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        for (int i = 0; i < SceneModel.TILE_COUNT; i++) {
            setTile(data, i % SceneModel.TILES_WIDE, i / SceneModel.TILES_WIDE,
                    fillTileId, 0, OPAQUE_MID, 0);
        }
        return data;
    }

    private static void setTile(int[] data, int x, int y, int tileId, int attr, int color, int flags) {
        int o = NativeEmulator.SCENE_HEADER_INTS
                + (y * SceneModel.TILES_WIDE + x) * NativeEmulator.SCENE_TILE_INTS;
        data[o] = tileId;
        data[o + 1] = attr;
        data[o + 2] = 0;
        data[o + 3] = 0;
        data[o + 4] = color;
        data[o + 5] = flags;
        data[o + 6] = TileKey.of(tileId, LCDC_UNSIGNED, attr, false);
    }

    private static SceneModel resolve(int[] data, SceneProfile profile) {
        SceneModel model = new SceneModel();
        model.update(data, profile, RomProfile.GENERIC);
        return model;
    }

    // --- authored rules -------------------------------------------------

    @Test
    public void authoredClassesDriveHeightAndRole() {
        int[] data = scene(0x10);
        setTile(data, 1, 1, 0x20, 0, OPAQUE_MID, 0);
        setTile(data, 2, 1, 0x21, 0, OPAQUE_MID, 0);
        setTile(data, 3, 1, 0x22, 0, OPAQUE_MID, 0);
        setTile(data, 4, 1, 0x23, 0, OPAQUE_MID, 0);

        SceneProfile p = SceneProfile.forRom(null);
        p.solid.add(TileKey.fromLegacyTileId(0x20));
        p.low.add(TileKey.fromLegacyTileId(0x21));
        p.mid.add(TileKey.fromLegacyTileId(0x22));
        p.high.add(TileKey.fromLegacyTileId(0x23));

        SceneModel m = resolve(data, p);
        assertEquals(SceneModel.ROLE_SOLID, m.roleAt(1, 1));
        assertEquals(SceneModel.HEIGHT_SOLID, m.heightAt(1, 1), 1e-6f);
        assertEquals(SceneModel.ROLE_LOW, m.roleAt(2, 1));
        assertEquals(SceneModel.HEIGHT_LOW, m.heightAt(2, 1), 1e-6f);
        assertEquals(SceneModel.ROLE_MID, m.roleAt(3, 1));
        assertEquals(SceneModel.ROLE_HIGH, m.roleAt(4, 1));
    }

    @Test
    public void authoredTilesAreMarkedAuthored() {
        int[] data = scene(0x10);
        SceneProfile p = SceneProfile.forRom(null);
        p.solid.add(TileKey.fromLegacyTileId(0x10));
        SceneModel m = resolve(data, p);
        assertTrue(m.has(0, 0, SceneModel.FLAG_AUTHORED));
    }

    @Test
    public void unauthoredTilesFallBackToHeuristic() {
        SceneModel m = resolve(scene(0x10), SceneProfile.NONE);
        assertFalse(m.has(0, 0, SceneModel.FLAG_AUTHORED));
    }

    @Test
    public void floorAndWaterAndUiAreFlat() {
        int[] data = scene(0x10);
        setTile(data, 1, 1, 0x30, 0, OPAQUE_MID, 0);
        setTile(data, 2, 1, 0x31, 0, OPAQUE_MID, 0);
        setTile(data, 3, 1, 0x32, 0, OPAQUE_MID, 0);
        SceneProfile p = SceneProfile.forRom(null);
        p.floor.add(TileKey.fromLegacyTileId(0x30));
        p.water.add(TileKey.fromLegacyTileId(0x31));
        p.ui.add(TileKey.fromLegacyTileId(0x32));

        SceneModel m = resolve(data, p);
        assertTrue(m.has(1, 1, SceneModel.FLAG_FLAT));
        assertTrue(m.has(2, 1, SceneModel.FLAG_FLAT));
        assertTrue(m.has(3, 1, SceneModel.FLAG_FLAT));
        assertEquals(SceneModel.ROLE_WATER, m.roleAt(2, 1));
    }

    @Test
    public void raisedTilesAreNotFlat() {
        int[] data = scene(0x10);
        setTile(data, 1, 1, 0x40, 0, OPAQUE_MID, 0);
        SceneProfile p = SceneProfile.forRom(null);
        p.solid.add(TileKey.fromLegacyTileId(0x40));
        assertFalse(resolve(data, p).has(1, 1, SceneModel.FLAG_FLAT));
    }

    @Test
    public void hiddenTilesShortCircuitEverything() {
        int[] data = scene(0x10);
        setTile(data, 5, 5, 0x50, 0, OPAQUE_MID, 0);
        SceneProfile p = SceneProfile.forRom(null);
        p.hidden.add(TileKey.fromLegacyTileId(0x50));
        p.solid.add(TileKey.fromLegacyTileId(0x50));

        SceneModel m = resolve(data, p);
        assertTrue(m.has(5, 5, SceneModel.FLAG_HIDDEN));
        assertEquals(SceneModel.ROLE_HIDDEN, m.roleAt(5, 5));
        assertFalse("hidden must not also be flat", m.has(5, 5, SceneModel.FLAG_FLAT));
        assertEquals(0f, m.heightAt(5, 5), 1e-6f);
    }

    // --- regions --------------------------------------------------------

    @Test
    public void regionHeightOverrideBeatsProfileOverride() {
        int[] data = scene(0x60);
        SceneProfile p = SceneProfile.forRom(null);
        p.heightOverrides.put(TileKey.fromLegacyTileId(0x60), 0.5f);
        SceneProfile.Region r = new SceneProfile.Region();
        r.name = "hud";
        r.x1 = 0; r.y1 = 0; r.x2 = 3; r.y2 = 3;
        r.heightOverrides.put(TileKey.fromLegacyTileId(0x60), 0.9f);
        p.regions.add(r);

        SceneModel m = resolve(data, p);
        assertEquals(0.9f, m.heightAt(1, 1), 1e-6f);
        assertEquals("hud", m.regionName[SceneModel.indexOf(1, 1)]);
        assertEquals(0.5f, m.heightAt(9, 9), 1e-6f);
        assertEquals("", m.regionName[SceneModel.indexOf(9, 9)]);
    }

    @Test
    public void regionVoxelSolidIsScopedToTheRegion() {
        int[] data = scene(0x61);
        SceneProfile p = SceneProfile.forRom(null);
        SceneProfile.Region r = new SceneProfile.Region();
        r.name = "zone";
        r.x1 = 0; r.y1 = 0; r.x2 = 2; r.y2 = 2;
        r.voxelSolid.add(TileKey.fromLegacyTileId(0x61));
        p.regions.add(r);

        SceneModel m = resolve(data, p);
        assertTrue(m.has(1, 1, SceneModel.FLAG_VOXEL_SOLID));
        assertFalse(m.has(9, 9, SceneModel.FLAG_VOXEL_SOLID));
    }

    // --- tile identity --------------------------------------------------

    @Test
    public void tilesSharingAnIdButNotAKeyResolveIndependently() {
        // The whole point of TileKey: same raw id, different CGB palette.
        int[] data = scene(0x10);
        int keyPal0 = TileKey.of(0x70, LCDC_UNSIGNED, 0x00, true);
        int keyPal3 = TileKey.of(0x70, LCDC_UNSIGNED, 0x03, true);

        int o1 = NativeEmulator.SCENE_HEADER_INTS
                + SceneModel.indexOf(1, 1) * NativeEmulator.SCENE_TILE_INTS;
        data[o1] = 0x70; data[o1 + 1] = 0x00; data[o1 + 4] = OPAQUE_MID; data[o1 + 6] = keyPal0;
        int o2 = NativeEmulator.SCENE_HEADER_INTS
                + SceneModel.indexOf(2, 1) * NativeEmulator.SCENE_TILE_INTS;
        data[o2] = 0x70; data[o2 + 1] = 0x03; data[o2 + 4] = OPAQUE_MID; data[o2 + 6] = keyPal3;

        SceneProfile p = SceneProfile.forRom(null);
        p.solid.add(keyPal0);

        SceneModel m = resolve(data, p);
        assertEquals(SceneModel.ROLE_SOLID, m.roleAt(1, 1));
        assertFalse("palette 3 must not inherit palette 0's rule",
                m.roleAt(2, 1) == SceneModel.ROLE_SOLID);
    }

    // --- connectivity (replaces the hardcoded Tetris names) -------------

    @Test
    public void connectedFlagComesFromTheProfileNotHardcodedNames() {
        int[] data = scene(0x80);
        SceneProfile p = SceneProfile.forRom(null);
        p.modelTiles.put(TileKey.fromLegacyTileId(0x80), "brick");
        p.connectedModels.add("brick");

        SceneModel m = resolve(data, p);
        assertEquals("brick", m.modelAt(0, 0));
        assertTrue(m.has(0, 0, SceneModel.FLAG_CONNECTED));
    }

    @Test
    public void modelWithoutConnectedDeclarationIsNotConnected() {
        int[] data = scene(0x81);
        SceneProfile p = SceneProfile.forRom(null);
        p.modelTiles.put(TileKey.fromLegacyTileId(0x81), "crate");

        SceneModel m = resolve(data, p);
        assertEquals("crate", m.modelAt(0, 0));
        assertFalse(m.has(0, 0, SceneModel.FLAG_CONNECTED));
    }

    // --- window layer ---------------------------------------------------

    @Test
    public void windowFlagIsCarriedThroughFromNativeResolution() {
        int[] data = scene(0x10);
        setTile(data, 7, 7, 0x10, 0, OPAQUE_MID, NativeEmulator.TILE_FLAG_WINDOW);
        SceneModel m = resolve(data, SceneProfile.NONE);
        assertTrue(m.has(7, 7, SceneModel.FLAG_WINDOW));
        assertFalse(m.has(0, 0, SceneModel.FLAG_WINDOW));
    }

    // --- heuristics -----------------------------------------------------

    @Test
    public void mostFrequentTileBecomesTheFloor() {
        int[] data = scene(0x90);
        setTile(data, 0, 0, 0x91, 0, OPAQUE_DARK, 0);
        SceneModel m = resolve(data, SceneProfile.NONE);
        assertEquals(TileKey.fromLegacyTileId(0x90), m.commonFloorKey());
        assertEquals(SceneModel.ROLE_FLOOR, m.roleAt(5, 5));
        assertTrue(m.has(5, 5, SceneModel.FLAG_FLAT));
    }

    @Test
    public void blankTilesDoNotCountAsFloorEvidence() {
        int[] data = scene(0x92);
        // Fill most of the screen with fully transparent tiles.
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                setTile(data, x, y, 0x93, 0, 0x00000000, 0);
            }
        }
        setTile(data, 0, 0, 0x92, 0, OPAQUE_MID, 0);
        setTile(data, 1, 0, 0x92, 0, OPAQUE_MID, 0);

        SceneModel m = resolve(data, SceneProfile.NONE);
        assertEquals("transparent tiles must not win the floor vote",
                TileKey.fromLegacyTileId(0x92), m.commonFloorKey());
    }

    @Test
    public void authoredProfileDoesNotGetHeuristicFlatFloor() {
        // An authored profile that says nothing about a tile means it is not
        // scenery, so the heuristic must not silently flatten it.
        int[] data = scene(0xA0);
        SceneProfile authored = SceneProfile.forRom(null);
        authored.solid.add(TileKey.fromLegacyTileId(0xEE));

        assertFalse(resolve(data, authored).has(5, 5, SceneModel.FLAG_FLAT));
        assertTrue(resolve(data, SceneProfile.NONE).has(5, 5, SceneModel.FLAG_FLAT));
    }

    @Test
    public void heuristicHeightsSnapToDiscreteLevels() {
        // A continuous height per tile made detailed artwork read as noise:
        // neighbouring tiles of one surface each landed at their own height.
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                int shade = (x * 13 + y * 7) & 0xFF;
                int color = 0xFF000000 | (shade << 16) | (shade << 8) | shade;
                setTile(data, x, y, (x * 3 + y) & 0xFF, 0, color, 0);
            }
        }
        SceneModel m = resolve(data, SceneProfile.NONE);

        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                float h = m.heightAt(x, y);
                boolean known = false;
                for (float level : SceneModel.RELIEF_LEVELS) {
                    if (Math.abs(level - h) < 1e-6f) {
                        known = true;
                    }
                }
                assertTrue("height " + h + " at " + x + "," + y + " is not a relief level", known);
            }
        }
    }

    @Test
    public void reliefLevelRisesWithScore() {
        assertEquals(0, SceneModel.reliefLevelFor(0f));
        assertEquals(0, SceneModel.reliefLevelFor(0.30f));
        assertEquals(1, SceneModel.reliefLevelFor(0.31f));
        assertEquals(1, SceneModel.reliefLevelFor(0.70f));
        assertEquals(2, SceneModel.reliefLevelFor(0.71f));
        assertEquals(3, SceneModel.reliefLevelFor(2f));
    }

    @Test
    public void reliefLevelsAscend() {
        for (int i = 1; i < SceneModel.RELIEF_LEVELS.length; i++) {
            assertTrue("levels must ascend",
                    SceneModel.RELIEF_LEVELS[i] > SceneModel.RELIEF_LEVELS[i - 1]);
        }
    }

    @Test
    public void heuristicHeightIsClamped() {
        int[] data = scene(0xB0);
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                setTile(data, x, y, (x + y) & 0xFF, 0x80, OPAQUE_DARK, 0);
            }
        }
        SceneModel m = resolve(data, SceneProfile.NONE);
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                assertTrue("height out of range at " + x + "," + y,
                        m.heightAt(x, y) >= -1f && m.heightAt(x, y) <= 0.090f);
            }
        }
    }

    // --- reuse ----------------------------------------------------------

    @Test
    public void repeatedUpdatesDoNotLeakStateBetweenFrames() {
        SceneModel m = new SceneModel();
        SceneProfile p = SceneProfile.forRom(null);
        p.hidden.add(TileKey.fromLegacyTileId(0xC0));

        m.update(scene(0xC0), p, RomProfile.GENERIC);
        assertTrue(m.has(0, 0, SceneModel.FLAG_HIDDEN));

        m.update(scene(0xC1), p, RomProfile.GENERIC);
        assertFalse("hidden flag must not survive into the next frame",
                m.has(0, 0, SceneModel.FLAG_HIDDEN));
    }

    @Test
    public void histogramIsRebuiltEachFrame() {
        SceneModel m = new SceneModel();
        m.update(scene(0xD0), SceneProfile.NONE, RomProfile.GENERIC);
        assertEquals(SceneModel.TILE_COUNT, m.frequency(TileKey.fromLegacyTileId(0xD0)));

        m.update(scene(0xD1), SceneProfile.NONE, RomProfile.GENERIC);
        assertEquals("stale counts must be cleared", 0, m.frequency(TileKey.fromLegacyTileId(0xD0)));
        assertEquals(SceneModel.TILE_COUNT, m.frequency(TileKey.fromLegacyTileId(0xD1)));
    }

    @Test
    public void summaryDescribesTheResolvedScene() {
        SceneModel m = resolve(scene(0xE0), SceneProfile.NONE);
        assertNotNull(m.summary());
        assertTrue(m.summary().contains("flat"));
    }
}
