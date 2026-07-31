package com.voxelboy;

import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

final class VoxelBoyRenderer implements GLSurfaceView.Renderer {
    private static final String TAG = "VoxelBoyRenderer";
    private static final int TILE_W = NativeEmulator.SCENE_TILES_WIDE;
    private static final int TILE_H = NativeEmulator.SCENE_TILES_HIGH;
    private static final int FLOATS_PER_VERTEX = 10;
    private static final int PIXEL_SAMPLE = 1;
    private static final int FRAME_TOP_VERTICES = (NativeEmulator.FRAME_WIDTH / PIXEL_SAMPLE)
            * (NativeEmulator.FRAME_HEIGHT / PIXEL_SAMPLE) * 6;
    // Sprite pixels are boxes, not quads. Per 8x16 sprite the bound is 128 top
    // quads plus at most 280 side quads (the opaque/clear edges in the grid),
    // which is 2448 vertices; 20 per pixel gives 2560 with a little margin.
    // addVertex drops anything past this rather than overflowing.
    private static final int MAX_VERTICES = FRAME_TOP_VERTICES
            + TILE_W * TILE_H * 18
            + NativeEmulator.SCENE_SPRITE_COUNT * 128 * 20;
    private static final int MAX_FLOATS = MAX_VERTICES * FLOATS_PER_VERTEX;
    private static final int PASS_FLOOR = 0;
    private static final int PASS_GEOMETRY = 1;
    private static final int PASS_INK = 2;
    private static final int PASS_SPRITES = 3;
    private static final int PASS_FOREGROUND = 4;
    private static final int PASS_COUNT = 5;
    private static final float VIEW_ROTATION_Z_SCALE = 18f;
    private static final float VIEW_ROTATION_Z_CENTER = 0.055f;
    private static final float WORLD_Z_SCALE = 18f;
    private static final float CAMERA_PITCH_BASE = 1.38f;
    private static final float CAMERA_PITCH_SCALE = 0.55f;
    private static final Integer[] TILE_BOXES = new Integer[256];

    static {
        for (int i = 0; i < TILE_BOXES.length; i++) {
            TILE_BOXES[i] = i;
        }
    }

    private final EmulationRuntime runtime;
    private final int[] framePixels = new int[NativeEmulator.FRAME_WIDTH * NativeEmulator.FRAME_HEIGHT];
    private final int[] sceneData = new int[NativeEmulator.SCENE_INT_COUNT];
    private final SceneModel model = new SceneModel();
    private final int[] verticesByTile = new int[256];

    // Frame-to-frame sprite identity, so depth stays put while OAM is re-sorted.
    private static final int SPRITE_MATCH_DISTANCE = 24;
    private static final float SPRITE_SLOT_SEPARATION = 0.0006f;
    private final int[] prevSpriteTile = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final int[] prevSpriteX = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final int[] prevSpriteY = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final int[] prevSpriteSlot = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final int[] currSpriteTile = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final int[] currSpriteX = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final int[] currSpriteY = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final int[] currSpriteSlot = new int[NativeEmulator.SCENE_SPRITE_COUNT];
    private final boolean[] spriteSlotUsed = new boolean[NativeEmulator.SCENE_SPRITE_COUNT];
    private int prevSpriteCount;
    private int spriteCursor;
    private final float[][] passVertices = new float[PASS_COUNT][MAX_FLOATS];
    private final int[] passVertexCounts = new int[PASS_COUNT];
    /** Authored geometry that only the profile, state, pan and viewport affect. */
    private final StaticGeometryCache staticGeometry =
            new StaticGeometryCache(PASS_COUNT, FLOATS_PER_VERTEX);
    /** While true, {@link #addVertex} writes into the static cache. */
    private boolean emittingStatic;
    /** Bumped whenever the profile object or its fields may have changed. */
    private int profileGeneration;
    private int viewportWidth;
    private int viewportHeight;
    // Render-thread frame timing. dumpsys gfxinfo reports the View system, which
    // says nothing about a GLSurfaceView drawing on its own thread, so the only
    // way to know what the renderer actually costs is to measure it here.
    private long frameWindowStartNanos;
    private int frameWindowCount;
    private long frameWorstNanos;
    private volatile float renderFps;
    private volatile float renderWorstMs;
    /** Vertex offset and count of each pass inside the static VBO. */
    private final int[] staticPassFirst = new int[PASS_COUNT];
    private final int[] staticPassCount = new int[PASS_COUNT];
    private boolean staticUploadPending;
    private final FloatBuffer vertexBuffer = ByteBuffer
            .allocateDirect(MAX_FLOATS * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer();

    private int program;
    private int vao;
    private int vbo;
    private int staticVao;
    private int staticVbo;
    private String vertexShaderSource;
    private String fragmentShaderSource;
    private int aPosition;
    private int aColor;
    private int aNormal;
    private int uMvp;
    private int uModel;
    private int vertexCount;
    private int currentPass = PASS_GEOMETRY;
    private int flatSurfaceCount;
    private int raisedTileCount;
    private int spriteCount;
    private volatile float viewOffsetX;
    private volatile float viewOffsetY;
    private volatile float targetViewYaw;
    private volatile float targetViewPitch;
    private float viewYaw;
    private float viewPitch;
    private volatile RomProfile profile = RomProfile.GENERIC;
    private volatile SceneProfile sceneProfile = SceneProfile.NONE;
    /** Presentation overrides of the frame's active state; null when none. */
    private SceneState.Apply activeApply;
    private final float[] projectionMatrix = new float[16];
    private final float[] viewMatrix = new float[16];
    private final float[] modelMatrix = new float[16];
    private final float[] tempMatrix = new float[16];
    private final float[] mvpMatrix = new float[16];

    VoxelBoyRenderer(EmulationRuntime runtime) {
        this.runtime = runtime;
    }

    /** Shader sources are read from assets by the activity; the GL thread has no Context. */
    void setShaderSources(String vertex, String fragment) {
        this.vertexShaderSource = vertex;
        this.fragmentShaderSource = fragment;
    }

    void setProfile(RomProfile profile) {
        this.profile = profile == null ? RomProfile.GENERIC : profile;
    }

    void setSceneProfile(SceneProfile sceneProfile) {
        this.sceneProfile = sceneProfile == null ? SceneProfile.NONE : sceneProfile;
        // Settled per-tile heights belong to the previous game.
        model.resetHistory();
        // Every camera edit in the UI mutates the profile in place and then calls
        // this, so bumping here covers both swapping profiles and retuning one.
        profileGeneration++;
        staticGeometry.invalidate();
    }

    void setViewTransform(float offsetX, float offsetY, float yaw, float pitch) {
        viewOffsetX = clampValue(offsetX, -0.32f, 0.32f);
        viewOffsetY = clampValue(offsetY, -0.32f, 0.32f);
        targetViewYaw = clampValue(yaw, -0.450f, 0.450f);
        targetViewPitch = clampValue(pitch, -0.360f, 0.360f);
        viewYaw = targetViewYaw;
        viewPitch = targetViewPitch;
    }

    void resetViewTransform() {
        viewOffsetX = 0f;
        viewOffsetY = 0f;
        targetViewYaw = 0f;
        targetViewPitch = 0f;
        viewYaw = 0f;
        viewPitch = 0f;
    }

    void copySceneData(int[] out) {
        if (out == null || out.length < sceneData.length) {
            return;
        }
        synchronized (sceneData) {
            System.arraycopy(sceneData, 0, out, 0, sceneData.length);
        }
    }

    String debugSummary() {
        // An empty profile still renders from the heuristics, so name it that
        // way rather than by the profile object that happens to exist.
        String source = sceneProfile.describesScene() ? sceneProfile.name : "heuristic";
        return source + ", " + model.summary()
                + ", flat " + flatSurfaceCount
                + ", raised " + raisedTileCount
                + ", sprites " + spriteCount
                + ", models " + sceneProfile.tileModels.size()
                + "/" + sceneProfile.placedModels.size()
                + ", vertices " + vertexCount
                + " +" + staticGeometry.totalVertices() + " static"
                + " (rebuilds " + staticGeometry.rebuildCount() + ")"
                + String.format(Locale.US, ", render %.1f fps worst %.1f ms",
                        renderFps, renderWorstMs);
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0.018f, 0.022f, 0.030f, 1f);
        GLES20.glClearDepthf(1f);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthFunc(GLES20.GL_LEQUAL);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        program = createProgram(vertexShaderSource, fragmentShaderSource);
        aPosition = GLES20.glGetAttribLocation(program, "aPosition");
        aColor = GLES20.glGetAttribLocation(program, "aColor");
        aNormal = GLES20.glGetAttribLocation(program, "aNormal");
        uMvp = GLES20.glGetUniformLocation(program, "uMvp");
        uModel = GLES20.glGetUniformLocation(program, "uModel");
        createVertexBuffer();
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
        float aspect = height == 0 ? 1f : width / (float) height;
        Matrix.perspectiveM(projectionMatrix, 0, 56.0f, aspect, 4.0f, 90.0f);
        viewportWidth = width;
        viewportHeight = height;
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        long frameStart = System.nanoTime();
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        updateViewRotation();
        if (!runtime.isRomLoaded() || !runtime.copySnapshot(framePixels, sceneData)) {
            buildBootScene();
        } else {
            synchronized (sceneData) {
                buildTileScene();
            }
        }
        drawVertices();
        recordFrameTime(frameStart);
    }

    /**
     * Averages over a one-second window and keeps the worst single frame in it.
     * The worst frame is the interesting number: a mean of 60fps hides a stall
     * that reads as a visible hitch.
     */
    private void recordFrameTime(long frameStart) {
        long now = System.nanoTime();
        long elapsed = now - frameStart;
        if (elapsed > frameWorstNanos) {
            frameWorstNanos = elapsed;
        }
        frameWindowCount++;
        if (frameWindowStartNanos == 0L) {
            frameWindowStartNanos = frameStart;
            return;
        }
        long windowNanos = now - frameWindowStartNanos;
        if (windowNanos >= 1_000_000_000L) {
            renderFps = frameWindowCount * 1_000_000_000f / windowNanos;
            renderWorstMs = frameWorstNanos / 1_000_000f;
            frameWindowStartNanos = now;
            frameWindowCount = 0;
            frameWorstNanos = 0L;
        }
    }

    private void updateViewRotation() {
        viewYaw += (targetViewYaw - viewYaw) * 0.28f;
        viewPitch += (targetViewPitch - viewPitch) * 0.28f;
        if (Math.abs(targetViewYaw - viewYaw) < 0.0005f) {
            viewYaw = targetViewYaw;
        }
        if (Math.abs(targetViewPitch - viewPitch) < 0.0005f) {
            viewPitch = targetViewPitch;
        }
    }

