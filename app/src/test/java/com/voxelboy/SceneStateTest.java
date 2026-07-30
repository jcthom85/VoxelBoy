package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Named-state recognition. Matching must be a pure function of one resolved
 * frame and the profile: no elapsed time, no file names, no history. The
 * precedence contract - priority first, declaration order on ties - and the
 * fallback contract - defaultState when valid, otherwise no state - are pinned
 * here.
 */
public class SceneStateTest {

    private static final int LCDC_UNSIGNED = 0x10;
    private static final int OPAQUE_MID = 0xFF808080;

    // --- fixtures ---------------------------------------------------------

    /** A scene filled with one tile id, all sprites hidden, no window. */
    private static int[] scene(int fillTileId) {
        int[] data = new int[NativeEmulator.SCENE_INT_COUNT];
        for (int y = 0; y < SceneModel.TILES_HIGH; y++) {
            for (int x = 0; x < SceneModel.TILES_WIDE; x++) {
                setTile(data, x, y, fillTileId, 0);
            }
        }
        hideAllSprites(data);
        return data;
    }

    private static void setTile(int[] data, int x, int y, int tileId, int tileFlags) {
        int o = NativeEmulator.SCENE_HEADER_INTS
                + (y * SceneModel.TILES_WIDE + x) * NativeEmulator.SCENE_TILE_INTS;
        data[o] = tileId;
        data[o + 4] = OPAQUE_MID;
        data[o + 5] = tileFlags;
        data[o + 6] = TileKey.of(tileId, LCDC_UNSIGNED, 0, false);
    }

    /** The native layer stores OAM y-16 / x-8, so hidden sprites sit at -16/-8. */
    private static void hideAllSprites(int[] data) {
        int spriteStart = NativeEmulator.SCENE_HEADER_INTS
                + SceneModel.TILE_COUNT * NativeEmulator.SCENE_TILE_INTS;
        for (int i = 0; i < NativeEmulator.SCENE_SPRITE_COUNT; i++) {
            int o = spriteStart + i * NativeEmulator.SCENE_SPRITE_INTS;
            data[o] = -16;
            data[o + 1] = -8;
        }
    }

    private static void showSprite(int[] data, int slot, int x, int y) {
        int spriteStart = NativeEmulator.SCENE_HEADER_INTS
                + SceneModel.TILE_COUNT * NativeEmulator.SCENE_TILE_INTS;
        int o = spriteStart + slot * NativeEmulator.SCENE_SPRITE_INTS;
        data[o] = y;
        data[o + 1] = x;
    }

    private static SceneModel resolve(int[] data, SceneProfile profile) {
        SceneModel model = new SceneModel();
        model.update(data, profile, RomProfile.GENERIC);
        return model;
    }

    private static SceneProfile profileWith(String statesJson) throws Exception {
        return SceneProfile.fromJson("{\"name\":\"states\",\"states\":" + statesJson + "}");
    }

    private static String state(String name, int priority, String match) {
        return "{\"name\":\"" + name + "\",\"priority\":" + priority + ",\"match\":" + match + "}";
    }

    // --- primitives -------------------------------------------------------

    @Test
    public void tileAtMatchesTheResolvedKey() throws Exception {
        SceneProfile p = profileWith("[" + state("title", 0,
                "{\"tileAt\":{\"x\":2,\"y\":1,\"key\":\"34\"}}") + "]");

        int[] data = scene(0x10);
        setTile(data, 2, 1, 0x34, 0);
        assertEquals("title", resolve(data, p).activeStateName());

        setTile(data, 2, 1, 0x35, 0);
        assertEquals("", resolve(data, p).activeStateName());
    }

    @Test
    public void countIsScopedToItsRegion() throws Exception {
        SceneProfile p = profileWith("[" + state("stacked", 0,
                "{\"count\":{\"key\":\"22\",\"x\":0,\"y\":0,\"w\":3,\"h\":3,\"min\":2}}") + "]");

        int[] inside = scene(0x10);
        setTile(inside, 0, 0, 0x22, 0);
        setTile(inside, 2, 2, 0x22, 0);
        assertEquals("stacked", resolve(inside, p).activeStateName());

        // The same two tiles outside the region must not count.
        int[] outside = scene(0x10);
        setTile(outside, 10, 10, 0x22, 0);
        setTile(outside, 11, 10, 0x22, 0);
        assertEquals("", resolve(outside, p).activeStateName());
    }

