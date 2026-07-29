package com.voxelboy;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * SceneModel drives rendering; SceneDecision is the single-tile view used by the
 * profile editor and scene captures. They previously disagreed - the renderer
 * flattened frequent tiles via a histogram while SceneDecision used a height
 * threshold - which meant the editor showed one thing and the screen another.
 *
 * <p>These tests pin the two together on authored tiles, where both are supposed
 * to be exact. Heuristic tiles are deliberately excluded: only SceneModel has
 * the whole-frame context needed to compute them.
 */
public class SceneModelAgreementTest {

    private static final int LCDC_UNSIGNED = 0x10;
    private static final int OPAQUE = 0xFF808080;

    private static int[] sceneWith(int[] keysByIndex) {
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        for (int i = 0; i < SceneModel.TILE_COUNT; i++) {
            int o = NativeEmulator.SCENE_HEADER_INTS + i * NativeEmulator.SCENE_TILE_INTS;
            data[o] = keysByIndex[i] & 0xFF;
            data[o + 4] = OPAQUE;
            data[o + 6] = keysByIndex[i];
        }
        return data;
    }

    private static SceneProfile authoredProfile() {
        SceneProfile p = SceneProfile.forRom(null);
        p.floor.add(TileKey.fromLegacyTileId(0x10));
        p.water.add(TileKey.fromLegacyTileId(0x11));
        p.ui.add(TileKey.fromLegacyTileId(0x12));
        p.low.add(TileKey.fromLegacyTileId(0x13));
        p.mid.add(TileKey.fromLegacyTileId(0x14));
        p.high.add(TileKey.fromLegacyTileId(0x15));
        p.solid.add(TileKey.fromLegacyTileId(0x16));
        p.hidden.add(TileKey.fromLegacyTileId(0x17));
        p.heightOverrides.put(TileKey.fromLegacyTileId(0x18), 0.077f);
        p.modelTiles.put(TileKey.fromLegacyTileId(0x19), "crate");

        SceneProfile.Region region = new SceneProfile.Region();
        region.name = "hud";
        region.x1 = 0;
        region.y1 = 0;
        region.x2 = 4;
        region.y2 = 4;
        region.hidden.add(TileKey.fromLegacyTileId(0x1A));
        region.heightOverrides.put(TileKey.fromLegacyTileId(0x1B), 0.099f);
        region.modelTiles.put(TileKey.fromLegacyTileId(0x19), "regionCrate");
        p.regions.add(region);
        return p;
    }

    /** Authored keys only; heuristic tiles have no SceneDecision equivalent. */
    private static final int[] AUTHORED =
            {0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x1B};

    @Test
    public void heightsAgreeOnAuthoredTiles() {
        SceneProfile p = authoredProfile();
        for (int key : AUTHORED) {
            int[] keys = new int[SceneModel.TILE_COUNT];
            java.util.Arrays.fill(keys, key);
            SceneModel model = new SceneModel();
            model.update(sceneWith(keys), p, RomProfile.GENERIC);

            for (int[] at : new int[][] {{2, 2}, {10, 10}}) {
                // Only compare where an authored rule actually set the height.
                // A tile with only a model authored (or one whose region rule
                // does not reach this position) falls through to SceneModel's
                // heuristics, which SceneDecision has no equivalent for.
                if (!model.has(at[0], at[1], SceneModel.FLAG_AUTHORED)) {
                    continue;
                }
                SceneDecision.Info info = SceneDecision.forTile(p, key, at[0], at[1]);
                assertEquals("height for key " + Integer.toHexString(key) + " at " + at[0] + "," + at[1],
                        info.height, model.heightAt(at[0], at[1]), 1e-6f);
            }
        }
    }

    @Test
    public void hiddenAgreesOnAuthoredTiles() {
        SceneProfile p = authoredProfile();
        for (int key : AUTHORED) {
            int[] keys = new int[SceneModel.TILE_COUNT];
            java.util.Arrays.fill(keys, key);
            SceneModel model = new SceneModel();
            model.update(sceneWith(keys), p, RomProfile.GENERIC);

            for (int[] at : new int[][] {{2, 2}, {10, 10}}) {
                SceneDecision.Info info = SceneDecision.forTile(p, key, at[0], at[1]);
                assertEquals("hidden for key " + Integer.toHexString(key),
                        info.hidden, model.has(at[0], at[1], SceneModel.FLAG_HIDDEN));
            }
        }
    }

    @Test
    public void regionAndModelAgreeOnAuthoredTiles() {
        SceneProfile p = authoredProfile();
        for (int key : AUTHORED) {
            int[] keys = new int[SceneModel.TILE_COUNT];
            java.util.Arrays.fill(keys, key);
            SceneModel model = new SceneModel();
            model.update(sceneWith(keys), p, RomProfile.GENERIC);

            for (int[] at : new int[][] {{2, 2}, {10, 10}}) {
                SceneDecision.Info info = SceneDecision.forTile(p, key, at[0], at[1]);
                int i = SceneModel.indexOf(at[0], at[1]);
                assertEquals("region for key " + Integer.toHexString(key),
                        info.region, model.regionName[i]);
                if (!model.has(at[0], at[1], SceneModel.FLAG_HIDDEN)) {
                    String expected = info.model.isEmpty() ? null : info.model;
                    assertEquals("model for key " + Integer.toHexString(key),
                            expected, model.modelName[i]);
                }
            }
        }
    }

    @Test
    public void voxelSolidAgreesOnAuthoredTiles() {
        SceneProfile p = authoredProfile();
        SceneProfile.Region region = p.regions.get(0);
        region.voxelSolid.add(TileKey.fromLegacyTileId(0x16));

        int[] keys = new int[SceneModel.TILE_COUNT];
        java.util.Arrays.fill(keys, TileKey.fromLegacyTileId(0x16));
        SceneModel model = new SceneModel();
        model.update(sceneWith(keys), p, RomProfile.GENERIC);

        for (int[] at : new int[][] {{2, 2}, {10, 10}}) {
            SceneDecision.Info info = SceneDecision.forTile(p, TileKey.fromLegacyTileId(0x16), at[0], at[1]);
            assertEquals(info.voxelSolid, model.has(at[0], at[1], SceneModel.FLAG_VOXEL_SOLID));
        }
    }
}
