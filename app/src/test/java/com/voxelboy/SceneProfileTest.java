package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SceneProfileTest {

    private static SceneProfile roundTrip(SceneProfile source) throws Exception {
        return SceneProfile.fromJson(source.toJson());
    }

    @Test
    public void tileSetsSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.forRom(null);
        source.floor.add(0x01);
        source.water.add(0x02);
        source.ui.add(0x03);
        source.low.add(0x04);
        source.mid.add(0x05);
        source.high.add(0x06);
        source.solid.add(0x07);
        source.hidden.add(0x08);
        source.pixelDetail.add(0x09);
        source.voxelDetail.add(0x0A);

        SceneProfile result = roundTrip(source);

        assertEquals(source.floor, result.floor);
        assertEquals(source.water, result.water);
        assertEquals(source.ui, result.ui);
        assertEquals(source.low, result.low);
        assertEquals(source.mid, result.mid);
        assertEquals(source.high, result.high);
        assertEquals(source.solid, result.solid);
        assertEquals(source.hidden, result.hidden);
        assertEquals(source.pixelDetail, result.pixelDetail);
        assertEquals(source.voxelDetail, result.voxelDetail);
    }

    @Test
    public void cameraAndHeightScalarsSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.forRom(null);
        source.cameraYaw = 0.123f;
        source.cameraPitch = 1.234f;
        source.depthSkew = 0.345f;
        source.depthLift = 1.456f;
        source.screenScale = 1.5f;
        source.screenOffsetX = -0.25f;
        source.screenOffsetY = 0.75f;
        source.flatHeight = 0.011f;
        source.waterHeight = -0.022f;
        source.spriteHeight = 0.077f;

        SceneProfile result = roundTrip(source);

        assertEquals(source.cameraYaw, result.cameraYaw, 1e-6f);
        assertEquals(source.cameraPitch, result.cameraPitch, 1e-6f);
        assertEquals(source.depthSkew, result.depthSkew, 1e-6f);
        assertEquals(source.depthLift, result.depthLift, 1e-6f);
        assertEquals(source.screenScale, result.screenScale, 1e-6f);
        assertEquals(source.screenOffsetX, result.screenOffsetX, 1e-6f);
        assertEquals(source.screenOffsetY, result.screenOffsetY, 1e-6f);
        assertEquals(source.flatHeight, result.flatHeight, 1e-6f);
        assertEquals(source.waterHeight, result.waterHeight, 1e-6f);
        assertEquals(source.spriteHeight, result.spriteHeight, 1e-6f);
    }

    @Test
    public void heightOverridesSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.forRom(null);
        source.heightOverrides.put(0x2A, 0.0625f);
        source.heightOverrides.put(0xFF, 0.125f);

        SceneProfile result = roundTrip(source);

        assertEquals(2, result.heightOverrides.size());
        assertEquals(0.0625f, result.heightOverrides.get(0x2A), 1e-6f);
        assertEquals(0.125f, result.heightOverrides.get(0xFF), 1e-6f);
    }

    @Test
    public void regionsSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.forRom(null);
        SceneProfile.Region region = new SceneProfile.Region();
        region.name = "playfield";
        region.x1 = 2;
        region.y1 = 3;
        region.x2 = 11;
        region.y2 = 17;
        region.hidden.add(0x21);
        region.voxelSolid.add(0x22);
        region.heightOverrides.put(0x23, 0.09f);
        source.regions.add(region);

        SceneProfile result = roundTrip(source);

        assertEquals(1, result.regions.size());
        SceneProfile.Region out = result.regions.get(0);
        assertEquals("playfield", out.name);
        assertEquals(2, out.x1);
        assertEquals(3, out.y1);
        assertEquals(11, out.x2);
        assertEquals(17, out.y2);
        assertTrue(out.hidden.contains(0x21));
        assertTrue(out.voxelSolid.contains(0x22));
        assertEquals(0.09f, out.heightOverrides.get(0x23), 1e-6f);
    }

    @Test
    public void crc32MatchingSurvivesRoundTrip() throws Exception {
        byte[] data = new byte[0x8000];
        data[0x134] = 'T';
        RomInfo info = RomInfo.fromBytes("t.gb", data);

        SceneProfile source = SceneProfile.forRom(info);
        SceneProfile result = roundTrip(source);

        assertTrue(source.matches(info));
        assertTrue(result.matches(info));
    }

    @Test
    public void objectAndObjectsAliasesFoldIntoSolid() throws Exception {
        SceneProfile profile = SceneProfile.fromJson(
                "{\"name\":\"aliases\",\"object\":[\"11\"],\"objects\":[\"22\"],\"solid\":[\"33\"]}");
        assertTrue(profile.solid.contains(0x11));
        assertTrue(profile.solid.contains(0x22));
        assertTrue(profile.solid.contains(0x33));
    }

    @Test
    public void heightAndHeightOverridesKeysBothParse() throws Exception {
        SceneProfile profile = SceneProfile.fromJson(
                "{\"name\":\"h\",\"height\":{\"0a\":0.5},\"heightOverrides\":{\"0b\":0.25}}");
        assertEquals(0.5f, profile.heightOverrides.get(0x0A), 1e-6f);
        assertEquals(0.25f, profile.heightOverrides.get(0x0B), 1e-6f);
    }

    @Test
    public void tileKeysAreParsedAsHexAndNotTruncated() throws Exception {
        // Keys carry the CGB bank and palette above the low byte, so masking to
        // 0xFF (as this used to) collapsed distinct tiles onto one entry.
        SceneProfile profile = SceneProfile.fromJson("{\"name\":\"m\",\"floor\":[\"1603\",\"0A\"]}");
        assertTrue(profile.floor.contains(0x1603));
        assertTrue(profile.floor.contains(0x0A));
        assertFalse("0x1603 must not be truncated to 0x03", profile.floor.contains(0x03));
    }

    @Test
    public void wideTileKeysSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.forRom(null);
        source.solid.add(0x1603);
        source.heightOverrides.put(0x0821, 0.25f);
        source.modelTiles.put(0x1403, "brick");

        SceneProfile result = roundTrip(source);
        assertTrue(result.solid.contains(0x1603));
        assertEquals(0.25f, result.heightOverrides.get(0x0821), 1e-6f);
        assertEquals("brick", result.modelTiles.get(0x1403));
    }

    @Test
    public void connectedModelsSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.forRom(null);
        source.connectedModels.add("tetrisBlock");
        source.connectedModels.add("brick");

        SceneProfile result = roundTrip(source);
        assertTrue(result.connectedModels.contains("tetrisBlock"));
        assertTrue(result.connectedModels.contains("brick"));
    }

    @Test
    public void missingFieldsFallBackToDefaults() throws Exception {
        SceneProfile profile = SceneProfile.fromJson("{}");
        SceneProfile defaults = SceneProfile.forRom(null);
        assertEquals("Unnamed profile", profile.name);
        assertEquals(defaults.flatHeight, profile.flatHeight, 1e-6f);
        assertEquals(defaults.cameraPitch, profile.cameraPitch, 1e-6f);
        assertTrue(profile.floor.isEmpty());
    }

    @Test
    public void noneProfileIsNotAuthored() {
        assertTrue(SceneProfile.forRom(null).isAuthored());
        assertTrue(!SceneProfile.NONE.isAuthored());
    }
}
