package com.voxelboy;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves one frame of raw scene data into a single semantic description of the
 * screen, before any geometry is generated.
 *
 * <p>This exists because the same questions - is this tile flat? how tall is it?
 * is it hidden? - used to be answered in two places, {@link SceneDecision} and
 * inline in the renderer, with rules that had already drifted apart. The
 * renderer now reads this and interprets nothing itself.
 *
 * <p>Tiles are keyed by {@link TileKey}, not by the raw tilemap byte, so tiles
 * that merely share an id are kept distinct.
 *
 * <p>Instances are reused across frames; {@link #update} overwrites in place and
 * allocates nothing per frame.
 */
final class SceneModel {
    static final int TILES_WIDE = NativeEmulator.SCENE_TILES_WIDE;
    static final int TILES_HIGH = NativeEmulator.SCENE_TILES_HIGH;
    static final int TILE_COUNT = TILES_WIDE * TILES_HIGH;

    static final byte ROLE_UNKNOWN = 0;
    static final byte ROLE_FLOOR = 1;
    static final byte ROLE_WATER = 2;
    static final byte ROLE_UI = 3;
    static final byte ROLE_LOW = 4;
    static final byte ROLE_MID = 5;
    static final byte ROLE_HIGH = 6;
    static final byte ROLE_SOLID = 7;
    static final byte ROLE_HIDDEN = 8;

    static final int FLAG_FLAT = 1;
    static final int FLAG_HIDDEN = 1 << 1;
    static final int FLAG_PIXEL_DETAIL = 1 << 2;
    static final int FLAG_VOXEL_DETAIL = 1 << 3;
    static final int FLAG_VOXEL_SOLID = 1 << 4;
    /** Tile resolved from the window map rather than the background map. */
    static final int FLAG_WINDOW = 1 << 5;
    /** Tile belongs to a model whose neighbours should be merged into one block. */
    static final int FLAG_CONNECTED = 1 << 6;
    static final int FLAG_PIXEL_MODEL = 1 << 7;
    /** An authored profile rule decided this tile; no heuristic was applied. */
    static final int FLAG_AUTHORED = 1 << 8;

    /** Heights for the authored size classes. */
    static final float HEIGHT_LOW = 0.032f;
    static final float HEIGHT_MID = 0.062f;
    static final float HEIGHT_HIGH = 0.105f;
    static final float HEIGHT_SOLID = 0.125f;
    /** A tile within this of the profile's flat height counts as flat. */
    static final float FLAT_EPSILON = 0.003f;
    private static final float MAX_HEURISTIC_HEIGHT = 0.090f;
    /**
     * Discrete heights an unauthored tile can take. Tiles that belong to the
     * same surface land on the same plane instead of each getting a slightly
     * different height.
     */
    static final float[] RELIEF_LEVELS = {0.006f, 0.024f, 0.050f, 0.078f};

    // Heuristic heights must be stable over time or the scene visibly boils.
    // Two things used to make them flap frame to frame: a tile hovering either
    // side of the floor-frequency threshold, and neighbour contrast shifting as
    // nearby tiles animate.
    /** Occurrences needed to become floor. */
    private static final int FLOOR_ENTER = 28;
    /** Occurrences below which floor status is given up again. Hysteresis. */
    private static final int FLOOR_EXIT = 18;
    /** Per-frame approach rate toward a new height; ~10 frames, about 170ms. */
    private static final float HEIGHT_SMOOTHING = 0.25f;
    /** Height changes smaller than this are ignored rather than chased. */
    private static final float HEIGHT_DEAD_ZONE = 0.0015f;

    final int[] tileKey = new int[TILE_COUNT];
    final int[] rawTileId = new int[TILE_COUNT];
    final int[] attr = new int[TILE_COUNT];
    final int[] avgArgb = new int[TILE_COUNT];
    final int[] flags = new int[TILE_COUNT];
    final float[] height = new float[TILE_COUNT];
    final byte[] role = new byte[TILE_COUNT];
    final String[] modelName = new String[TILE_COUNT];
    final String[] regionName = new String[TILE_COUNT];
    final String[] pixelModelName = new String[TILE_COUNT];

    /** Occurrence count per tile key across the visible screen. */
    private final int[] histogram = new int[TileKey.KEY_SPACE];
    private final int[] touchedKeys = new int[TILE_COUNT];
    private int touchedCount;

    // Per-key history, carried across frames so a given tile keeps a settled
    // height instead of being recomputed from scratch every frame.
    private final float[] keyHeight = new float[TileKey.KEY_SPACE];
    private final boolean[] keyIsFloor = new boolean[TileKey.KEY_SPACE];
    private final boolean[] keyKnown = new boolean[TileKey.KEY_SPACE];
    private final int[] keyStamp = new int[TileKey.KEY_SPACE];
    private int frameStamp;

    private int commonFloorKey;
    private int flatCount;
    private int raisedCount;
    private int hiddenCount;
    private int windowTileCount;
    private int visibleSpriteCount;
    /** Name of the matched profile state for this frame; empty when none. */
    private String activeStateName = "";
    /** Regions in effect for the active state; precompiled, never built per frame. */
    private List<SceneProfile.Region> activeRegions = java.util.Collections.emptyList();

    int commonFloorKey() {
        return commonFloorKey;
    }

    /** The matched profile state for this frame, or the empty string. */
    String activeStateName() {
        return activeStateName;
    }

    /** Whether any resolved tile came from the window map this frame. */
    boolean windowVisible() {
        return windowTileCount > 0;
    }

    /** Sprites with any on-screen pixel this frame, by the renderer's rule. */
    int visibleSpriteCount() {
        return visibleSpriteCount;
    }

    int flatCount() {
        return flatCount;
    }

    int raisedCount() {
        return raisedCount;
    }

    int frequency(int key) {
        return key >= 0 && key < histogram.length ? histogram[key] : 0;
    }

    static int indexOf(int x, int y) {
        return y * TILES_WIDE + x;
    }

    boolean has(int x, int y, int flag) {
        return (flags[indexOf(x, y)] & flag) != 0;
    }

    float heightAt(int x, int y) {
        return height[indexOf(x, y)];
    }

    byte roleAt(int x, int y) {
        return role[indexOf(x, y)];
    }

    int keyAt(int x, int y) {
        return tileKey[indexOf(x, y)];
    }

    int colorAt(int x, int y) {
        return avgArgb[indexOf(x, y)];
    }

    String modelAt(int x, int y) {
        return modelName[indexOf(x, y)];
    }

    void update(int[] sceneData, SceneProfile profile, RomProfile romProfile) {
        SceneProfile sceneProfile = profile == null ? SceneProfile.NONE : profile;
        RomProfile rom = romProfile == null ? RomProfile.GENERIC : romProfile;

        frameStamp++;
        readTiles(sceneData);
        buildHistogram(sceneProfile);
        // The state is decided before tiles are resolved because it selects
        // which regions are in effect. Matching only reads what readTiles and
        // countVisibleSprites produced, never resolved roles or heights.
        countVisibleSprites(sceneData);
        resolveActiveState(sceneProfile);
        resolveTiles(sceneProfile, rom);
    }

    private void readTiles(int[] sceneData) {
        int base = NativeEmulator.SCENE_HEADER_INTS;
        int stride = NativeEmulator.SCENE_TILE_INTS;
        windowTileCount = 0;
        for (int i = 0; i < TILE_COUNT; i++) {
            int o = base + i * stride;
            rawTileId[i] = sceneData[o] & 0xFF;
            attr[i] = sceneData[o + 1];
            avgArgb[i] = sceneData[o + 4];
            int tileFlags = sceneData[o + 5];
            tileKey[i] = sceneData[o + 6];
            if ((tileFlags & NativeEmulator.TILE_FLAG_WINDOW) != 0) {
                flags[i] = FLAG_WINDOW;
                windowTileCount++;
            } else {
                flags[i] = 0;
            }
            modelName[i] = null;
            regionName[i] = null;
            pixelModelName[i] = null;
            role[i] = ROLE_UNKNOWN;
            height[i] = 0f;
        }
    }

    /**
     * Counts how often each tile key is on screen. Only keys actually seen are
     * cleared afterwards, so this stays cheap despite the wide key space.
     */
    private void buildHistogram(SceneProfile profile) {
        for (int i = 0; i < touchedCount; i++) {
            histogram[touchedKeys[i]] = 0;
        }
        touchedCount = 0;

        for (int i = 0; i < TILE_COUNT; i++) {
            int key = tileKey[i];
            if (key < 0 || key >= histogram.length) {
                continue;
            }
            int color = avgArgb[i];
            // Blank and fully transparent tiles are not evidence of a floor.
            if (alpha(color) == 0 || luma(color) <= 0.03f) {
                continue;
            }
            if (profile.hidden.contains(key)) {
                continue;
            }
            if (histogram[key] == 0) {
                touchedKeys[touchedCount++] = key;
            }
            histogram[key]++;
        }

        commonFloorKey = profile.floor.isEmpty() ? mostCommonKey() : firstOf(profile.floor);
    }

    private int mostCommonKey() {
        int best = 0;
        int bestCount = -1;
        for (int i = 0; i < touchedCount; i++) {
            int key = touchedKeys[i];
            if (histogram[key] > bestCount) {
                bestCount = histogram[key];
                best = key;
            }
        }
        return best;
    }

    private static int firstOf(Set<Integer> values) {
        int best = Integer.MAX_VALUE;
        for (Integer value : values) {
            if (value != null && value < best) {
                best = value;
            }
        }
        return best == Integer.MAX_VALUE ? 0 : best;
    }

    private void resolveTiles(SceneProfile profile, RomProfile rom) {
        flatCount = 0;
        raisedCount = 0;
        hiddenCount = 0;
        for (int y = 0; y < TILES_HIGH; y++) {
            for (int x = 0; x < TILES_WIDE; x++) {
                resolveTile(profile, rom, x, y);
            }
        }
    }

    private void resolveTile(SceneProfile profile, RomProfile rom, int x, int y) {
        int i = indexOf(x, y);
        int key = tileKey[i];
        SceneProfile.Region region = regionFor(x, y);
        regionName[i] = region == null ? "" : region.name;

        if (profile.hidden.contains(key) || (region != null && region.hidden.contains(key))) {
            flags[i] |= FLAG_HIDDEN | FLAG_AUTHORED;
            role[i] = ROLE_HIDDEN;
            height[i] = 0f;
            hiddenCount++;
            return;
        }

        String model = region == null ? null : region.modelTiles.get(key);
        if (model == null) {
            model = profile.modelTiles.get(key);
        }
        modelName[i] = model;
        if (model != null && profile.connectedModels.contains(model)) {
            flags[i] |= FLAG_CONNECTED;
        }

        if (region != null && region.voxelSolid.contains(key)) {
            flags[i] |= FLAG_VOXEL_SOLID;
        }
        if (region != null && region.voxelDetail.contains(key)) {
            flags[i] |= FLAG_VOXEL_DETAIL;
        } else if (profile.voxelDetail.contains(key)) {
            flags[i] |= FLAG_VOXEL_DETAIL;
        }

        SceneProfile.Region pixelRegion = pixelModelRegionFor(key, x, y);
        if (pixelRegion != null) {
            flags[i] |= FLAG_PIXEL_MODEL;
            pixelModelName[i] = pixelRegion.pixelModel;
        }

        resolveHeightAndRole(profile, rom, region, x, y, i, key);

        if (pixelDetailFor(profile, region, key, i)) {
            flags[i] |= FLAG_PIXEL_DETAIL;
        }

        if ((flags[i] & FLAG_FLAT) != 0) {
            flatCount++;
        } else {
            raisedCount++;
        }
    }

    private void resolveHeightAndRole(SceneProfile profile, RomProfile rom,
                                      SceneProfile.Region region, int x, int y, int i, int key) {
        Float regionHeight = region == null ? null : region.heightOverrides.get(key);
        if (regionHeight != null) {
            setAuthoredHeight(profile, i, regionHeight);
            return;
        }
        Float exactHeight = profile.heightOverrides.get(key);
        if (exactHeight != null) {
            setAuthoredHeight(profile, i, exactHeight);
            return;
        }
        if (profile.solid.contains(key)) {
            setAuthored(profile, i, ROLE_SOLID, HEIGHT_SOLID);
            return;
        }
        if (profile.floor.contains(key)) {
            setAuthored(profile, i, ROLE_FLOOR, profile.flatHeight);
            return;
        }
        if (profile.water.contains(key)) {
            setAuthored(profile, i, ROLE_WATER, profile.waterHeight);
            return;
        }
        if (profile.ui.contains(key)) {
            setAuthored(profile, i, ROLE_UI, profile.flatHeight);
            return;
        }
        if (profile.low.contains(key)) {
            setAuthored(profile, i, ROLE_LOW, HEIGHT_LOW);
            return;
        }
        if (profile.mid.contains(key)) {
            setAuthored(profile, i, ROLE_MID, HEIGHT_MID);
            return;
        }
        if (profile.high.contains(key)) {
            setAuthored(profile, i, ROLE_HIGH, HEIGHT_HIGH);
            return;
        }
        heuristicHeight(profile, rom, x, y, i, key);
    }

    private void setAuthoredHeight(SceneProfile profile, int i, float value) {
        byte resolved = value <= profile.waterHeight + FLAT_EPSILON ? ROLE_WATER
                : value <= profile.flatHeight + FLAT_EPSILON ? ROLE_FLOOR
                : value >= HEIGHT_SOLID ? ROLE_SOLID
                : value >= HEIGHT_HIGH ? ROLE_HIGH
                : value >= HEIGHT_MID ? ROLE_MID : ROLE_LOW;
        setAuthored(profile, i, resolved, value);
    }

    private void setAuthored(SceneProfile profile, int i, byte tileRole, float value) {
        role[i] = tileRole;
        height[i] = value;
        flags[i] |= FLAG_AUTHORED;
        if (value <= profile.flatHeight + FLAT_EPSILON) {
            flags[i] |= FLAG_FLAT;
        }
    }

    /**
     * Counts sprites with any on-screen pixel, using the same visibility rule
     * the renderer applies before drawing a sprite. The native layer stores
     * OAM coordinates already adjusted (y-16, x-8), so a hidden sprite sits at
     * y = -16.
     */
    private void countVisibleSprites(int[] sceneData) {
        int spriteStart = NativeEmulator.SCENE_HEADER_INTS
                + TILE_COUNT * NativeEmulator.SCENE_TILE_INTS;
        int count = 0;
        for (int i = 0; i < NativeEmulator.SCENE_SPRITE_COUNT; i++) {
            int o = spriteStart + i * NativeEmulator.SCENE_SPRITE_INTS;
            int y = sceneData[o];
            int x = sceneData[o + 1];
            if (x > -8 && y > -16
                    && x < NativeEmulator.FRAME_WIDTH && y < NativeEmulator.FRAME_HEIGHT) {
                count++;
            }
        }
        visibleSpriteCount = count;
    }

    /**
     * Picks the active named state for this frame.
     *
     * <p>Precedence: every state's rule is evaluated against this frame's
     * resolved data; the winner is the matching state with the highest
     * priority, and a priority tie goes to the state declared first in the
     * profile, so ambiguity is deterministic rather than an error.
     *
     * <p>Statelessness: recognition deliberately keeps no transition history -
     * no hysteresis, no previous-frame memory. The regression tooling restores
     * save states at arbitrary frames, and a decision that depended on the
     * frames that happened to come before would make the same restored frame
     * render two different ways.
     *
     * <p>Fallback: when nothing matches, the profile's defaultState applies if
     * it names a declared state; otherwise there is no active state, which is
     * exactly the behavior of a profile with no states at all.
     */
    private void resolveActiveState(SceneProfile profile) {
        SceneState best = null;
        for (int i = 0; i < profile.states.size(); i++) {
            SceneState state = profile.states.get(i);
            // '<=' keeps the earlier declaration on a priority tie.
            if (best != null && state.priority <= best.priority) {
                continue;
            }
            if (state.matches(this)) {
                best = state;
            }
        }
        if (best == null) {
            best = profile.defaultSceneState();
        }
        activeStateName = best == null ? "" : best.name;
        activeRegions = profile.regionsFor(activeStateName);
    }

    /** Regions in effect for this frame's active state, in precedence order. */
    List<SceneProfile.Region> activeRegions() {
        return activeRegions;
    }

    /**
     * Fallback for tiles no authored rule covers. Mixes tile frequency, contrast
     * against neighbours and inverse luma into a height.
     */
    private void heuristicHeight(SceneProfile profile, RomProfile rom, int x, int y, int i, int key) {
        boolean floor = floorStateFor(key);
        if (floor) {
            role[i] = ROLE_FLOOR;
            // A profile that classifies tiles and still says nothing about this
            // one means it is not scenery, so it keeps its relief. The test is
            // whether the profile describes anything at all, not merely whether
            // a profile object exists - an empty one the editor created is not
            // an author's decision about the scene.
            if (!profile.describesScene()) {
                flags[i] |= FLAG_FLAT;
            }
        } else {
            role[i] = ROLE_UNKNOWN;
        }

        // Settle once per key per frame. Tiles sharing a key then share a height,
        // and a key seen twenty times is not smoothed twenty times as fast.
        if (keyStamp[key] != frameStamp) {
            keyStamp[key] = frameStamp;
            float target = rawHeuristicHeight(rom, x, y, i, key, floor);
            if (!keyKnown[key]) {
                keyKnown[key] = true;
                keyHeight[key] = target;
            } else if (Math.abs(target - keyHeight[key]) > HEIGHT_DEAD_ZONE) {
                keyHeight[key] += (target - keyHeight[key]) * HEIGHT_SMOOTHING;
            }
        }
        height[i] = keyHeight[key];
    }

    /**
     * Scores how much relief a tile should have, then snaps it to a discrete
     * level.
     *
     * <p>The score used to be the height directly, which made every tile land at
     * its own slightly different value. On a detailed screen that reads as noise
     * rather than structure: neighbouring tiles of one wall each sit at a
     * different height, so nothing looks like a surface. Snapping to a few levels
     * makes tiles that belong together share a plane.
     */
    private float rawHeuristicHeight(RomProfile rom, int x, int y, int i, int key, boolean floor) {
        int color = avgArgb[i];
        float score = floor ? 0f : 0.45f;
        score += neighborContrast(x, y, color) * 0.90f;
        score += Math.max(0f, 0.62f - luma(color)) * 0.50f;
        if ((attr[i] & 0x80) != 0) {
            score += 0.20f;
        }
        if (rom.name.contains("Top-down") && !floor && histogram[key] <= 8) {
            score += 0.30f;
        }
        score += rom.depthBias * 0.80f;
        return RELIEF_LEVELS[reliefLevelFor(score)];
    }

    static int reliefLevelFor(float score) {
        if (score <= 0.30f) {
            return 0;
        }
        if (score <= 0.70f) {
            return 1;
        }
        if (score <= 1.10f) {
            return 2;
        }
        return 3;
    }

    /**
     * Floor status with hysteresis. A tile sitting either side of a single
     * threshold would otherwise change role, and therefore height, every frame.
     */
    private boolean floorStateFor(int key) {
        if (key == commonFloorKey) {
            keyIsFloor[key] = true;
            return true;
        }
        int freq = histogram[key];
        boolean floor = keyIsFloor[key] ? freq >= FLOOR_EXIT : freq >= FLOOR_ENTER;
        keyIsFloor[key] = floor;
        return floor;
    }

    /**
     * Drops accumulated per-key history. Call when the ROM changes; carrying a
     * previous game's settled heights into a new one would be wrong.
     */
    void resetHistory() {
        Arrays.fill(keyKnown, false);
        Arrays.fill(keyIsFloor, false);
        Arrays.fill(keyHeight, 0f);
        Arrays.fill(keyStamp, 0);
        frameStamp = 0;
    }

    private boolean pixelDetailFor(SceneProfile profile, SceneProfile.Region region, int key, int i) {
        if (region != null && (region.pixelDetailAll || region.pixelDetail.contains(key))) {
            return true;
        }
        if (!profile.pixelDetail.isEmpty()) {
            return profile.pixelDetail.contains(key);
        }
        return (flags[i] & FLAG_FLAT) != 0 || profile.high.contains(key) || profile.ui.contains(key);
    }

    private SceneProfile.Region regionFor(int x, int y) {
        for (int i = 0; i < activeRegions.size(); i++) {
            SceneProfile.Region region = activeRegions.get(i);
            if (region.contains(x, y)) {
                return region;
            }
        }
        return null;
    }

    private SceneProfile.Region pixelModelRegionFor(int key, int x, int y) {
        for (int i = 0; i < activeRegions.size(); i++) {
            SceneProfile.Region region = activeRegions.get(i);
            if (!region.contains(x, y) || region.pixelModel == null || region.pixelModel.isEmpty()) {
                continue;
            }
            if (region.pixelDetail.contains(key)) {
                return region;
            }
        }
        return null;
    }

    private float neighborContrast(int x, int y, int color) {
        float here = luma(color);
        float total = 0f;
        int count = 0;
        if (x > 0) {
            total += Math.abs(here - luma(avgArgb[indexOf(x - 1, y)]));
            count++;
        }
        if (x < TILES_WIDE - 1) {
            total += Math.abs(here - luma(avgArgb[indexOf(x + 1, y)]));
            count++;
        }
        if (y > 0) {
            total += Math.abs(here - luma(avgArgb[indexOf(x, y - 1)]));
            count++;
        }
        if (y < TILES_HIGH - 1) {
            total += Math.abs(here - luma(avgArgb[indexOf(x, y + 1)]));
            count++;
        }
        return count == 0 ? 0f : total / count;
    }

    static float luma(int argb) {
        float r = ((argb >> 16) & 0xFF) / 255f;
        float g = ((argb >> 8) & 0xFF) / 255f;
        float b = (argb & 0xFF) / 255f;
        return 0.299f * r + 0.587f * g + 0.114f * b;
    }

    static int alpha(int argb) {
        return (argb >>> 24) & 0xFF;
    }

    String summary() {
        return "state " + (activeStateName.isEmpty() ? "-" : activeStateName)
                + ", flat " + flatCount + ", raised " + raisedCount + ", hidden " + hiddenCount
                + ", floor " + TileKey.describe(commonFloorKey);
    }

    /** Test seam: resets derived state so a fresh frame can be resolved. */
    void reset() {
        for (int i = 0; i < touchedCount; i++) {
            histogram[touchedKeys[i]] = 0;
        }
        touchedCount = 0;
        Arrays.fill(flags, 0);
        Arrays.fill(height, 0f);
        Arrays.fill(role, ROLE_UNKNOWN);
        activeStateName = "";
        activeRegions = java.util.Collections.emptyList();
        windowTileCount = 0;
        visibleSpriteCount = 0;
    }
}