    private void buildTileScene() {
        vertexCount = 0;
        Arrays.fill(passVertexCounts, 0);
        flatSurfaceCount = 0;
        raisedTileCount = 0;
        spriteCount = 0;
        Arrays.fill(verticesByTile, 0);
        int tileStart = NativeEmulator.SCENE_HEADER_INTS;
        // One resolution pass for the whole frame; nothing below reinterprets.
        model.update(sceneData, sceneProfile, profile);
        activeApply = sceneProfile.applyFor(model.activeStateName());

        // Placed models are authored scenery, identical until the profile, the
        // active state, the pan or the viewport changes. Building them here keeps
        // them ahead of the dynamic geometry of the same pass, which is the order
        // they were emitted in before they were cached.
        ensureStaticGeometry(tileStart);

        currentPass = PASS_FLOOR;
        addFlatSurfaces(tileStart);
        currentPass = PASS_GEOMETRY;
        addConnectedBlockMeshes(tileStart);

        for (int y = 0; y < TILE_H; y++) {
            for (int x = TILE_W - 1; x >= 0; x--) {
                int index = tileStart + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS;
                int tileId = sceneData[index] & 0xFF;
                int attr = sceneData[index + 1];
                int color = sceneData[index + 4];
                if (isHidden(tileId, x, y)) {
                    continue;
                }
                if (shouldDrawConnectedBlock(tileId, x, y)) {
                    continue;
                }
                if (shouldDrawPixelModel(tileId, x, y)) {
                    continue;
                }
                SceneProfile.TileModel tileModel = tileModelFor(tileId, x, y);
                if (tileModel != null) {
                    float height = heightForTile(x, y, tileId, attr, color);
                    addTileModel(tileStart, tileModel, x, y, height, color);
                    raisedTileCount++;
                    verticesByTile[tileId] += tileModel.parts.size() * 18;
                    continue;
                }
                if (isFlatTile(tileId, x, y)) {
                    continue;
                }
                if (shouldDrawSolidVoxelTile(tileId, x, y)) {
                    float height = heightForTile(x, y, tileId, attr, color);
                    addModeledSolidTile(x, y, height, color);
                    raisedTileCount++;
                    verticesByTile[tileId] += 60;
                    continue;
                }
                if (shouldDrawVoxelDetail(tileId, x, y)) {
                    raisedTileCount++;
                    continue;
                }
                float height = heightForTile(x, y, tileId, attr, color);
                addBlock(x, y, height, color, false);
                raisedTileCount++;
                verticesByTile[tileId] += 18;
            }
        }
        currentPass = PASS_GEOMETRY;
        addPixelModelDetails(tileStart);
        currentPass = PASS_INK;
        addDetailedTopSurfaces(tileStart);
        currentPass = PASS_GEOMETRY;
        addVoxelDetail(tileStart);
        currentPass = PASS_SPRITES;
        addSprites();
        currentPass = PASS_GEOMETRY;
    }

    /**
     * Rebuilds the cached authored geometry when, and only when, one of its real
     * inputs has changed. Both placed-model layers are emitted here; the per-pass
     * split keeps the background layer in PASS_GEOMETRY and the foreground layer
     * in PASS_FOREGROUND, so draw order is unchanged.
     *
     * <p>A profile whose placed models cull against neighbouring tiles would read
     * the emulated frame and so cannot be cached; such a profile is emitted every
     * frame instead, exactly as before.
     */
    private void ensureStaticGeometry(int tileStart) {
        String state = model.activeStateName();
        if (placedModelsReadFrameData()) {
            staticGeometry.invalidate();
            currentPass = PASS_GEOMETRY;
            addPlacedModels(tileStart, false);
            currentPass = PASS_FOREGROUND;
            addPlacedModels(tileStart, true);
            currentPass = PASS_GEOMETRY;
            return;
        }
        if (staticGeometry.matches(profileGeneration, state,
                viewportWidth, viewportHeight, viewOffsetX, viewOffsetY)) {
            return;
        }
        staticGeometry.beginRebuild(profileGeneration, state,
                viewportWidth, viewportHeight, viewOffsetX, viewOffsetY);
        emittingStatic = true;
        currentPass = PASS_GEOMETRY;
        addPlacedModels(tileStart, false);
        currentPass = PASS_FOREGROUND;
        addPlacedModels(tileStart, true);
        currentPass = PASS_GEOMETRY;
        emittingStatic = false;
        staticGeometry.endRebuild();
        // Overflow means the cache could not hold the scenery. Fall back to
        // emitting it dynamically this frame rather than losing geometry.
        if (staticGeometry.hasOverflowed()) {
            currentPass = PASS_GEOMETRY;
            addPlacedModels(tileStart, false);
            currentPass = PASS_FOREGROUND;
            addPlacedModels(tileStart, true);
            currentPass = PASS_GEOMETRY;
            return;
        }
        staticUploadPending = true;
    }

    /**
     * True when any enabled placed model's parts depend on neighbouring tiles.
     * Only {@code cullSameModelSides} qualifies: it is honoured for placed models
     * and reads the tilemap, whereas {@code openSide} is consulted only on the
     * tile-culling path that placed models do not take.
     */
    private boolean placedModelsReadFrameData() {
        java.util.List<SceneProfile.PlacedModel> placedModels =
                sceneProfile.placedModelsFor(model.activeStateName());
        for (int i = 0; i < placedModels.size(); i++) {
            SceneProfile.TileModel tileModel =
                    sceneProfile.tileModels.get(placedModels.get(i).model);
            if (tileModel == null) {
                continue;
            }
            for (int j = 0; j < tileModel.parts.size(); j++) {
                if (tileModel.parts.get(j).cullSameModelSides) {
                    return true;
                }
            }
        }
        return false;
    }

    private void addFlatSurfaces(int tileStart) {
        for (int y = 0; y < TILE_H; y++) {
            int x = 0;
            while (x < TILE_W) {
                int index = tileStart + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS;
                int tileId = sceneData[index] & 0xFF;
                if (!isFlatTile(tileId, x, y)) {
                    x++;
                    continue;
                }
                int start = x;
                float height = flatHeightForTile(tileId, x, y);
                int r = 0;
                int g = 0;
                int b = 0;
                int count = 0;
                while (x < TILE_W) {
                    int nextIndex = tileStart + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS;
                    int nextTile = sceneData[nextIndex] & 0xFF;
                    if (!isFlatTile(nextTile, x, y) || Math.abs(flatHeightForTile(nextTile, x, y) - height) > 0.002f) {
                        break;
                    }
                    int color = sceneData[nextIndex + 4];
                    r += (color >> 16) & 0xFF;
                    g += (color >> 8) & 0xFF;
                    b += color & 0xFF;
                    count++;
                    x++;
                }
                if (count > 0) {
                    int color = 0xFF000000 | ((r / count) << 16) | ((g / count) << 8) | (b / count);
                    float shade = setContains(sceneProfile.water, tileId) ? 0.92f
                            : setContains(sceneProfile.floor, tileId) ? 0.86f : 1.02f;
                    addTopSurface(start, y, x - start, 1f, height, color, shade);
                    addFlatEdgeWalls(tileStart, start, y, x - start, height, color);
                    flatSurfaceCount++;
                }
            }
        }
    }

    private void addFlatEdgeWalls(int tileStart, int startX, int y, int width, float zTop, int argb) {
        float edgeDepth = Math.max(0f, sceneProfile.flatHeight - zTop + 0.050f);
        if (edgeDepth <= 0.012f) {
            return;
        }
        float zBase = zTop - edgeDepth;
        int endX = startX + width - 1;
        boolean leftOpen = !sameFlatSurface(tileStart, startX - 1, y, zTop);
        boolean rightOpen = !sameFlatSurface(tileStart, endX + 1, y, zTop);
        boolean topOpen = false;
        boolean bottomOpen = false;
        for (int x = startX; x <= endX; x++) {
            topOpen |= !sameFlatSurface(tileStart, x, y - 1, zTop);
            bottomOpen |= !sameFlatSurface(tileStart, x, y + 1, zTop);
        }
        float x0 = startX;
        float x1 = startX + width;
        float y0 = y;
        float y1 = y + 1f;
        if (bottomOpen) {
            addQuadProjected(x0, y1, zTop, x1, y1, zTop, x1, y1, zBase, x0, y1, zBase,
                    argb, 0.34f);
        }
        if (rightOpen) {
            addQuadProjected(x1, y0, zTop, x1, y0, zBase, x1, y1, zBase, x1, y1, zTop,
                    argb, 0.50f);
        }
        if (topOpen) {
            addQuadProjected(x0, y0, zTop, x1, y0, zTop, x1, y0, zBase, x0, y0, zBase,
                    argb, 0.44f);
        }
        if (leftOpen) {
            addQuadProjected(x0, y0, zTop, x0, y1, zTop, x0, y1, zBase, x0, y0, zBase,
                    argb, 0.40f);
        }
    }

    private boolean sameFlatSurface(int tileStart, int x, int y, float z) {
        if (x < 0 || y < 0 || x >= TILE_W || y >= TILE_H) {
            return false;
        }
        int index = tileStart + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS;
        int tileId = sceneData[index] & 0xFF;
        return isFlatTile(tileId, x, y) && Math.abs(flatHeightForTile(tileId, x, y) - z) <= 0.002f;
    }

    private void addSprites() {
        int spriteStart = NativeEmulator.SCENE_HEADER_INTS
                + TILE_W * TILE_H * NativeEmulator.SCENE_TILE_INTS;
        int lcdc = sceneData[2];
        boolean sprite16 = (lcdc & 0x04) != 0;
        int spriteHeight = sprite16 ? 16 : 8;

        beginSpriteTracking();
        for (int i = 0; i < NativeEmulator.SCENE_SPRITE_COUNT; i++) {
            int offset = spriteStart + i * NativeEmulator.SCENE_SPRITE_INTS;
            int y = sceneData[offset];
            int x = sceneData[offset + 1];
            if (x <= -8 || y <= -16 || x >= NativeEmulator.FRAME_WIDTH || y >= NativeEmulator.FRAME_HEIGHT) {
                continue;
            }
            int tile = sceneData[offset + 2];
            // Games re-sort OAM constantly, so depth keyed on the OAM slot would
            // make a character jitter in Z. Track the entity across frames and
            // key depth on that instead.
            int slot = spriteSlotFor(tile, x, y);

            float gx = x / 8f;
            float gy = y / 8f;
            float zBase = 0.035f;
            float zTop = zBase + sceneProfile.spriteHeight + profile.spriteLift * 0.08f
                    + slot * SPRITE_SLOT_SEPARATION;
            float size = 1f / 8f;

            for (int py = 0; py < spriteHeight; py++) {
                for (int px = 0; px < 8; px++) {
                    int color = sceneData[offset + 4 + py * 8 + px];
                    if (color == 0) { // transparent
                        continue;
                    }
                    // Side faces only where the sprite actually ends. Emitting
                    // them between adjacent opaque pixels would be invisible
                    // geometry that z-fights with its neighbour.
                    boolean back = isSpritePixelClear(offset, px, py - 1, spriteHeight);
                    boolean front = isSpritePixelClear(offset, px, py + 1, spriteHeight);
                    boolean left = isSpritePixelClear(offset, px - 1, py, spriteHeight);
                    boolean right = isSpritePixelClear(offset, px + 1, py, spriteHeight);
                    addBoxGeometry(gx + px / 8f, gy + py / 8f, size, size, zBase, zTop, color,
                            1.20f,
                            front ? 0.60f : 0f,
                            right ? 0.78f : 0f,
                            back ? 0.52f : 0f,
                            left ? 0.66f : 0f);
                }
            }
            spriteCount++;
        }
        endSpriteTracking();
    }

    private boolean isSpritePixelClear(int offset, int px, int py, int spriteHeight) {
        if (px < 0 || px > 7 || py < 0 || py >= spriteHeight) {
            return true;
        }
        return sceneData[offset + 4 + py * 8 + px] == 0;
    }

    private void beginSpriteTracking() {
        Arrays.fill(spriteSlotUsed, false);
        spriteCursor = 0;
    }