    @Test
    public void countWithoutRegionScansTheWholeScreen() throws Exception {
        SceneProfile p = profileWith("[" + state("full", 0,
                "{\"count\":{\"key\":\"10\",\"min\":" + SceneModel.TILE_COUNT + "}}") + "]");
        assertEquals("full", resolve(scene(0x10), p).activeStateName());
        assertEquals("", resolve(scene(0x11), p).activeStateName());
    }

    @Test
    public void countMaxZeroMatchesAbsence() throws Exception {
        SceneProfile p = profileWith("[" + state("empty", 0,
                "{\"count\":{\"key\":\"66\",\"max\":0}}") + "]");
        assertEquals("empty", resolve(scene(0x10), p).activeStateName());

        int[] data = scene(0x10);
        setTile(data, 4, 4, 0x66, 0);
        assertEquals("", resolve(data, p).activeStateName());
    }

    @Test
    public void windowVisibleReflectsResolvedWindowTiles() throws Exception {
        SceneProfile visible = profileWith("[" + state("menu", 0,
                "{\"windowVisible\":true}") + "]");
        SceneProfile absent = profileWith("[" + state("field", 0,
                "{\"windowVisible\":false}") + "]");

        int[] windowed = scene(0x10);
        setTile(windowed, 5, 5, 0x10, NativeEmulator.TILE_FLAG_WINDOW);
        assertEquals("menu", resolve(windowed, visible).activeStateName());
        assertEquals("", resolve(windowed, absent).activeStateName());

        int[] plain = scene(0x10);
        assertEquals("", resolve(plain, visible).activeStateName());
        assertEquals("field", resolve(plain, absent).activeStateName());
    }

    @Test
    public void spriteCountUsesTheRendererVisibilityRule() throws Exception {
        SceneProfile some = profileWith("[" + state("busy", 0,
                "{\"spriteCount\":{\"min\":3}}") + "]");
        SceneProfile none = profileWith("[" + state("still", 0,
                "{\"spriteCount\":{\"max\":0}}") + "]");

        int[] quiet = scene(0x10);
        assertEquals("still", resolve(quiet, none).activeStateName());
        assertEquals("", resolve(quiet, some).activeStateName());

        int[] busy = scene(0x10);
        showSprite(busy, 0, 20, 40);
        showSprite(busy, 5, 80, 40);
        showSprite(busy, 9, 140, 90);
        assertEquals("busy", resolve(busy, some).activeStateName());
        assertEquals("", resolve(busy, none).activeStateName());
    }

    @Test
    public void offscreenSpritesAreNotVisible() throws Exception {
        SceneProfile none = profileWith("[" + state("still", 0,
                "{\"spriteCount\":{\"max\":0}}") + "]");
        int[] data = scene(0x10);
        // Exactly on the hidden boundary in each direction.
        showSprite(data, 0, -8, 40);
        showSprite(data, 1, 40, -16);
        showSprite(data, 2, NativeEmulator.FRAME_WIDTH, 40);
        showSprite(data, 3, 40, NativeEmulator.FRAME_HEIGHT);
        assertEquals("still", resolve(data, none).activeStateName());
    }

    // --- combinators ------------------------------------------------------

    @Test
    public void allRequiresEveryChild() throws Exception {
        SceneProfile p = profileWith("[" + state("both", 0,
                "{\"all\":[{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"20\"}},"
                        + "{\"tileAt\":{\"x\":1,\"y\":0,\"key\":\"21\"}}]}") + "]");

        int[] data = scene(0x10);
        setTile(data, 0, 0, 0x20, 0);
        assertEquals("", resolve(data, p).activeStateName());

        setTile(data, 1, 0, 0x21, 0);
        assertEquals("both", resolve(data, p).activeStateName());
    }

