package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Locks in the tile-role resolution precedence. Phase 1 collapses the duplicated
 * copies of this logic in VoxelBoyRenderer into this single pass, so these
 * assertions are the contract that refactor has to preserve.
 */
public class SceneDecisionTest {

    private static SceneProfile profile() {
        return SceneProfile.forRom(null);
    }

    private static SceneProfile.Region region(String name, int x1, int y1, int x2, int y2) {
        SceneProfile.Region region = new SceneProfile.Region();
        region.name = name;
        region.x1 = x1;
        region.y1 = y1;
        region.x2 = x2;
        region.y2 = y2;
        return region;
    }

    @Test
    public void nullProfileResolvesWithoutThrowing() {
        SceneDecision.Info info = SceneDecision.forTile(null, 0x42, 3, 4);
        assertEquals("", info.region);
        assertEquals("", info.model);
        assertFalse(info.hidden);
    }

    @Test
    public void classMembershipDrivesDefaultHeight() {
        SceneProfile p = profile();
        p.floor.add(0x10);
        p.water.add(0x11);
        p.low.add(0x12);
        p.mid.add(0x13);
        p.high.add(0x14);
        p.solid.add(0x15);

        assertEquals(p.flatHeight, SceneDecision.forTile(p, 0x10, 0, 0).height, 1e-6f);
        assertEquals(p.waterHeight, SceneDecision.forTile(p, 0x11, 0, 0).height, 1e-6f);
        assertEquals(0.032f, SceneDecision.forTile(p, 0x12, 0, 0).height, 1e-6f);
        assertEquals(0.062f, SceneDecision.forTile(p, 0x13, 0, 0).height, 1e-6f);
        assertEquals(0.105f, SceneDecision.forTile(p, 0x14, 0, 0).height, 1e-6f);
        assertEquals(0.125f, SceneDecision.forTile(p, 0x15, 0, 0).height, 1e-6f);
    }

    @Test
    public void unclassifiedTileFallsBackToFlatHeight() {
        SceneProfile p = profile();
        assertEquals(p.flatHeight, SceneDecision.forTile(p, 0x77, 0, 0).height, 1e-6f);
    }

    @Test
    public void profileHeightOverrideBeatsClassDefault() {
        SceneProfile p = profile();
        p.solid.add(0x20);
        p.heightOverrides.put(0x20, 0.5f);
        assertEquals(0.5f, SceneDecision.forTile(p, 0x20, 0, 0).height, 1e-6f);
    }

    @Test
    public void regionHeightOverrideBeatsProfileOverride() {
        SceneProfile p = profile();
        p.heightOverrides.put(0x30, 0.5f);
        SceneProfile.Region r = region("hud", 0, 0, 4, 4);
        r.heightOverrides.put(0x30, 0.9f);
        p.regions.add(r);

        assertEquals(0.9f, SceneDecision.forTile(p, 0x30, 2, 2).height, 1e-6f);
        // Outside the region the profile-level override still applies.
        assertEquals(0.5f, SceneDecision.forTile(p, 0x30, 9, 9).height, 1e-6f);
    }

    @Test
    public void firstMatchingRegionWins() {
        SceneProfile p = profile();
        SceneProfile.Region first = region("first", 0, 0, 8, 8);
        first.heightOverrides.put(0x40, 0.11f);
        SceneProfile.Region second = region("second", 0, 0, 8, 8);
        second.heightOverrides.put(0x40, 0.22f);
        p.regions.add(first);
        p.regions.add(second);

        SceneDecision.Info info = SceneDecision.forTile(p, 0x40, 1, 1);
        assertEquals("first", info.region);
        assertEquals(0.11f, info.height, 1e-6f);
    }

    @Test
    public void regionBoundsAreInclusive() {
        SceneProfile p = profile();
        p.regions.add(region("box", 2, 3, 5, 7));
        assertEquals("box", SceneDecision.forTile(p, 0, 2, 3).region);
        assertEquals("box", SceneDecision.forTile(p, 0, 5, 7).region);
        assertEquals("", SceneDecision.forTile(p, 0, 1, 3).region);
        assertEquals("", SceneDecision.forTile(p, 0, 6, 7).region);
    }

    @Test
    public void hiddenComesFromProfileOrRegion() {
        SceneProfile p = profile();
        p.hidden.add(0x50);
        SceneProfile.Region r = region("hud", 0, 0, 2, 2);
        r.hidden.add(0x51);
        p.regions.add(r);

        assertTrue(SceneDecision.forTile(p, 0x50, 9, 9).hidden);
        assertTrue(SceneDecision.forTile(p, 0x51, 1, 1).hidden);
        assertFalse(SceneDecision.forTile(p, 0x51, 9, 9).hidden);
    }

    @Test
    public void hiddenTilesAreNeverFlat() {
        SceneProfile p = profile();
        p.floor.add(0x60);
        p.hidden.add(0x60);
        SceneDecision.Info info = SceneDecision.forTile(p, 0x60, 0, 0);
        assertTrue(info.hidden);
        assertFalse(info.flat);
    }

    @Test
    public void raisedTilesAreNotFlat() {
        SceneProfile p = profile();
        p.solid.add(0x61);
        assertFalse(SceneDecision.forTile(p, 0x61, 0, 0).flat);
    }

    @Test
    public void floorWaterAndUiAreFlat() {
        SceneProfile p = profile();
        p.floor.add(0x62);
        p.water.add(0x63);
        p.ui.add(0x64);
        assertTrue(SceneDecision.forTile(p, 0x62, 0, 0).flat);
        assertTrue(SceneDecision.forTile(p, 0x63, 0, 0).flat);
        assertTrue(SceneDecision.forTile(p, 0x64, 0, 0).flat);
    }

    @Test
    public void regionModelTileBeatsProfileModelTile() {
        SceneProfile p = profile();
        p.modelTiles.put(0x70, "profileModel");
        SceneProfile.Region r = region("zone", 0, 0, 3, 3);
        r.modelTiles.put(0x70, "regionModel");
        p.regions.add(r);

        assertEquals("regionModel", SceneDecision.forTile(p, 0x70, 1, 1).model);
        assertEquals("profileModel", SceneDecision.forTile(p, 0x70, 9, 9).model);
    }

    @Test
    public void voxelSolidOnlyComesFromRegions() {
        SceneProfile p = profile();
        SceneProfile.Region r = region("zone", 0, 0, 3, 3);
        r.voxelSolid.add(0x80);
        p.regions.add(r);

        assertTrue(SceneDecision.forTile(p, 0x80, 1, 1).voxelSolid);
        assertFalse(SceneDecision.forTile(p, 0x80, 9, 9).voxelSolid);
    }

    @Test
    public void tileKeysAreNotMaskedToAByte() {
        SceneProfile p = profile();
        p.solid.add(0x15);
        assertEquals(0.125f, SceneDecision.forTile(p, 0x15, 0, 0).height, 1e-6f);
        // 0x115 and 0x1615 both used to mask down to 0x15 and wrongly inherit its
        // rule. They are genuinely different tiles (different bank/palette), so
        // they must fall through to the default instead.
        assertEquals(p.flatHeight, SceneDecision.forTile(p, 0x115, 0, 0).height, 1e-6f);
        assertEquals(p.flatHeight, SceneDecision.forTile(p, 0x1615, 0, 0).height, 1e-6f);
    }

    @Test
    public void hiddenTilesReportNoHeight() {
        SceneProfile p = profile();
        p.solid.add(0x50);
        p.hidden.add(0x50);
        assertEquals(0f, SceneDecision.forTile(p, 0x50, 0, 0).height, 1e-6f);
    }
}
