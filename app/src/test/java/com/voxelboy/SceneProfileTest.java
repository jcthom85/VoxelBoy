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

    // --- existing vs describing ------------------------------------------

    @Test
    public void anEmptyProfileExistsButDescribesNothing() {
        // The editor needs somewhere to write before anything is authored; that
        // placeholder must not be read as "the author decided this scene".
        SceneProfile placeholder = SceneProfile.forRom(null);
        assertTrue(placeholder.isAuthored());
        assertFalse(placeholder.describesScene());

        assertFalse(SceneProfile.NONE.isAuthored());
        assertFalse(SceneProfile.NONE.describesScene());
    }

    @Test
    public void anyClassifyingRuleMakesAProfileDescribeTheScene() throws Exception {
        assertTrue(SceneProfile.fromJson("{\"name\":\"a\",\"floor\":[\"2f\"]}").describesScene());
        assertTrue(SceneProfile.fromJson("{\"name\":\"a\",\"hidden\":[\"2f\"]}").describesScene());
        assertTrue(SceneProfile.fromJson(
                "{\"name\":\"a\",\"heightOverrides\":{\"2f\":0.5}}").describesScene());
        assertTrue(SceneProfile.fromJson(
                "{\"name\":\"a\",\"regions\":[{\"name\":\"r\",\"x\":0,\"y\":0,\"width\":2,\"h\":2}]}")
                .describesScene());
        // Camera tuning alone is presentation, not a decision about tiles.
        assertFalse(SceneProfile.fromJson(
                "{\"name\":\"a\",\"camera\":{\"pitch\":1.2}}").describesScene());
    }

    @Test
    public void anEmptyProfileStillGetsTheHeuristicFlatFloor() {
        // The bug this separates out: handing the editor's placeholder to the
        // renderer turned every tile into relief.
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        for (int i = 0; i < SceneModel.TILE_COUNT; i++) {
            int o = NativeEmulator.SCENE_HEADER_INTS + i * NativeEmulator.SCENE_TILE_INTS;
            data[o] = 0x40;
            data[o + 4] = 0xFF808080;
            data[o + 6] = TileKey.fromLegacyTileId(0x40);
        }

        SceneModel model = new SceneModel();
        model.update(data, SceneProfile.forRom(null), RomProfile.GENERIC);
        assertTrue("placeholder profile must not suppress the heuristic floor",
                model.has(5, 5, SceneModel.FLAG_FLAT));

        // A profile that does classify tiles keeps the old behaviour.
        SceneProfile authored = SceneProfile.forRom(null);
        authored.solid.add(TileKey.fromLegacyTileId(0xEE));
        model.update(data, authored, RomProfile.GENERIC);
        assertFalse("a describing profile still owns the scene",
                model.has(5, 5, SceneModel.FLAG_FLAT));
    }

    // --- named states -----------------------------------------------------

    private static final String STATES_JSON = "{\"name\":\"s\",\"defaultState\":\"gameplay\",\"states\":["
            + "{\"name\":\"gameplay\",\"priority\":1,\"match\":{\"all\":["
            + "{\"count\":{\"key\":\"2f\",\"x\":3,\"y\":2,\"w\":9,\"h\":16,\"min\":1}},"
            + "{\"not\":{\"windowVisible\":true}}]}},"
            + "{\"name\":\"paused\",\"priority\":8,\"match\":{\"any\":["
            + "{\"tileAt\":{\"x\":5,\"y\":8,\"key\":\"1603\"}},"
            + "{\"spriteCount\":{\"max\":0}}]}}]}";

    @Test
    public void statesSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.fromJson(STATES_JSON);
        SceneProfile result = roundTrip(source);

        assertEquals(2, result.states.size());
        assertEquals("gameplay", result.states.get(0).name);
        assertEquals(1, result.states.get(0).priority);
        assertEquals("paused", result.states.get(1).name);
        assertEquals(8, result.states.get(1).priority);
        assertEquals("gameplay", result.defaultState);
        assertEquals("gameplay", result.defaultSceneState().name);
    }

    @Test
    public void roundTrippedStatesMatchTheSameFrames() throws Exception {
        SceneProfile source = SceneProfile.fromJson(STATES_JSON);
        SceneProfile result = roundTrip(source);

        // A frame with no sprites: 'paused' (spriteCount max 0, priority 8)
        // must beat 'gameplay' before and after the round trip.
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        int spriteStart = NativeEmulator.SCENE_HEADER_INTS
                + SceneModel.TILE_COUNT * NativeEmulator.SCENE_TILE_INTS;
        for (int i = 0; i < NativeEmulator.SCENE_SPRITE_COUNT; i++) {
            data[spriteStart + i * NativeEmulator.SCENE_SPRITE_INTS] = -16;
            data[spriteStart + i * NativeEmulator.SCENE_SPRITE_INTS + 1] = -8;
        }
        SceneModel model = new SceneModel();
        model.update(data, source, RomProfile.GENERIC);
        assertEquals("paused", model.activeStateName());
        model.update(data, result, RomProfile.GENERIC);
        assertEquals("paused", model.activeStateName());
    }

    @Test
    public void profileWithoutStatesSerializesWithoutStateFields() throws Exception {
        String json = SceneProfile.forRom(null).toJson();
        assertFalse("no states field expected: " + json, json.contains("\"states\""));
        assertFalse("no defaultState field expected: " + json, json.contains("\"defaultState\""));

        SceneProfile result = SceneProfile.fromJson(json);
        assertTrue(result.states.isEmpty());
        assertEquals("", result.defaultState);
    }

    // --- connected block styles --------------------------------------------

    @Test
    public void connectedBlockStylesParseAndFallBackToDefaults() throws Exception {
        SceneProfile p = SceneProfile.fromJson("{\"name\":\"s\",\"connectedBlockStyles\":{"
                + "\"brick\":{\"zTop\":0.2,\"baseColor\":\"#ff112233\",\"sideLeftShade\":0.5}}}");

        SceneProfile.ConnectedBlockStyle brick = p.connectedBlockStyle("brick");
        assertEquals(0.2f, brick.zTop, 1e-6f);
        assertEquals(0xFF112233, brick.baseColor);
        assertEquals(0.5f, brick.sideLeftShade, 1e-6f);
        // Undeclared fields keep the defaults.
        assertEquals(SceneProfile.ConnectedBlockStyle.DEFAULT.bevelDrop, brick.bevelDrop, 1e-6f);

        // Unknown models get the shared default style, exactly like before.
        assertEquals(SceneProfile.ConnectedBlockStyle.DEFAULT, p.connectedBlockStyle("unknown"));
        assertEquals(SceneProfile.ConnectedBlockStyle.DEFAULT,
                SceneProfile.forRom(null).connectedBlockStyle("anything"));
    }

    /**
     * Each decorative layer of a connected block can be switched off. The block
     * itself - merged top face and side walls - has no off switch, because
     * without it there is nothing to decorate.
     */
    @Test
    public void everyPieceOfBlockTrimCanBeTurnedOff() throws Exception {
        SceneProfile p = SceneProfile.fromJson("{\"name\":\"s\",\"connectedBlockStyles\":{"
                + "\"plain\":{"
                + "\"shadowColor\":\"#00000000\","
                + "\"contactCenterColor\":\"#00000000\",\"contactEdgeColor\":\"#00000000\","
                + "\"ambientGapColor\":\"#00000000\","
                + "\"bevelThickness\":0,\"rimThickness\":0,"
                + "\"cornerCutSize\":0,\"silhouetteWidth\":0,\"capSize\":0}}}");

        SceneProfile.ConnectedBlockStyle plain = p.connectedBlockStyle("plain");
        assertEquals(0, plain.shadowColor);
        assertEquals(0, plain.contactCenterColor);
        assertEquals(0, plain.contactEdgeColor);
        assertEquals(0, plain.ambientGapColor);
        assertEquals(0f, plain.bevelThickness, 1e-6f);
        assertEquals(0f, plain.rimThickness, 1e-6f);
        assertEquals(0f, plain.cornerCutSize, 1e-6f);
        assertEquals(0f, plain.silhouetteWidth, 1e-6f);
        assertEquals(0f, plain.capSize, 1e-6f);

        // The switches survive a round trip, or re-saving a profile from the
        // editor would quietly turn the trim back on.
        SceneProfile.ConnectedBlockStyle again = roundTrip(p).connectedBlockStyle("plain");
        assertEquals(0, again.shadowColor);
        assertEquals(0f, again.rimThickness, 1e-6f);
        assertEquals(0f, again.capSize, 1e-6f);
        assertEquals(0f, again.silhouetteWidth, 1e-6f);
    }

    /** The default style draws every layer, which is what Tetris relies on. */
    @Test
    public void theDefaultStyleDrawsAllTrim() {
        SceneProfile.ConnectedBlockStyle d = SceneProfile.ConnectedBlockStyle.DEFAULT;
        assertTrue(d.shadowColor != 0);
        assertTrue(d.contactCenterColor != 0 || d.contactEdgeColor != 0);
        assertTrue(d.bevelThickness > 0f);
        assertTrue(d.rimThickness > 0f);
        assertTrue(d.silhouetteWidth > 0f);
        assertTrue(d.capSize > 0f);
    }

    @Test
    public void connectedBlockStylesSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.fromJson("{\"name\":\"s\",\"connectedBlockStyles\":{"
                + "\"brick\":{\"zBase\":-0.01,\"rimThickness\":0.07,\"shadowColor\":\"#22000000\","
                + "\"clampContactToBase\":false,\"ambientGapColor\":\"#309acd35\"}}}");
        SceneProfile result = roundTrip(source);

        SceneProfile.ConnectedBlockStyle style = result.connectedBlockStyle("brick");
        assertEquals(-0.01f, style.zBase, 1e-6f);
        assertEquals(0.07f, style.rimThickness, 1e-6f);
        assertEquals(0x22000000, style.shadowColor);
        assertFalse(style.clampContactToBase);
        assertEquals(0x309ACD35, style.ambientGapColor);
    }

    // --- the bundled Tetris profile ----------------------------------------

    /**
     * Parses the real shipped asset. A typo in an apply block or a malformed
     * state would otherwise surface as the repository silently dropping every
     * bundled profile at runtime.
     */
    @Test
    public void bundledTetrisProfileParsesWithItsStates() throws Exception {
        java.io.File file = new java.io.File("src/main/assets/profiles/tetris.json");
        if (!file.isFile()) {
            file = new java.io.File("app/src/main/assets/profiles/tetris.json");
        }
        byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
        SceneProfile p = SceneProfile.fromJson(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));

        assertEquals("gameplay", p.defaultState);
        assertTrue(p.connectedBlockStyles.containsKey("tetrisSettledBlock"));

        // Named rather than counted: adding a state should not fail this test,
        // but losing one of the recognised screens should.
        java.util.Set<String> names = new java.util.HashSet<>();
        for (SceneState state : p.states) {
            names.add(state.name);
        }
        for (String expected : new String[] {
                "startup", "continue-menu", "game-type-menu",
                "game-over", "pause", "tall-stack", "gameplay"}) {
            assertTrue("missing state " + expected, names.contains(expected));
        }

        // Startup swaps the gameplay layout for the full-screen text region.
        boolean sawFullScreenText = false;
        for (SceneProfile.Region region : p.regionsFor("startup")) {
            assertFalse("settled playfield blocks".equals(region.name));
            if ("full screen text".equals(region.name)) {
                sawFullScreenText = true;
            }
        }
        assertTrue(sawFullScreenText);
        assertTrue(p.placedModelsFor("startup").isEmpty());
        assertFalse(p.placedModelsFor("gameplay").isEmpty());

        // The base profile also survives a round trip.
        SceneProfile again = roundTrip(p);
        assertEquals(p.states.size(), again.states.size());
    }

    /**
     * Every bundled profile has to parse, not just Tetris.
     * {@code SceneProfileRepository} clears its whole list when any one of them
     * throws, so a typo in a newly added profile silently drops the others too.
     */
    @Test
    public void everyBundledProfileParses() throws Exception {
        java.io.File dir = new java.io.File("src/main/assets/profiles");
        if (!dir.isDirectory()) {
            dir = new java.io.File("app/src/main/assets/profiles");
        }
        java.io.File[] files = dir.listFiles();
        assertTrue("no bundled profiles found", files != null && files.length > 0);

        int parsed = 0;
        for (java.io.File file : files) {
            if (!file.getName().endsWith(".json")) {
                continue;
            }
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            SceneProfile profile = SceneProfile.fromJson(
                    new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            assertTrue(file.getName() + " must describe something", profile.describesScene());
            // A profile that matches no ROM can never be selected.
            assertFalse(file.getName() + " declares no matchCrc32", profile.crc32.isEmpty());
            roundTrip(profile);
            parsed++;
        }
        assertTrue("expected at least two bundled profiles", parsed >= 2);
    }

    @Test
    public void malformedStateRejectsTheWholeProfile() {
        // Same contract as every other malformed field: fromJson throws and the
        // repository skips the profile, rather than loading a corrupted one.
        try {
            SceneProfile.fromJson("{\"name\":\"bad\",\"floor\":[\"2f\"],"
                    + "\"states\":[{\"name\":\"x\",\"match\":{\"mystery\":true}}]}");
            throw new AssertionError("malformed state must reject the profile");
        } catch (Exception expected) {
            // expected
        }
    }
}