    @Test
    public void anyRequiresOneChild() throws Exception {
        SceneProfile p = profileWith("[" + state("either", 0,
                "{\"any\":[{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"20\"}},"
                        + "{\"tileAt\":{\"x\":1,\"y\":0,\"key\":\"21\"}}]}") + "]");

        assertEquals("", resolve(scene(0x10), p).activeStateName());

        int[] data = scene(0x10);
        setTile(data, 1, 0, 0x21, 0);
        assertEquals("either", resolve(data, p).activeStateName());
    }

    @Test
    public void notInvertsAndNests() throws Exception {
        SceneProfile p = profileWith("[" + state("clear", 0,
                "{\"not\":{\"any\":[{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"20\"}},"
                        + "{\"windowVisible\":true}]}}") + "]");

        assertEquals("clear", resolve(scene(0x10), p).activeStateName());

        int[] withTile = scene(0x10);
        setTile(withTile, 0, 0, 0x20, 0);
        assertEquals("", resolve(withTile, p).activeStateName());

        int[] withWindow = scene(0x10);
        setTile(withWindow, 3, 3, 0x10, NativeEmulator.TILE_FLAG_WINDOW);
        assertEquals("", resolve(withWindow, p).activeStateName());
    }

    // --- precedence -------------------------------------------------------

    @Test
    public void higherPriorityWinsRegardlessOfDeclarationOrder() throws Exception {
        // Both match everything; the later state has the higher priority.
        SceneProfile p = profileWith("["
                + state("low", 1, "{\"count\":{\"key\":\"10\",\"min\":1}}") + ","
                + state("high", 5, "{\"count\":{\"key\":\"10\",\"min\":1}}") + "]");
        assertEquals("high", resolve(scene(0x10), p).activeStateName());
    }

    @Test
    public void declarationOrderBreaksPriorityTies() throws Exception {
        SceneProfile p = profileWith("["
                + state("first", 5, "{\"count\":{\"key\":\"10\",\"min\":1}}") + ","
                + state("second", 5, "{\"count\":{\"key\":\"10\",\"min\":1}}") + "]");
        assertEquals("first", resolve(scene(0x10), p).activeStateName());
    }

    // --- statelessness ----------------------------------------------------

    @Test
    public void recognitionCarriesNoHistoryBetweenFrames() throws Exception {
        // The regression harness restores save states at arbitrary frames, so
        // the same frame must resolve identically no matter what came before.
        SceneProfile p = profileWith("["
                + state("a", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"a0\"}}") + ","
                + state("b", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"b0\"}}") + "]");
        int[] frameA = scene(0xA0);
        int[] frameB = scene(0xB0);

        SceneModel model = new SceneModel();
        for (int i = 0; i < 8; i++) {
            model.update(frameA, p, RomProfile.GENERIC);
            assertEquals("a", model.activeStateName());
            model.update(frameB, p, RomProfile.GENERIC);
            assertEquals("b", model.activeStateName());
        }
    }

    // --- fallback ---------------------------------------------------------

    @Test
    public void defaultStateAppliesWhenNothingMatches() throws Exception {
        SceneProfile p = SceneProfile.fromJson("{\"name\":\"s\",\"defaultState\":\"idle\",\"states\":["
                + state("idle", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"77\"}}") + ","
                + state("other", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"78\"}}") + "]}");
        assertEquals("idle", resolve(scene(0x10), p).activeStateName());
    }

    @Test
    public void matchedStateBeatsTheDefault() throws Exception {
        SceneProfile p = SceneProfile.fromJson("{\"name\":\"s\",\"defaultState\":\"idle\",\"states\":["
                + state("idle", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"77\"}}") + ","
                + state("other", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"10\"}}") + "]}");
        assertEquals("other", resolve(scene(0x10), p).activeStateName());
    }

    @Test
    public void danglingDefaultStateMeansNoActiveState() throws Exception {
        SceneProfile p = SceneProfile.fromJson("{\"name\":\"s\",\"defaultState\":\"missing\",\"states\":["
                + state("idle", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"77\"}}") + "]}");
        assertEquals("", resolve(scene(0x10), p).activeStateName());
    }