    /**
     * Assigns a stable slot to a logical sprite. A sprite is considered the same
     * entity as one from the previous frame when it uses the same tile and has
     * not moved far.
     */
    private int spriteSlotFor(int tile, int x, int y) {
        int best = -1;
        int bestDistance = SPRITE_MATCH_DISTANCE + 1;
        for (int i = 0; i < prevSpriteCount; i++) {
            if (prevSpriteTile[i] != tile || spriteSlotUsed[prevSpriteSlot[i]]) {
                continue;
            }
            int distance = Math.abs(prevSpriteX[i] - x) + Math.abs(prevSpriteY[i] - y);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = prevSpriteSlot[i];
            }
        }
        if (best < 0) {
            for (int slot = 0; slot < spriteSlotUsed.length; slot++) {
                if (!spriteSlotUsed[slot]) {
                    best = slot;
                    break;
                }
            }
        }
        if (best < 0) {
            best = 0;
        }
        spriteSlotUsed[best] = true;
        if (spriteCursor < currSpriteTile.length) {
            currSpriteTile[spriteCursor] = tile;
            currSpriteX[spriteCursor] = x;
            currSpriteY[spriteCursor] = y;
            currSpriteSlot[spriteCursor] = best;
            spriteCursor++;
        }
        return best;
    }

    private void endSpriteTracking() {
        System.arraycopy(currSpriteTile, 0, prevSpriteTile, 0, spriteCursor);
        System.arraycopy(currSpriteX, 0, prevSpriteX, 0, spriteCursor);
        System.arraycopy(currSpriteY, 0, prevSpriteY, 0, spriteCursor);
        System.arraycopy(currSpriteSlot, 0, prevSpriteSlot, 0, spriteCursor);
        prevSpriteCount = spriteCursor;
    }

    /**
     * Per-pixel detail, emitted as horizontal runs rather than one quad per
     * pixel.
     *
     * <p>A screen that is entirely pixel detail - any menu using
     * {@code pixelDetailAll} - is 160x144 pixels, and a quad each meant 23,040
     * quads and 138,240 vertices. Measured on a Pixel 8a that was 39 fps with a
     * 54ms worst frame, against 59.6 fps for gameplay. Adjacent pixels of one
     * colour at one height cover the same area as a single wider quad, and
     * pixel art is mostly such runs.
     */
    private void addDetailedTopSurfaces(int tileStart) {
        float size = PIXEL_SAMPLE / 8f;
        for (int py = 0; py < NativeEmulator.FRAME_HEIGHT; py += PIXEL_SAMPLE) {
            int px = 0;
            while (px < NativeEmulator.FRAME_WIDTH) {
                float z = detailZAt(tileStart, px, py);
                int color = Float.isNaN(z) ? 0 : framePixels[py * NativeEmulator.FRAME_WIDTH + px];
                if (Float.isNaN(z) || alpha(color) == 0) {
                    px += PIXEL_SAMPLE;
                    continue;
                }
                // Extend while the neighbour would draw the same colour at the
                // same height; a run may cross tiles when their heights agree.
                int runEnd = px + PIXEL_SAMPLE;
                while (runEnd < NativeEmulator.FRAME_WIDTH) {
                    float nextZ = detailZAt(tileStart, runEnd, py);
                    if (Float.isNaN(nextZ) || nextZ != z
                            || framePixels[py * NativeEmulator.FRAME_WIDTH + runEnd] != color) {
                        break;
                    }
                    runEnd += PIXEL_SAMPLE;
                }
                addTopSurface(px / 8f, py / 8f, (runEnd - px) / 8f, size, z, color, 1.10f);
                px = runEnd;
            }
        }
    }

    /** Height for a detail pixel, or NaN when that pixel draws no detail. */
    private float detailZAt(int tileStart, int px, int py) {
        int tileX = px / 8;
        int tileY = py / 8;
        int index = tileStart + (tileY * TILE_W + tileX) * NativeEmulator.SCENE_TILE_INTS;
        int tileId = sceneData[index] & 0xFF;
        if (isHidden(tileId, tileX, tileY) || shouldDrawVoxelDetail(tileId, tileX, tileY)
                || shouldDrawPixelModel(tileId, tileX, tileY)
                || !shouldDrawPixelDetail(tileId, tileX, tileY)) {
            return Float.NaN;
        }
        return isFlatTile(tileId, tileX, tileY)
                ? flatHeightForTile(tileId, tileX, tileY) + 0.030f
                : heightForTile(tileX, tileY, tileId, sceneData[index + 1],
                        sceneData[index + 4]) + 0.030f;
    }

    private void addPixelModelDetails(int tileStart) {
        Set<SceneProfile.Region> processed = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int tileY = 0; tileY < TILE_H; tileY++) {
            for (int tileX = 0; tileX < TILE_W; tileX++) {
                int index = tileStart + (tileY * TILE_W + tileX) * NativeEmulator.SCENE_TILE_INTS;
                int tileId = sceneData[index] & 0xFF;
                SceneProfile.Region region = pixelModelRegionFor(tileId, tileX, tileY);
                if (isHidden(tileId, tileX, tileY) || region == null
                        || region.pixelModel == null || region.pixelModel.isEmpty()) {
                    continue;
                }
                if (processed.add(region)) {
                    addPixelModelRegion(tileStart, region);
                }
            }
        }
    }

    private void addPixelModelRegion(int tileStart, SceneProfile.Region region) {
        int pixelX0 = Math.max(0, region.x1 * 8);
        int pixelY0 = Math.max(0, region.y1 * 8);
        int pixelX1 = Math.min(NativeEmulator.FRAME_WIDTH - 1, (region.x2 + 1) * 8 - 1);
        int pixelY1 = Math.min(NativeEmulator.FRAME_HEIGHT - 1, (region.y2 + 1) * 8 - 1);
        int width = pixelX1 - pixelX0 + 1;
        int height = pixelY1 - pixelY0 + 1;
        if (width <= 0 || height <= 0) {
            return;
        }

        boolean[][] selected = new boolean[height][width];
        boolean[][] used = new boolean[height][width];
        int selectedCount = 0;
        for (int py = 0; py < height; py++) {
            int screenY = pixelY0 + py;
            int tileY = screenY / 8;
            for (int px = 0; px < width; px++) {
                int screenX = pixelX0 + px;
                int tileX = screenX / 8;
                int index = tileStart + (tileY * TILE_W + tileX) * NativeEmulator.SCENE_TILE_INTS;
                int tileId = sceneData[index] & 0xFF;
                if (isHidden(tileId, tileX, tileY) || !setContains(region.pixelDetail, tileId)) {
                    continue;
                }
                int tileColor = sceneData[index + 4];
                int color = framePixels[screenY * NativeEmulator.FRAME_WIDTH + screenX];
                selected[py][px] = isPixelModelPixel(region.pixelModel, color, tileColor);
                if (selected[py][px]) {
                    selectedCount++;
                }
            }
        }
        if (selectedCount == 0 || selectedCount == width * height) {
            return;
        }

        String material = region.pixelMaterial == null || region.pixelMaterial.isEmpty()
                ? "glyphRaised" : region.pixelMaterial;
        float glyphHeight = Math.max(0.004f, region.pixelHeight);
        for (int py = 0; py < height; py++) {
            for (int px = 0; px < width; px++) {
                if (!selected[py][px] || used[py][px]) {
                    continue;
                }
                int rectW = 1;
                while (px + rectW < width && selected[py][px + rectW] && !used[py][px + rectW]) {
                    rectW++;
                }
                int rectH = 1;
                boolean canGrow = true;
                while (py + rectH < height && canGrow) {
                    for (int ix = 0; ix < rectW; ix++) {
                        if (!selected[py + rectH][px + ix] || used[py + rectH][px + ix]) {
                            canGrow = false;
                            break;
                        }
                    }
                    if (canGrow) {
                        rectH++;
                    }
                }
                for (int iy = 0; iy < rectH; iy++) {
                    for (int ix = 0; ix < rectW; ix++) {
                        used[py + iy][px + ix] = true;
                    }
                }
                int screenX = pixelX0 + px;
                int screenY = pixelY0 + py;
                int tileX = screenX / 8;
                int tileY = screenY / 8;
                int index = tileStart + (tileY * TILE_W + tileX) * NativeEmulator.SCENE_TILE_INTS;
                int tileId = sceneData[index] & 0xFF;
                int attr = sceneData[index + 1];
                int tileColor = sceneData[index + 4];
                int color = framePixels[screenY * NativeEmulator.FRAME_WIDTH + screenX];
                float base = pixelModelBase(region, tileX, tileY, tileId, attr, tileColor);
                addPixelModelRect(screenX / 8f, screenY / 8f, rectW, rectH, base, glyphHeight, color, material);
            }
        }
    }

    private boolean isPixelModelPixel(String mode, int color, int tileColor) {
        if (alpha(color) == 0) {
            return false;
        }
        if ("lightGlyph".equals(mode)) {
            return luma(color) > luma(tileColor) + 0.055f;
        }
        return isVoxelPixel(color, tileColor);
    }

    private float pixelModelBase(SceneProfile.Region region, int x, int y, int tileId, int attr, int color) {
        if (!Float.isNaN(region.pixelBase)) {
            return region.pixelBase;
        }
        String mode = region.pixelModel == null ? "" : region.pixelModel;
        if ("glyphInset".equals(mode)) {
            return heightForTile(x, y, tileId, attr, color) + 0.003f;
        }
        return heightForTile(x, y, tileId, attr, color) + 0.018f;
    }

    private void addPixelModelRect(int tileX, int tileY, int px, int py, int pixelWidth, int pixelHeight,
                                   float base, float height, int color, String material) {
        addPixelModelRect(tileX + px / 8f, tileY + py / 8f, pixelWidth, pixelHeight,
                base, height, color, material);
    }

    private void addPixelModelRect(float gxBase, float gyBase, int pixelWidth, int pixelHeight,
                                   float base, float height, int color, String material) {
        float inset = 0.018f;
        float gx = gxBase + inset;
        float gy = gyBase + inset;
        float width = Math.max(0.030f, pixelWidth / 8f - inset * 2f);
        float depth = Math.max(0.030f, pixelHeight / 8f - inset * 2f);
        int body = materialColor(material, color);
        float topShade = materialShade(material, "top", 1.16f);
        float frontShade = materialShade(material, "front", 0.34f);
        float rightShade = materialShade(material, "right", 0.54f);
        float backShade = materialShade(material, "back", 0.44f);
        float leftShade = materialShade(material, "left", 0.28f);
        addBoxGeometry(gx, gy, width, depth, base, base + height, body,
                topShade, frontShade, rightShade, backShade, leftShade);
    }

    private void addVoxelDetail(int tileStart) {
        for (int py = 0; py < NativeEmulator.FRAME_HEIGHT; py += PIXEL_SAMPLE) {
            int tileY = py / 8;
            for (int px = 0; px < NativeEmulator.FRAME_WIDTH; px += PIXEL_SAMPLE) {
                int tileX = px / 8;
                int index = tileStart + (tileY * TILE_W + tileX) * NativeEmulator.SCENE_TILE_INTS;
                int tileId = sceneData[index] & 0xFF;
                if (isHidden(tileId, tileX, tileY) || shouldDrawSolidVoxelTile(tileId, tileX, tileY)
                        || !shouldDrawVoxelDetail(tileId, tileX, tileY)) {
                    continue;
                }
                int color = framePixels[py * NativeEmulator.FRAME_WIDTH + px];
                int tileColor = sceneData[index + 4];
                if (!isVoxelPixel(color, tileColor)) {
                    continue;
                }
                int attr = sceneData[index + 1];
                float top = heightForPixelVoxel(tileX, tileY, tileId, attr, tileColor);
                float size = PIXEL_SAMPLE / 8f;
                float gx = px / 8f;
                float gy = py / 8f;
                addVoxel(gx, gy, size, size, Math.max(0.006f, top * 0.36f), top + 0.004f, color);
            }
        }
    }

    // Interpretation lives in SceneModel. These are thin lookups by position;
    // the tileId/attr/color parameters are vestigial and disappear when Phase 3
    // rewrites the renderer against SceneModel directly.

    private float heightForTile(int x, int y, int tileId, int attr, int color) {
        return model.heightAt(x, y);
    }

    private boolean shouldDrawPixelDetail(int tileId, int x, int y) {
        return model.has(x, y, SceneModel.FLAG_PIXEL_DETAIL);
    }

    private boolean shouldDrawVoxelDetail(int tileId, int x, int y) {
        return model.has(x, y, SceneModel.FLAG_VOXEL_DETAIL);
    }

    private boolean shouldDrawPixelModel(int tileId, int x, int y) {
        return model.has(x, y, SceneModel.FLAG_PIXEL_MODEL);
    }

    private boolean shouldDrawSolidVoxelTile(int tileId, int x, int y) {
        return model.has(x, y, SceneModel.FLAG_VOXEL_SOLID);
    }

    private boolean shouldDrawConnectedBlock(int tileId, int x, int y) {
        return connectedBlockModelName(tileId, x, y) != null;
    }

    private SceneProfile.TileModel tileModelFor(int tileId, int x, int y) {
        String name = model.modelAt(x, y);
        return name == null ? null : sceneProfile.tileModels.get(name);
    }

    private String tileModelNameFor(int tileId, int x, int y) {
        return model.modelAt(x, y);
    }

    /** Connectivity is declared by the profile, not by hardcoded model names. */
    private String connectedBlockModelName(int tileId, int x, int y) {
        if (!model.has(x, y, SceneModel.FLAG_CONNECTED)) {
            return null;
        }
        if (model.has(x, y, SceneModel.FLAG_HIDDEN) || model.has(x, y, SceneModel.FLAG_FLAT)) {
            return null;
        }
        return model.modelAt(x, y);
    }

    private float heightForPixelVoxel(int x, int y, int tileId, int attr, int color) {
        return model.heightAt(x, y);
    }

    private boolean isVoxelPixel(int color, int tileAverageColor) {
        if (alpha(color) == 0) {
            return false;
        }
        float pixelLuma = luma(color);
        float averageLuma = luma(tileAverageColor);
        return pixelLuma < averageLuma - 0.035f || pixelLuma < 0.34f;
    }

    private boolean isHidden(int tileId, int x, int y) {
        return model.has(x, y, SceneModel.FLAG_HIDDEN);
    }

    private boolean isFlatTile(int tileId, int x, int y) {
        return model.has(x, y, SceneModel.FLAG_FLAT);
    }

    private float flatHeightForTile(int tileId, int x, int y) {
        return model.heightAt(x, y);
    }

    private SceneProfile.Region pixelModelRegionFor(int tileId, int x, int y) {
        java.util.List<SceneProfile.Region> regions = model.activeRegions();
        for (int i = 0; i < regions.size(); i++) {
            SceneProfile.Region region = regions.get(i);
            if (!region.contains(x, y) || region.pixelModel == null || region.pixelModel.isEmpty()) {
                continue;
            }
            if (setContains(region.pixelDetail, tileId)) {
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
            total += Math.abs(here - luma(tileColor(x - 1, y)));
            count++;
        }
        if (x < TILE_W - 1) {
            total += Math.abs(here - luma(tileColor(x + 1, y)));
            count++;
        }
        if (y > 0) {
            total += Math.abs(here - luma(tileColor(x, y - 1)));
            count++;
        }
        if (y < TILE_H - 1) {
            total += Math.abs(here - luma(tileColor(x, y + 1)));
            count++;
        }
        return count == 0 ? 0f : Math.min(1f, total / count * 2.5f);
    }

    private int tileColor(int x, int y) {
        int index = NativeEmulator.SCENE_HEADER_INTS
                + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS + 4;
        return sceneData[index];
    }





    // Camera values resolved through the active state's overrides. NaN in an
    // override means "inherit", so the base profile stays live-editable.
    private float camYaw() {
        return activeApply == null || Float.isNaN(activeApply.yaw)
                ? sceneProfile.cameraYaw : activeApply.yaw;
    }

    private float camPitch() {
        return activeApply == null || Float.isNaN(activeApply.pitch)
                ? sceneProfile.cameraPitch : activeApply.pitch;
    }

    private float camDepthSkew() {
        return activeApply == null || Float.isNaN(activeApply.depthSkew)
                ? sceneProfile.depthSkew : activeApply.depthSkew;
    }

    private float camDepthLift() {
        return activeApply == null || Float.isNaN(activeApply.depthLift)
                ? sceneProfile.depthLift : activeApply.depthLift;
    }

    private float camScale() {
        return activeApply == null || Float.isNaN(activeApply.scale)
                ? sceneProfile.screenScale : activeApply.scale;
    }

    private float camOffsetX() {
        return activeApply == null || Float.isNaN(activeApply.offsetX)
                ? sceneProfile.screenOffsetX : activeApply.offsetX;
    }

    private float camOffsetY() {
        return activeApply == null || Float.isNaN(activeApply.offsetY)
                ? sceneProfile.screenOffsetY : activeApply.offsetY;
    }

    private void buildBootScene() {
        vertexCount = 0;
        Arrays.fill(passVertexCounts, 0);
        activeApply = null;
        // No ROM is resolved, so any cached scenery belongs to a previous one.
        staticGeometry.invalidate();
        currentPass = PASS_GEOMETRY;
        for (int y = 0; y < TILE_H; y++) {
            for (int x = TILE_W - 1; x >= 0; x--) {
                int shade = ((x + y) & 1) == 0 ? 0xFF5E7A49 : 0xFF445A38;
                float h = 0.018f + ((x * 7 + y * 5) % 5) * 0.006f;
                addBlock(x, y, h, shade, false);
            }
        }
    }

    private void addTopSurface(float gx, float gy, float width, float height, float z, int argb, float shade) {
        addQuadProjected(gx, gy, z, gx + width, gy, z,
                gx + width, gy + height, z, gx, gy + height, z, argb, shade);
    }

    private void addQuadProjected(float ax3, float ay3, float az,
                                  float bx3, float by3, float bz,
                                  float cx3, float cy3, float cz,
                                  float dx3, float dy3, float dz,
                                  int argb, float shade) {
        float ax = worldX(ax3, az);
        float ay = worldY(ay3, az);
        float awz = worldZ(az);
        float bx = worldX(bx3, bz);
        float by = worldY(by3, bz);
        float bwz = worldZ(bz);
        float cx = worldX(cx3, cz);
        float cy = worldY(cy3, cz);
        float cwz = worldZ(cz);
        float ux = bx - ax;
        float uy = by - ay;
        float uz = bwz - awz;
        float vx = cx - ax;
        float vy = cy - ay;
        float vz = cwz - awz;
        float nx = uy * vz - uz * vy;
        float ny = uz * vx - ux * vz;
        float nz = ux * vy - uy * vx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (length < 0.00001f) {
            nx = 0f;
            ny = 0f;
            nz = 1f;
        } else {
            nx /= length;
            ny /= length;
            nz /= length;
        }
        addWorldVertex(ax3, ay3, az, nx, ny, nz, argb, shade);
        addWorldVertex(bx3, by3, bz, nx, ny, nz, argb, shade);
        addWorldVertex(cx3, cy3, cz, nx, ny, nz, argb, shade);
        addWorldVertex(ax3, ay3, az, nx, ny, nz, argb, shade);
        addWorldVertex(cx3, cy3, cz, nx, ny, nz, argb, shade);
        addWorldVertex(dx3, dy3, dz, nx, ny, nz, argb, shade);
    }

    private void addWorldVertex(float gx, float gy, float z, float nx, float ny, float nz,
                                int argb, float shade) {
        addVertex(worldX(gx, z), worldY(gy, z), worldZ(z), nx, ny, nz, argb, shade);
    }

    private float worldX(float gx, float z) {
        return (gx - TILE_W * 0.5f) * camScale()
                + camOffsetX() * TILE_W + viewOffsetX * TILE_W
                + worldZ(z) * camDepthSkew();
    }

    private float worldY(float gy, float z) {
        return (TILE_H * 0.5f - gy) * camScale()
                + camOffsetY() * TILE_H + viewOffsetY * TILE_H
                + worldZ(z) * camDepthSkew() * 0.35f;
    }

    private float worldZ(float z) {
        return (z - VIEW_ROTATION_Z_CENTER) * WORLD_Z_SCALE;
    }

    private void addBlock(float gx, float gy, float height, int argb, boolean sprite) {
        float inset = sprite ? 0.14f : 0f;
        float zBase = sprite ? 0.035f : 0f;
        if (!sprite) {
            addShadow(gx + inset, gy + inset, 1f - inset * 2f, 1f - inset * 2f, zBase, height);
        }
        float x0 = gx + inset;
        float y0 = gy + inset;
        float x1 = gx + 1f - inset;
        float y1 = gy + 1f - inset;
        float zTop = zBase + height;

        addQuadProjected(x0, y0, zTop, x1, y0, zTop, x1, y1, zTop, x0, y1, zTop,
                argb, sprite ? 1.28f : 1.20f);
        if (!sprite && height <= sceneProfile.flatHeight + 0.001f) {
            return;
        }
        addQuadProjected(x0, y1, zTop, x1, y1, zTop, x1, y1, zBase, x0, y1, zBase,
                argb, sprite ? 0.72f : 0.46f);
        addQuadProjected(x1, y0, zTop, x1, y0, zBase, x1, y1, zBase, x1, y1, zTop,
                argb, sprite ? 0.90f : 0.68f);
    }

    private void addVoxel(float gx, float gy, float width, float depth, float zBase, float zTop, int argb) {
        addShadow(gx, gy, width, depth, zBase, zTop - zBase);
        addBoxGeometry(gx, gy, width, depth, zBase, zTop, argb, 1.26f, 0.42f, 0.64f);
    }

    private void addTileModel(int tileStart, SceneProfile.TileModel model, int tileX, int tileY,
                              float height, int sourceArgb) {
        float gx = tileX;
        float gy = tileY;
        addShadow(gx + 0.04f, gy + 0.04f, 0.92f, 0.92f, 0.004f, height);
        addModelParts(tileStart, model, tileX, tileY, tileX, tileY, sourceArgb, true);
    }

    private void addPlacedModels(int tileStart, boolean foreground) {
        java.util.List<SceneProfile.PlacedModel> placedModels =
                sceneProfile.placedModelsFor(model.activeStateName());
        for (int i = 0; i < placedModels.size(); i++) {
            SceneProfile.PlacedModel placed = placedModels.get(i);
            boolean modelForeground = placed.model != null && placed.model.toLowerCase().contains("foreground");
            if (modelForeground != foreground) {
                continue;
            }
            SceneProfile.TileModel model = sceneProfile.tileModels.get(placed.model);
            if (model == null) {
                continue;
            }
            addModelParts(tileStart, model, placed.x, placed.y,
                    Math.round(placed.x), Math.round(placed.y), 0, false);
        }
    }

    private void addConnectedBlockMeshes(int tileStart) {
        boolean[][] visited = new boolean[TILE_H][TILE_W];
        boolean[][] component = new boolean[TILE_H][TILE_W];
        int[] queueX = new int[TILE_W * TILE_H];
        int[] queueY = new int[TILE_W * TILE_H];
        for (int y = 0; y < TILE_H; y++) {
            for (int x = 0; x < TILE_W; x++) {
                if (visited[y][x]) {
                    continue;
                }
                int index = tileStart + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS;
                int tileId = sceneData[index] & 0xFF;
                String modelName = connectedBlockModelName(tileId, x, y);
                if (modelName == null) {
                    visited[y][x] = true;
                    continue;
                }
                for (int iy = 0; iy < TILE_H; iy++) {
                    Arrays.fill(component[iy], false);
                }
                int head = 0;
                int tail = 0;
                queueX[tail] = x;
                queueY[tail] = y;
                tail++;
                visited[y][x] = true;
                component[y][x] = true;
                int red = 0;
                int green = 0;
                int blue = 0;
                int count = 0;
                while (head < tail) {
                    int cx = queueX[head];
                    int cy = queueY[head];
                    head++;
                    int cellIndex = tileStart + (cy * TILE_W + cx) * NativeEmulator.SCENE_TILE_INTS;
                    int color = sceneData[cellIndex + 4];
                    red += (color >> 16) & 0xFF;
                    green += (color >> 8) & 0xFF;
                    blue += color & 0xFF;
                    count++;
                    tail = enqueueConnectedBlock(tileStart, visited, component, queueX, queueY,
                            tail, cx - 1, cy, modelName);
                    tail = enqueueConnectedBlock(tileStart, visited, component, queueX, queueY,
                            tail, cx + 1, cy, modelName);
                    tail = enqueueConnectedBlock(tileStart, visited, component, queueX, queueY,
                            tail, cx, cy - 1, modelName);
                    tail = enqueueConnectedBlock(tileStart, visited, component, queueX, queueY,
                            tail, cx, cy + 1, modelName);
                }
                if (count > 0) {
                    int color = 0xFF000000 | ((red / count) << 16) | ((green / count) << 8) | (blue / count);
                    addConnectedBlockComponent(component, modelName, color);
                    raisedTileCount += count;
                }
            }
        }
    }

    private int enqueueConnectedBlock(int tileStart, boolean[][] visited, boolean[][] component,
                                      int[] queueX, int[] queueY, int tail, int x, int y,
                                      String modelName) {
        if (x < 0 || y < 0 || x >= TILE_W || y >= TILE_H || visited[y][x]) {
            return tail;
        }
        int index = tileStart + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS;
        int tileId = sceneData[index] & 0xFF;
        String candidate = connectedBlockModelName(tileId, x, y);
        if (!modelName.equals(candidate)) {
            return tail;
        }
        visited[y][x] = true;
        component[y][x] = true;
        queueX[tail] = x;
        queueY[tail] = y;
        return tail + 1;
    }

    private void addConnectedBlockComponent(boolean[][] component, String modelName, int sourceColor) {
        // Which numbers to use is the profile's decision, keyed by model name;
        // the renderer no longer knows any model names itself.
        SceneProfile.ConnectedBlockStyle style = sceneProfile.connectedBlockStyle(modelName);
        int color = materialColor("beveledBlock", sourceColor == 0 ? style.baseColor : sourceColor);
        // Every decorative layer is optional, so a profile can ask for a plain
        // block. The top face and its side walls are the block itself and are
        // always drawn; everything else is trim, and the trim sits above the top
        // face - which means a game whose blocks carry their own artwork had no
        // way to stop the trim painting over it.
        addConnectedBlockShadow(component, style);
        addConnectedContactOcclusion(component, style);
        addConnectedBlockAmbientGap(component, style);
        addMergedConnectedTops(component, color, style);
        addConnectedBoundaryRuns(component, color, style);
        addConnectedShapeRim(component, style);
        addConnectedInnerCornerCuts(component, style);
        addConnectedSilhouetteHighlights(component, style);
    }

    private void addConnectedBlockShadow(boolean[][] component, SceneProfile.ConnectedBlockStyle style) {
        if (style.shadowColor == 0) {
            return;
        }
        int minX = TILE_W;
        int minY = TILE_H;
        int maxX = -1;
        int maxY = -1;
        int count = 0;
        for (int y = 0; y < TILE_H; y++) {
            for (int x = 0; x < TILE_W; x++) {
                if (!component[y][x]) {
                    continue;
                }
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x + 1);
                maxY = Math.max(maxY, y + 1);
                count++;
            }
        }
        if (count == 0) {
            return;
        }
        float spread = style.shadowSpread;
        float floor = sceneProfile.flatHeight - style.shadowDrop;
        addTopSurface(minX + spread, minY + spread * 0.60f,
                (maxX - minX) + spread * style.shadowWidthFactor,
                (maxY - minY) + spread * style.shadowDepthFactor,
                floor, style.shadowColor, 1f);
    }

    private void addConnectedContactOcclusion(boolean[][] component, SceneProfile.ConnectedBlockStyle style) {
        if (style.contactCenterColor == 0 && style.contactEdgeColor == 0) {
            return;
        }
        float raw = sceneProfile.flatHeight - style.contactDrop;
        float z = style.clampContactToBase ? Math.max(raw, style.zBase + 0.003f) : raw;
        int centerColor = style.contactCenterColor;
        int edgeColor = style.contactEdgeColor;
        float inset = style.contactInset;
        float edge = style.contactEdge;

        for (int y = 0; y < TILE_H; y++) {
            int x = 0;
            while (x < TILE_W) {
                if (!component[y][x]) {
                    x++;
                    continue;
                }
                int start = x;
                while (x < TILE_W && component[y][x]) {
                    x++;
                }
                addTopSurface(start + inset, y + inset,
                        Math.max(0.040f, x - start - inset * 2f),
                        Math.max(0.040f, 1f - inset * 2f),
                        z, centerColor, 1f);
            }
        }

        for (int y = 0; y < TILE_H; y++) {
            for (int x = 0; x < TILE_W; x++) {
                if (!component[y][x]) {
                    continue;
                }
                if (x == 0 || !component[y][x - 1]) {
                    addTopSurface(x - edge * 0.45f, y + edge,
                            edge, Math.max(0.030f, 1f - edge * 2f), z, edgeColor, 1f);
                }
                if (x == TILE_W - 1 || !component[y][x + 1]) {
                    addTopSurface(x + 1f - edge * 0.55f, y + edge,
                            edge, Math.max(0.030f, 1f - edge * 2f), z, edgeColor, 1f);
                }
                if (y == 0 || !component[y - 1][x]) {
                    addTopSurface(x + edge, y - edge * 0.45f,
                            Math.max(0.030f, 1f - edge * 2f), edge, z, edgeColor, 1f);
                }
                if (y == TILE_H - 1 || !component[y + 1][x]) {
                    addTopSurface(x + edge, y + 1f - edge * 0.55f,
                            Math.max(0.030f, 1f - edge * 2f), edge, z, edgeColor, 1f);
                }
            }
        }
    }

    private void addConnectedBlockAmbientGap(boolean[][] component, SceneProfile.ConnectedBlockStyle style) {
        if (style.ambientGapColor == 0) {
            return;
        }
        int minX = TILE_W;
        int minY = TILE_H;
        int maxX = -1;
        int maxY = -1;
        int count = 0;
        for (int y = 0; y < TILE_H; y++) {
            for (int x = 0; x < TILE_W; x++) {
                if (!component[y][x]) {
                    continue;
                }
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x + 1);
                maxY = Math.max(maxY, y + 1);
                count++;
            }
        }
        if (count == 0) {
            return;
        }
        float spread = style.ambientGapSpread;
        addTopSurface(minX + spread, minY + spread * 0.80f,
                (maxX - minX) - spread * 0.70f,
                (maxY - minY) - spread * 0.50f,
                style.zBase + 0.002f, style.ambientGapColor, 1f);
    }

    private void addMergedConnectedTops(boolean[][] component, int color,
                                        SceneProfile.ConnectedBlockStyle style) {
        float zTop = style.zTop;
        float inset = style.topInset;
        boolean[][] used = new boolean[TILE_H][TILE_W];
        for (int y = 0; y < TILE_H; y++) {
            for (int x = 0; x < TILE_W; x++) {
                if (!component[y][x] || used[y][x]) {
                    continue;
                }
                int width = 1;
                while (x + width < TILE_W && component[y][x + width] && !used[y][x + width]) {
                    width++;
                }
                int height = 1;
                boolean canGrow = true;
                while (y + height < TILE_H && canGrow) {
                    for (int ix = 0; ix < width; ix++) {
                        if (!component[y + height][x + ix] || used[y + height][x + ix]) {
                            canGrow = false;
                            break;
                        }
                    }
                    if (canGrow) {
                        height++;
                    }
                }
                for (int iy = 0; iy < height; iy++) {
                    for (int ix = 0; ix < width; ix++) {
                        used[y + iy][x + ix] = true;
                    }
                }
                addTopSurface(x + inset, y + inset,
                        width - inset * 2f, height - inset * 2f,
                        zTop + 0.004f, color, style.mergedTopShade);
            }
        }
    }

    private void addConnectedBoundaryRuns(boolean[][] component, int color,
                                          SceneProfile.ConnectedBlockStyle style) {
        float zBase = style.zBase;
        float zTop = style.zTop;
        for (int x = 0; x < TILE_W; x++) {
            int y = 0;
            while (y < TILE_H) {
                if (component[y][x] && (x == 0 || !component[y][x - 1])) {
                    int start = y;
                    while (y < TILE_H && component[y][x] && (x == 0 || !component[y][x - 1])) {
                        y++;
                    }
                    addConnectedSideRun(x, start, y - start, zBase, zTop, color, style, "left");
                    addConnectedBevelRun(x, start, y - start, zTop, style, "left");
                } else {
                    y++;
                }
            }
            y = 0;
            while (y < TILE_H) {
                if (component[y][x] && (x == TILE_W - 1 || !component[y][x + 1])) {
                    int start = y;
                    while (y < TILE_H && component[y][x] && (x == TILE_W - 1 || !component[y][x + 1])) {
                        y++;
                    }
                    addConnectedSideRun(x, start, y - start, zBase, zTop, color, style, "right");
                    addConnectedBevelRun(x, start, y - start, zTop, style, "right");
                } else {
                    y++;
                }
            }
        }
        for (int y = 0; y < TILE_H; y++) {
            int x = 0;
            while (x < TILE_W) {
                if (component[y][x] && (y == 0 || !component[y - 1][x])) {
                    int start = x;
                    while (x < TILE_W && component[y][x] && (y == 0 || !component[y - 1][x])) {
                        x++;
                    }
                    addConnectedSideRun(start, y, x - start, zBase, zTop, color, style, "top");
                    addConnectedBevelRun(start, y, x - start, zTop, style, "top");
                } else {
                    x++;
                }
            }
            x = 0;
            while (x < TILE_W) {
                if (component[y][x] && (y == TILE_H - 1 || !component[y + 1][x])) {
                    int start = x;
                    while (x < TILE_W && component[y][x] && (y == TILE_H - 1 || !component[y + 1][x])) {
                        x++;
                    }
                    addConnectedSideRun(start, y, x - start, zBase, zTop, color, style, "front");
                    addConnectedBevelRun(start, y, x - start, zTop, style, "front");
                } else {
                    x++;
                }
            }
        }
    }

    private void addConnectedShapeRim(boolean[][] component, SceneProfile.ConnectedBlockStyle style) {
        if (style.rimThickness <= 0f) {
            return;
        }
        float inset = style.rimInset;
        float thickness = style.rimThickness;
        float z = style.zTop + style.rimLift;
        int light = materialColor("highlight", style.rimLightColor);
        int dark = materialColor("innerShadow", style.rimDarkColor);
        int side = materialColor("beveledBlock", style.rimSideColor);

        for (int y = 0; y < TILE_H; y++) {
            int x = 0;
            while (x < TILE_W) {
                if (component[y][x] && (y == 0 || !component[y - 1][x])) {
                    int start = x;
                    while (x < TILE_W && component[y][x] && (y == 0 || !component[y - 1][x])) {
                        x++;
                    }
                    addTopSurface(start + inset, y + inset,
                            Math.max(0.040f, x - start - inset * 2f), thickness,
                            z, light, style.rimTopShade);
                } else {
                    x++;
                }
            }
            x = 0;
            while (x < TILE_W) {
                if (component[y][x] && (y == TILE_H - 1 || !component[y + 1][x])) {
                    int start = x;
                    while (x < TILE_W && component[y][x] && (y == TILE_H - 1 || !component[y + 1][x])) {
                        x++;
                    }
                    addTopSurface(start + inset, y + 1f - inset - thickness,
                            Math.max(0.040f, x - start - inset * 2f), thickness,
                            z, dark, style.rimBottomShade);
                } else {
                    x++;
                }
            }
        }

        for (int x = 0; x < TILE_W; x++) {
            int y = 0;
            while (y < TILE_H) {
                if (component[y][x] && (x == 0 || !component[y][x - 1])) {
                    int start = y;
                    while (y < TILE_H && component[y][x] && (x == 0 || !component[y][x - 1])) {
                        y++;
                    }
                    addTopSurface(x + inset, start + inset,
                            thickness, Math.max(0.040f, y - start - inset * 2f),
                            z, dark, style.rimLeftShade);
                } else {
                    y++;
                }
            }
            y = 0;
            while (y < TILE_H) {
                if (component[y][x] && (x == TILE_W - 1 || !component[y][x + 1])) {
                    int start = y;
                    while (y < TILE_H && component[y][x] && (x == TILE_W - 1 || !component[y][x + 1])) {
                        y++;
                    }
                    addTopSurface(x + 1f - inset - thickness, start + inset,
                            thickness, Math.max(0.040f, y - start - inset * 2f),
                            z, side, style.rimRightShade);
                } else {
                    y++;
                }
            }
        }
    }

    private void addConnectedInnerCornerCuts(boolean[][] component, SceneProfile.ConnectedBlockStyle style) {
        if (style.cornerCutSize <= 0f) {
            return;
        }
        float size = style.cornerCutSize;
        float z = style.zTop + style.cornerCutLift;
        int color = materialColor("innerShadow", style.cornerCutColor);
        for (int y = 0; y < TILE_H; y++) {
            for (int x = 0; x < TILE_W; x++) {
                if (!component[y][x]) {
                    continue;
                }
                boolean left = x == 0 || !component[y][x - 1];
                boolean right = x == TILE_W - 1 || !component[y][x + 1];
                boolean top = y == 0 || !component[y - 1][x];
                boolean bottom = y == TILE_H - 1 || !component[y + 1][x];
                if (!left && !top && !component[y - 1][x - 1]) {
                    addTopSurface(x + 0.020f, y + 0.020f, size, size, z, color, 0.56f);
                }
                if (!right && !top && !component[y - 1][x + 1]) {
                    addTopSurface(x + 1f - 0.020f - size, y + 0.020f, size, size, z, color, 0.54f);
                }
                if (!left && !bottom && !component[y + 1][x - 1]) {
                    addTopSurface(x + 0.020f, y + 1f - 0.020f - size, size, size, z, color, 0.48f);
                }
                if (!right && !bottom && !component[y + 1][x + 1]) {
                    addTopSurface(x + 1f - 0.020f - size, y + 1f - 0.020f - size,
                            size, size, z, color, 0.46f);
                }
            }
        }
    }

    private void addConnectedSilhouetteHighlights(boolean[][] component, SceneProfile.ConnectedBlockStyle style) {
        if (style.silhouetteWidth <= 0f) {
            addConnectedCornerCaps(component, style);
            return;
        }
        float inset = style.silhouetteInset;
        float width = style.silhouetteWidth;
        float z = style.zTop + 0.009f;
        int topColor = materialColor("highlight", style.silhouetteTopColor);
        int darkColor = materialColor("innerShadow", style.silhouetteDarkColor);
        for (int x = 0; x < TILE_W; x++) {
            int y = 0;
            while (y < TILE_H) {
                if (component[y][x] && (x == 0 || !component[y][x - 1])) {
                    int start = y;
                    while (y < TILE_H && component[y][x] && (x == 0 || !component[y][x - 1])) {
                        y++;
                    }
                    addTopSurface(x + inset, start + inset,
                            width, Math.max(0.05f, y - start - inset * 2f),
                            z, darkColor, 0.74f);
                } else {
                    y++;
                }
            }
        }
        for (int y = 0; y < TILE_H; y++) {
            int x = 0;
            while (x < TILE_W) {
                if (component[y][x] && (y == 0 || !component[y - 1][x])) {
                    int start = x;
                    while (x < TILE_W && component[y][x] && (y == 0 || !component[y - 1][x])) {
                        x++;
                    }
                    addTopSurface(start + inset, y + inset,
                            Math.max(0.05f, x - start - inset * 2f), width,
                            z, topColor, 0.96f);
                } else {
                    x++;
                }
            }
        }
        addConnectedCornerCaps(component, style);
    }

    private void addConnectedCornerCaps(boolean[][] component, SceneProfile.ConnectedBlockStyle style) {
        if (style.capSize <= 0f) {
            return;
        }
        float size = style.capSize;
        float z = style.zTop + 0.010f;
        int light = materialColor("highlight", style.capLightColor);
        int dark = materialColor("innerShadow", style.capDarkColor);
        for (int y = 0; y < TILE_H; y++) {
            for (int x = 0; x < TILE_W; x++) {
                if (!component[y][x]) {
                    continue;
                }
                boolean left = x == 0 || !component[y][x - 1];
                boolean right = x == TILE_W - 1 || !component[y][x + 1];
                boolean top = y == 0 || !component[y - 1][x];
                boolean bottom = y == TILE_H - 1 || !component[y + 1][x];
                if (left && top) {
                    addTopSurface(x + 0.120f, y + 0.120f, size, size, z, light, 0.92f);
                }
                if (right && top) {
                    addTopSurface(x + 1f - 0.120f - size, y + 0.120f, size, size, z, light, 0.84f);
                }
                if (left && bottom) {
                    addTopSurface(x + 0.120f, y + 1f - 0.120f - size, size, size, z, dark, 0.66f);
                }
                if (right && bottom) {
                    addTopSurface(x + 1f - 0.120f - size, y + 1f - 0.120f - size,
                            size, size, z, dark, 0.60f);
                }
            }
        }
    }

    private void addConnectedSideRun(int x, int y, int length, float zBase, float zTop,
                                     int color, SceneProfile.ConnectedBlockStyle style, String side) {
        if (length <= 0) {
            return;
        }
        if ("left".equals(side)) {
            addSideFace(x, y, 1f, length, zBase, zTop, color, side, style.sideLeftShade);
        } else if ("right".equals(side)) {
            addSideFace(x, y, 1f, length, zBase, zTop, color, side, style.sideRightShade);
        } else if ("top".equals(side)) {
            addSideFace(x, y, length, 1f, zBase, zTop, color, side, style.sideBackShade);
        } else {
            addSideFace(x, y, length, 1f, zBase, zTop, color, side, style.sideFrontShade);
        }
    }

    private void addConnectedBevelRun(int x, int y, int length, float zTop,
                                      SceneProfile.ConnectedBlockStyle style, String side) {
        if (length <= 0 || style.bevelThickness <= 0f) {
            return;
        }
        float thickness = style.bevelThickness;
        float drop = style.bevelDrop;
        int rawColor = "top".equals(side) ? style.bevelTopColor : style.bevelSideColor;
        int color = materialColor("beveledBlock", rawColor);
        float shade = "top".equals(side) ? style.bevelTopShade
                : "right".equals(side) ? style.bevelRightShade
                : style.bevelFrontShade;
        if ("left".equals(side)) {
            float x0 = x + 0.018f;
            float y0 = y + 0.018f;
            float y1 = y + length - 0.018f;
            addQuadProjected(x0, y0, zTop - drop, x0 + thickness, y0, zTop,
                    x0 + thickness, y1, zTop, x0, y1, zTop - drop, color, shade);
        } else if ("right".equals(side)) {
            float x1 = x + 0.982f;
            float y0 = y + 0.018f;
            float y1 = y + length - 0.018f;
            addQuadProjected(x1 - thickness, y0, zTop, x1, y0, zTop - drop,
                    x1, y1, zTop - drop, x1 - thickness, y1, zTop, color, shade);
        } else if ("top".equals(side)) {
            float x0 = x + 0.018f;
            float x1 = x + length - 0.018f;
            float y0 = y + 0.018f;
            addQuadProjected(x0, y0, zTop - drop, x1, y0, zTop - drop,
                    x1, y0 + thickness, zTop, x0, y0 + thickness, zTop, color, shade);
        } else {
            float x0 = x + 0.018f;
            float x1 = x + length - 0.018f;
            float y1 = y + 0.982f;
            addQuadProjected(x0, y1 - thickness, zTop, x1, y1 - thickness, zTop,
                    x1, y1, zTop - drop, x0, y1, zTop - drop, color, shade);
        }
    }

    private void addModelParts(int tileStart, SceneProfile.TileModel model, float gx, float gy,
                               int tileX, int tileY, int sourceArgb, boolean useTileCulling) {
        for (int i = 0; i < model.parts.size(); i++) {
            SceneProfile.ModelPart part = model.parts.get(i);
            if (useTileCulling && !shouldDrawModelPart(tileStart, model, tileX, tileY, part)) {
                continue;
            }
            int color = materialColor(part, part.color == 0 ? sourceArgb : part.color);
            float topShade = materialShade(part, "top", part.topShade);
            float frontShade = materialShade(part, "front", part.frontShade);
            float rightShade = materialShade(part, "right", part.rightShade);
            float backShade = materialShade(part, "back", part.backShade);
            float leftShade = materialShade(part, "left", part.leftShade);
            if ("top".equals(part.type) || "surface".equals(part.type)) {
                addTopSurface(gx + part.x, gy + part.y, part.width, part.depth,
                        part.zTop, color, topShade);
            } else if ("insetTop".equals(part.type) || "inset".equals(part.type)) {
                addInsetTop(gx + part.x, gy + part.y, part.width, part.depth,
                        part.inset, part.zBase, part.zTop, color,
                        topShade, frontShade, rightShade, backShade, leftShade);
            } else if ("side".equals(part.type)) {
                addSideFace(gx + part.x, gy + part.y, part.width, part.depth,
                        part.zBase, part.zTop, color, part.side,
                        sideShade(part, frontShade, rightShade, backShade, leftShade));
            } else if ("edgeStrip".equals(part.type)) {
                addEdgeStrip(gx + part.x, gy + part.y, part.width, part.depth,
                        part.inset, part.zTop, color, part.side, topShade);
            } else if ("shadow".equals(part.type)) {
                addShadow(gx + part.x, gy + part.y, part.width, part.depth,
                        part.zBase, part.zTop - part.zBase);
            } else {
                if (!useTileCulling && castsPlacedModelShadow(part)) {
                    addShadow(gx + part.x, gy + part.y, part.width, part.depth,
                            part.zBase, part.zTop - part.zBase);
                    addPlacedModelContactOcclusion(gx + part.x, gy + part.y,
                            part.width, part.depth, part.zBase, part.zTop, part.material);
                }
                if (part.cullSameModelSides) {
                    addBoxGeometry(gx + part.x, gy + part.y, part.width, part.depth,
                            part.zBase, part.zTop, color,
                            topShade,
                            sameTileModel(tileStart, tileX, tileY + 1, model) ? 0f : frontShade,
                            sameTileModel(tileStart, tileX + 1, tileY, model) ? 0f : rightShade,
                            sameTileModel(tileStart, tileX, tileY - 1, model) ? 0f : backShade,
                            sameTileModel(tileStart, tileX - 1, tileY, model) ? 0f : leftShade);
                } else {
                    addBoxGeometry(gx + part.x, gy + part.y, part.width, part.depth,
                            part.zBase, part.zTop, color,
                            topShade, frontShade, rightShade, backShade, leftShade);
                }
            }
        }
    }

    private boolean castsPlacedModelShadow(SceneProfile.ModelPart part) {
        if (!"box".equals(part.type) || part.zTop - part.zBase < 0.048f) {
            return false;
        }
        String material = part.material == null ? "" : part.material;
        return !"recess".equals(material)
                && !"innerShadow".equals(material)
                && !"highlight".equals(material);
    }

    private void addPlacedModelContactOcclusion(float gx, float gy, float width, float depth,
                                                float zBase, float zTop, String material) {
        if (width <= 0.020f || depth <= 0.020f || zTop - zBase < 0.052f) {
            return;
        }
        if ("labelPlate".equals(material) || "glyphRaised".equals(material) || "glyphCarved".equals(material)) {
            return;
        }
        float height = zTop - zBase;
        float inset = Math.min(0.095f, Math.max(0.030f, height * 0.62f));
        float z = Math.max(sceneProfile.flatHeight + 0.0008f, zBase + 0.001f);
        int alpha = "rim".equals(material) ? 0x28 : "plastic".equals(material) || "plasticPanel".equals(material) ? 0x22 : 0x1E;
        int color = (alpha << 24);
        addTopSurface(gx + inset * 0.42f, gy + inset * 0.58f,
                Math.max(0.030f, width - inset * 0.58f),
                Math.max(0.030f, depth - inset * 0.42f),
                z, color, 1f);
    }

    private float sideShade(SceneProfile.ModelPart part, float frontShade, float rightShade,
                            float backShade, float leftShade) {
        switch (part.side) {
            case "left":
                return leftShade;
            case "right":
                return rightShade;
            case "top":
            case "back":
                return backShade;
            case "bottom":
            case "front":
                return frontShade;
            default:
                return frontShade;
        }
    }

    private int materialColor(SceneProfile.ModelPart part, int color) {
        return materialColor(part.material, color);
    }

    private int materialColor(String material, int color) {
        if (material == null || material.isEmpty() || color == 0) {
            return color;
        }
        switch (material) {
            case "recess":
            case "shadowedPocket":
                return shadeColor(color, 0.54f, 1f);
            case "label":
            case "labelPlate":
                return shadeColor(color, 1.14f, 1f);
            case "block":
            case "beveledBlock":
                return shadeColor(color, 1.12f, 1f);
            case "plastic":
            case "plasticPanel":
                return shadeColor(color, 1.05f, 1f);
            case "rim":
                return shadeColor(color, 1.10f, 1f);
            case "highlight":
                return shadeColor(color, 1.42f, 0.94f);
            case "innerShadow":
                return shadeColor(color, 0.36f, 0.90f);
            case "glyphRaised":
                return shadeColor(color, 0.78f, 1f);
            case "glyphOverlay":
                return shadeColor(color, 1.30f, 1f);
            case "glyphInset":
                return shadeColor(color, 0.52f, 1f);
            case "glyphCarved":
                return shadeColor(color, 0.42f, 0.96f);
            case "brickPixel":
                return shadeColor(color, 1.12f, 1f);
            default:
                return color;
        }
    }

    private float materialShade(SceneProfile.ModelPart part, String face, float shade) {
        return materialShade(part.material, face, shade);
    }

    private float materialShade(String material, String face, float shade) {
        if (material == null || material.isEmpty()) {
            return shade;
        }
        switch (material) {
            case "recess":
            case "shadowedPocket":
                return shade * ("top".equals(face) ? 0.62f : 0.68f);
            case "label":
            case "labelPlate":
                return shade * ("top".equals(face) ? 1.18f : 1.04f);
            case "block":
            case "beveledBlock":
                return shade * ("top".equals(face) ? 1.22f : 0.98f);
            case "plastic":
            case "plasticPanel":
                return shade * ("top".equals(face) ? 1.10f : 1.04f);
            case "rim":
                return shade * ("top".equals(face) ? 1.22f : 0.92f);
            case "highlight":
                return shade * ("top".equals(face) ? 1.42f : 0.96f);
            case "innerShadow":
                return shade * ("top".equals(face) ? 0.42f : 0.54f);
            case "glyphRaised":
                return shade * ("top".equals(face) ? 1.20f : 0.92f);
            case "glyphOverlay":
                return shade * ("top".equals(face) ? 1.34f : 0.84f);
            case "glyphInset":
                return shade * ("top".equals(face) ? 0.68f : 0.72f);
            case "glyphCarved":
                return shade * ("top".equals(face) ? 0.58f : 0.82f);
            case "brickPixel":
                return shade * ("top".equals(face) ? 1.24f : 1.04f);
            default:
                return shade;
        }
    }

    private boolean shouldDrawModelPart(int tileStart, SceneProfile.TileModel model, int tileX, int tileY,
                                        SceneProfile.ModelPart part) {
        if (part.openSide == null || part.openSide.isEmpty()) {
            return true;
        }
        switch (part.openSide) {
            case "left":
                return !sameTileModel(tileStart, tileX - 1, tileY, model);
            case "right":
                return !sameTileModel(tileStart, tileX + 1, tileY, model);
            case "top":
                return !sameTileModel(tileStart, tileX, tileY - 1, model);
            case "bottom":
            case "front":
                return !sameTileModel(tileStart, tileX, tileY + 1, model);
            default:
                return true;
        }
    }

    private boolean sameTileModel(int tileStart, int x, int y, SceneProfile.TileModel model) {
        if (x < 0 || y < 0 || x >= TILE_W || y >= TILE_H) {
            return false;
        }
        int index = tileStart + (y * TILE_W + x) * NativeEmulator.SCENE_TILE_INTS;
        int tileId = sceneData[index] & 0xFF;
        if (isHidden(tileId, x, y) || isFlatTile(tileId, x, y)) {
            return false;
        }
        return tileModelFor(tileId, x, y) == model;
    }

    private void addModeledSolidTile(float gx, float gy, float height, int argb) {
        float baseTop = Math.max(0.040f, height * 0.70f);
        float top = Math.max(baseTop + 0.018f, height);
        boolean darkSource = luma(argb) < 0.18f;
        int body = darkSource ? 0xFF24520A : shadeColor(argb, 0.92f, 1f);
        int cap = darkSource ? 0xFF3E7B10 : shadeColor(argb, 1.18f, 1f);
        int rim = darkSource ? 0xFF102B03 : shadeColor(argb, 0.66f, 1f);
        int highlight = darkSource ? 0xCC6EA61C : shadeColor(argb, 1.36f, 0.88f);

        addShadow(gx + 0.04f, gy + 0.04f, 0.92f, 0.92f, 0.004f, top);
        addBoxGeometry(gx + 0.035f, gy + 0.035f, 0.93f, 0.93f, 0.004f, baseTop,
                body, 1.14f, 0.30f, 0.50f);
        addBoxGeometry(gx + 0.145f, gy + 0.120f, 0.72f, 0.72f, baseTop - 0.002f, top,
                cap, 1.28f, 0.42f, 0.68f);
        addTopSurface(gx + 0.075f, gy + 0.070f, 0.85f, 0.060f, top + 0.001f, rim, 0.86f);
        addTopSurface(gx + 0.080f, gy + 0.070f, 0.055f, 0.86f, top + 0.001f, rim, 0.78f);
        addTopSurface(gx + 0.245f, gy + 0.220f, 0.36f, 0.070f, top + 0.002f, highlight, 1f);
        addTopSurface(gx + 0.245f, gy + 0.220f, 0.070f, 0.34f, top + 0.002f, highlight, 1f);
    }

    private void addBoxGeometry(float gx, float gy, float width, float depth, float zBase, float zTop,
                                int argb, float topShade, float frontShade, float rightShade) {
        addBoxGeometry(gx, gy, width, depth, zBase, zTop, argb, topShade, frontShade, rightShade, 0f, 0f);
    }

    private void addBoxGeometry(float gx, float gy, float width, float depth, float zBase, float zTop,
                                int argb, float topShade, float frontShade, float rightShade,
                                float backShade, float leftShade) {
        float x0 = gx;
        float y0 = gy;
        float x1 = gx + width;
        float y1 = gy + depth;
        addQuadProjected(x0, y0, zTop, x1, y0, zTop, x1, y1, zTop, x0, y1, zTop,
                argb, topShade);
        if (frontShade > 0f) {
            addQuadProjected(x0, y1, zTop, x1, y1, zTop, x1, y1, zBase, x0, y1, zBase,
                    argb, frontShade);
        }
        if (rightShade > 0f) {
            addQuadProjected(x1, y0, zTop, x1, y0, zBase, x1, y1, zBase, x1, y1, zTop,
                    argb, rightShade);
        }
        if (backShade > 0f) {
            addQuadProjected(x0, y0, zTop, x0, y0, zBase, x1, y0, zBase, x1, y0, zTop,
                    argb, backShade);
        }
        if (leftShade > 0f) {
            addQuadProjected(x0, y0, zTop, x0, y1, zTop, x0, y1, zBase, x0, y0, zBase,
                    argb, leftShade);
        }
    }

    private void addInsetTop(float gx, float gy, float width, float depth, float inset,
                             float zOuter, float zInner, int argb, float topShade,
                             float frontShade, float rightShade, float backShade, float leftShade) {
        float safeInset = Math.min(Math.min(width, depth) * 0.45f, Math.max(0.002f, inset));
        float x0 = gx;
        float y0 = gy;
        float x1 = gx + width;
        float y1 = gy + depth;
        float ix0 = x0 + safeInset;
        float iy0 = y0 + safeInset;
        float ix1 = x1 - safeInset;
        float iy1 = y1 - safeInset;

        addTopSurface(ix0, iy0, ix1 - ix0, iy1 - iy0, zInner, argb, topShade);
        if (backShade > 0f) {
            addQuadProjected(x0, y0, zOuter, x1, y0, zOuter, ix1, iy0, zInner, ix0, iy0, zInner,
                    argb, backShade);
        }
        if (frontShade > 0f) {
            addQuadProjected(x0, y1, zOuter, ix0, iy1, zInner, ix1, iy1, zInner, x1, y1, zOuter,
                    argb, frontShade);
        }
        if (leftShade > 0f) {
            addQuadProjected(x0, y0, zOuter, ix0, iy0, zInner, ix0, iy1, zInner, x0, y1, zOuter,
                    argb, leftShade);
        }
        if (rightShade > 0f) {
            addQuadProjected(x1, y0, zOuter, x1, y1, zOuter, ix1, iy1, zInner, ix1, iy0, zInner,
                    argb, rightShade);
        }
    }

    private void addSideFace(float gx, float gy, float width, float depth,
                             float zBase, float zTop, int argb, String side, float shade) {
        if (shade <= 0f) {
            return;
        }
        float x0 = gx;
        float y0 = gy;
        float x1 = gx + width;
        float y1 = gy + depth;
        switch (side) {
            case "left":
                addQuadProjected(x0, y0, zTop, x0, y1, zTop, x0, y1, zBase, x0, y0, zBase,
                        argb, shade);
                break;
            case "right":
                addQuadProjected(x1, y0, zTop, x1, y0, zBase, x1, y1, zBase, x1, y1, zTop,
                        argb, shade);
                break;
            case "top":
            case "back":
                addQuadProjected(x0, y0, zTop, x0, y0, zBase, x1, y0, zBase, x1, y0, zTop,
                        argb, shade);
                break;
            case "bottom":
            case "front":
            default:
                addQuadProjected(x0, y1, zTop, x1, y1, zTop, x1, y1, zBase, x0, y1, zBase,
                        argb, shade);
                break;
        }
    }

    private void addEdgeStrip(float gx, float gy, float width, float depth, float thickness,
                              float z, int argb, String side, float shade) {
        float t = Math.max(0.002f, thickness);
        switch (side) {
            case "left":
                addTopSurface(gx, gy, Math.min(t, width), depth, z, argb, shade);
                break;
            case "right":
                addTopSurface(gx + Math.max(0f, width - t), gy, Math.min(t, width), depth, z, argb, shade);
                break;
            case "top":
            case "back":
                addTopSurface(gx, gy, width, Math.min(t, depth), z, argb, shade);
                break;
            case "bottom":
            case "front":
            default:
                addTopSurface(gx, gy + Math.max(0f, depth - t), width, Math.min(t, depth), z, argb, shade);
                break;
        }
    }

    private void addShadow(float gx, float gy, float width, float depth, float zBase, float height) {
        if (height <= 0.064f) {
            return;
        }
        float spread = Math.min(0.16f, 0.035f + height * 0.70f);
        float z = Math.max(sceneProfile.flatHeight + 0.0005f, zBase + 0.0005f);
        addTopSurface(gx + spread, gy + spread * 0.65f,
                width + spread * 0.35f, depth + spread * 0.22f, z, 0x66000000, 1f);
    }

    private void updateMvpMatrix() {
        Matrix.setIdentityM(modelMatrix, 0);
        Matrix.rotateM(modelMatrix, 0, (float) Math.toDegrees(camYaw() + viewYaw), 0f, 1f, 0f);
        float authoredPitch = (camPitch() - CAMERA_PITCH_BASE) * CAMERA_PITCH_SCALE;
        Matrix.rotateM(modelMatrix, 0, (float) Math.toDegrees(authoredPitch + viewPitch), 1f, 0f, 0f);
        Matrix.setLookAtM(viewMatrix, 0,
                0f, -camDepthLift() * 7.2f, 35.8f,
                0f, 0f, 0f,
                0f, 1f, 0f);
        Matrix.multiplyMM(tempMatrix, 0, viewMatrix, 0, modelMatrix, 0);
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, tempMatrix, 0);
    }

    private void addVertex(float x, float y, float depth, float nx, float ny, float nz,
                           int argb, float shade) {
        int pass = currentPass < 0 || currentPass >= PASS_COUNT ? PASS_GEOMETRY : currentPass;
        if (emittingStatic) {
            int staticOffset = staticGeometry.reserve(pass);
            if (staticOffset < 0) {
                return;
            }
            writeVertex(staticGeometry.verticesFor(pass), staticOffset,
                    x, y, depth, nx, ny, nz, argb, shade);
            return;
        }
        int passVertexCount = passVertexCounts[pass];
        if (passVertexCount >= MAX_VERTICES) {
            return;
        }
        int offset = passVertexCount * FLOATS_PER_VERTEX;
        writeVertex(passVertices[pass], offset, x, y, depth, nx, ny, nz, argb, shade);
        passVertexCounts[pass] = passVertexCount + 1;
        vertexCount++;
    }

    private static void writeVertex(float[] vertices, int offset,
                                    float x, float y, float depth,
                                    float nx, float ny, float nz, int argb, float shade) {
        vertices[offset] = x;
        vertices[offset + 1] = y;
        vertices[offset + 2] = depth;
        vertices[offset + 3] = clamp(((argb >> 16) & 0xFF) / 255f * shade);
        vertices[offset + 4] = clamp(((argb >> 8) & 0xFF) / 255f * shade);
        vertices[offset + 5] = clamp((argb & 0xFF) / 255f * shade);
        vertices[offset + 6] = clamp(((argb >>> 24) & 0xFF) / 255f);
        vertices[offset + 7] = nx;
        vertices[offset + 8] = ny;
        vertices[offset + 9] = nz;
    }

    private void drawVertices() {
        GLES20.glUseProgram(program);
        updateMvpMatrix();
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvpMatrix, 0);
        GLES20.glUniformMatrix4fv(uModel, 1, false, modelMatrix, 0);

        uploadStaticGeometryIfNeeded();

        for (int pass = 0; pass < PASS_COUNT; pass++) {
            int staticCount = staticGeometry.isValid() ? staticPassCount[pass] : 0;
            int count = passVertexCounts[pass];
            if (staticCount <= 0 && count <= 0) {
                continue;
            }
            configureDepthForPass(pass);

            // Cached scenery goes down first: it is the order the placed models
            // were emitted in before caching, and blended fragments depend on it.
            if (staticCount > 0) {
                GLES30.glBindVertexArray(staticVao);
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, staticPassFirst[pass], staticCount);
            }
            if (count > 0) {
                GLES30.glBindVertexArray(vao);
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
                int floats = count * FLOATS_PER_VERTEX;
                vertexBuffer.clear();
                vertexBuffer.put(passVertices[pass], 0, floats);
                vertexBuffer.position(0);
                // Reallocating rather than updating in place lets the driver hand
                // back fresh storage instead of stalling on the in-flight draw.
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, floats * 4, vertexBuffer,
                        GLES30.GL_STREAM_DRAW);
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count);
            }
        }
        GLES30.glBindVertexArray(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);

        GLES20.glDepthMask(true);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    /**
     * Packs every pass's cached geometry into one buffer and uploads it once.
     * Runs only after a rebuild, so a steady scene never re-uploads scenery.
     */
    private void uploadStaticGeometryIfNeeded() {
        if (!staticUploadPending) {
            return;
        }
        staticUploadPending = false;
        int total = 0;
        for (int pass = 0; pass < PASS_COUNT; pass++) {
            staticPassFirst[pass] = total;
            staticPassCount[pass] = staticGeometry.countFor(pass);
            total += staticPassCount[pass];
        }
        if (total <= 0) {
            return;
        }
        vertexBuffer.clear();
        for (int pass = 0; pass < PASS_COUNT; pass++) {
            int count = staticPassCount[pass];
            if (count > 0) {
                vertexBuffer.put(staticGeometry.verticesFor(pass), 0, count * FLOATS_PER_VERTEX);
            }
        }
        vertexBuffer.position(0);
        GLES30.glBindVertexArray(staticVao);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, staticVbo);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, total * FLOATS_PER_VERTEX * 4,
                vertexBuffer, GLES30.GL_STATIC_DRAW);
        GLES30.glBindVertexArray(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    }

    private void configureDepthForPass(int pass) {
        // Sprites used to run with depth test and depth write both off, which is
        // why they floated over everything regardless of what was in front.
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthFunc(GLES20.GL_LEQUAL);
        // Ink is per-pixel detail sitting just above the tile it decorates. It
        // must be occluded by geometry, but must not write depth or it would
        // occlude sprites standing on the same tile.
        GLES20.glDepthMask(pass != PASS_INK);
    }

    private static int alpha(int argb) {
        return (argb >>> 24) & 0xFF;
    }

    private static float luma(int argb) {
        float r = ((argb >> 16) & 0xFF) / 255f;
        float g = ((argb >> 8) & 0xFF) / 255f;
        float b = (argb & 0xFF) / 255f;
        return r * 0.299f + g * 0.587f + b * 0.114f;
    }

    private static int shadeColor(int argb, float rgb, float alpha) {
        int r = Math.round(Math.min(255, ((argb >> 16) & 0xFF) * rgb));
        int g = Math.round(Math.min(255, ((argb >> 8) & 0xFF) * rgb));
        int b = Math.round(Math.min(255, (argb & 0xFF) * rgb));
        int a = Math.round(Math.min(255, ((argb >>> 24) & 0xFF) * alpha));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static float clampValue(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean setContains(Set<Integer> values, int tileId) {
        return values.contains(TILE_BOXES[tileId & 0xFF]);
    }

    private static Float mapGet(Map<Integer, Float> values, int tileId) {
        return values.get(TILE_BOXES[tileId & 0xFF]);
    }


    /**
     * One buffer, reused for every pass. The old path handed a client-side
     * FloatBuffer to glVertexAttribPointer each pass, so the driver had to copy
     * the whole vertex stream on every draw call.
     */
    private void createVertexBuffer() {
        int[] ids = new int[1];
        GLES30.glGenBuffers(1, ids, 0);
        vbo = ids[0];
        GLES30.glGenVertexArrays(1, ids, 0);
        vao = ids[0];
        bindVertexLayout(vao, vbo, MAX_FLOATS * 4, GLES30.GL_STREAM_DRAW);

        // A second buffer for authored scenery. It keeps its own storage so a
        // steady scene never re-uploads it, and STATIC_DRAW tells the driver so.
        GLES30.glGenBuffers(1, ids, 0);
        staticVbo = ids[0];
        GLES30.glGenVertexArrays(1, ids, 0);
        staticVao = ids[0];
        bindVertexLayout(staticVao, staticVbo,
                StaticGeometryCache.MAX_VERTICES_PER_PASS * FLOATS_PER_VERTEX * 4,
                GLES30.GL_STATIC_DRAW);

        // The cached scenery cannot survive a context loss; force a rebuild.
        staticGeometry.invalidate();
        staticUploadPending = false;
    }

    private void bindVertexLayout(int vertexArray, int buffer, int sizeBytes, int usage) {
        GLES30.glBindVertexArray(vertexArray);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, sizeBytes, null, usage);

        int stride = FLOATS_PER_VERTEX * 4;
        GLES30.glVertexAttribPointer(aPosition, 3, GLES30.GL_FLOAT, false, stride, 0);
        GLES30.glEnableVertexAttribArray(aPosition);
        GLES30.glVertexAttribPointer(aColor, 4, GLES30.GL_FLOAT, false, stride, 3 * 4);
        GLES30.glEnableVertexAttribArray(aColor);
        GLES30.glVertexAttribPointer(aNormal, 3, GLES30.GL_FLOAT, false, stride, 7 * 4);
        GLES30.glEnableVertexAttribArray(aNormal);

        GLES30.glBindVertexArray(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    }

    private static int createProgram(String vertexSource, String fragmentSource) {
        int vertex = compile(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fragment = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vertex);
        GLES20.glAttachShader(program, fragment);
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Program link failed: " + GLES20.glGetProgramInfoLog(program));
        }
        return program;
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed: " + GLES20.glGetShaderInfoLog(shader));
        }
        return shader;
    }
}