    @Test
    public void profilesWithoutStatesExposeNoActiveState() throws Exception {
        assertEquals("", resolve(scene(0x10), SceneProfile.NONE).activeStateName());
        assertEquals("", resolve(scene(0x10), SceneProfile.forRom(null)).activeStateName());
        assertEquals("", resolve(scene(0x10), SceneProfile.fromJson("{}")).activeStateName());
    }

    // --- strict parsing ---------------------------------------------------

    @Test
    public void unknownOperatorIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"tileNear\":{\"x\":0,\"y\":0,\"key\":\"10\"}}") + "]"));
    }

    @Test
    public void ruleWithTwoOperatorsIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"windowVisible\":true,\"spriteCount\":{\"min\":1}}") + "]"));
    }

    @Test
    public void emptyCombinatorIsRejected() {
        assertThrows(Exception.class, () -> profileWith("[" + state("bad", 0, "{\"all\":[]}") + "]"));
        assertThrows(Exception.class, () -> profileWith("[" + state("bad", 0, "{\"any\":[]}") + "]"));
    }

    @Test
    public void stateWithoutMatchIsRejected() {
        assertThrows(Exception.class, () -> profileWith("[{\"name\":\"bad\",\"priority\":1}]"));
    }

    @Test
    public void stateWithoutNameIsRejected() {
        assertThrows(Exception.class, () -> profileWith("[{\"match\":{\"windowVisible\":true}}]"));
    }

    @Test
    public void duplicateStateNamesAreRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("twin", 0, "{\"windowVisible\":true}") + ","
                + state("twin", 1, "{\"windowVisible\":false}") + "]"));
    }

    @Test
    public void countWithoutBoundsIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"count\":{\"key\":\"10\"}}") + "]"));
    }

    @Test
    public void spriteCountWithoutBoundsIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"spriteCount\":{}}") + "]"));
    }

    @Test
    public void invertedBoundsAreRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"count\":{\"key\":\"10\",\"min\":5,\"max\":2}}") + "]"));
    }

    @Test
    public void tileAtOutsideTheScreenIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"tileAt\":{\"x\":20,\"y\":0,\"key\":\"10\"}}") + "]"));
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"tileAt\":{\"x\":0,\"y\":18,\"key\":\"10\"}}") + "]"));
    }

    @Test
    public void partialCountRegionIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"count\":{\"key\":\"10\",\"x\":3,\"w\":4,\"min\":1}}") + "]"));
    }

    @Test
    public void countRegionExtendingPastTheScreenIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0,
                "{\"count\":{\"key\":\"10\",\"x\":15,\"y\":0,\"w\":9,\"h\":1,\"min\":1}}") + "]"));
    }

    @Test
    public void tileKeyOutsideTheKeySpaceIsRejected() {
        assertThrows(Exception.class, () -> profileWith("["
                + state("bad", 0, "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"2000\"}}") + "]"));
    }

    // --- apply blocks -------------------------------------------------------

    /** A profile with one default-on region, one default-off region, one placed model. */
    private static String applyProfile(String statesJson) {
        return "{\"name\":\"s\","
                + "\"tileModels\":{\"slab\":{\"parts\":[]}},"
                + "\"placedModels\":[{\"name\":\"frame\",\"model\":\"slab\"}],"
                + "\"regions\":["
                + "{\"name\":\"overlay\",\"enabled\":false,\"x\":0,\"y\":0,\"width\":4,\"h\":4},"
                + "{\"name\":\"hud\",\"x\":0,\"y\":0,\"width\":4,\"h\":4}],"
                + "\"states\":" + statesJson + "}";
    }

    private static String applyState(String name, String match, String apply) {
        return "{\"name\":\"" + name + "\",\"match\":" + match + ",\"apply\":" + apply + "}";
    }

    @Test
    public void statesToggleNamedRegionsAndPlacedModels() throws Exception {
        SceneProfile p = SceneProfile.fromJson(applyProfile("["
                + applyState("menu", "{\"windowVisible\":false}",
                "{\"enableRegions\":[\"overlay\"],\"disableRegions\":[\"hud\"],"
                        + "\"placedModels\":{\"frame\":false}}") + "]"));

        // Base view: hud on, overlay off, frame on.
        assertEquals(1, p.regionsFor("").size());
        assertEquals("hud", p.regionsFor("").get(0).name);
        assertEquals(1, p.placedModelsFor("").size());

        // State view: overlay on, hud off, frame off.
        assertEquals(1, p.regionsFor("menu").size());
        assertEquals("overlay", p.regionsFor("menu").get(0).name);
        assertTrue(p.placedModelsFor("menu").isEmpty());

        // Unknown state falls back to the base view.
        assertEquals("hud", p.regionsFor("nope").get(0).name);
    }

    @Test
    public void stateRegionsDriveTileResolution() throws Exception {
        // The overlay region hides tile 0x33 only while the state is active.
        String json = "{\"name\":\"s\","
                + "\"regions\":["
                + "{\"name\":\"overlay\",\"enabled\":false,\"x\":0,\"y\":0,\"width\":20,\"h\":18,\"hidden\":[\"33\"]}],"
                + "\"states\":["
                + applyState("menu", "{\"tileAt\":{\"x\":0,\"y\":0,\"key\":\"20\"}}",
                "{\"enableRegions\":[\"overlay\"]}") + "]}";
        SceneProfile p = SceneProfile.fromJson(json);

        int[] menuFrame = scene(0x33);
        setTile(menuFrame, 0, 0, 0x20, 0);
        int[] plainFrame = scene(0x33);

        SceneModel model = new SceneModel();
        model.update(menuFrame, p, RomProfile.GENERIC);
        assertEquals("menu", model.activeStateName());
        assertTrue("state region must hide the tile", model.has(5, 5, SceneModel.FLAG_HIDDEN));

        // Same model, next frame without the anchor: no stale state presentation.
        model.update(plainFrame, p, RomProfile.GENERIC);
        assertEquals("", model.activeStateName());
        assertFalse("base profile must not hide the tile", model.has(5, 5, SceneModel.FLAG_HIDDEN));
    }

    @Test
    public void cameraOverridesInheritUnsetFields() throws Exception {
        SceneProfile p = SceneProfile.fromJson(applyProfile("["
                + applyState("menu", "{\"windowVisible\":false}",
                "{\"camera\":{\"pitch\":1.11}}") + "]"));
        SceneState.Apply apply = p.applyFor("menu");
        assertEquals(1.11f, apply.pitch, 1e-6f);
        assertTrue("unset camera fields must stay NaN so the base value shows through",
                Float.isNaN(apply.yaw));
        assertTrue(Float.isNaN(apply.scale));
    }

    @Test
    public void danglingRegionReferenceIsRejected() {
        assertThrows(Exception.class, () -> SceneProfile.fromJson(applyProfile("["
                + applyState("menu", "{\"windowVisible\":false}",
                "{\"disableRegions\":[\"no such region\"]}") + "]")));
        assertThrows(Exception.class, () -> SceneProfile.fromJson(applyProfile("["
                + applyState("menu", "{\"windowVisible\":false}",
                "{\"enableRegions\":[\"missing\"]}") + "]")));
    }

    @Test
    public void danglingPlacedModelReferenceIsRejected() {
        assertThrows(Exception.class, () -> SceneProfile.fromJson(applyProfile("["
                + applyState("menu", "{\"windowVisible\":false}",
                "{\"placedModels\":{\"no such model\":false}}") + "]")));
    }

    @Test
    public void applyBlocksSurviveRoundTrip() throws Exception {
        SceneProfile source = SceneProfile.fromJson(applyProfile("["
                + applyState("menu", "{\"windowVisible\":false}",
                "{\"enableRegions\":[\"overlay\"],\"placedModels\":{\"frame\":false},"
                        + "\"camera\":{\"pitch\":1.25,\"scale\":0.9}}") + "]"));
        SceneProfile result = SceneProfile.fromJson(source.toJson());

        assertEquals("overlay", result.regionsFor("menu").get(0).name);
        assertTrue(result.placedModelsFor("menu").isEmpty());
        assertEquals(1.25f, result.applyFor("menu").pitch, 1e-6f);
        assertEquals(0.9f, result.applyFor("menu").scale, 1e-6f);
        assertTrue(Float.isNaN(result.applyFor("menu").yaw));
    }
}
