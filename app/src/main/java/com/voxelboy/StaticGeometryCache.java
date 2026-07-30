package com.voxelboy;

import java.util.Arrays;

/**
 * Holds authored geometry that does not change from frame to frame, keyed on the
 * inputs that actually determine it.
 *
 * <p>Placed models - a game's well frame, HUD backplate, foreground rails - are
 * rebuilt and re-uploaded every frame by a naive renderer even though nothing
 * about them depends on the emulated frame. They depend only on the profile, on
 * which named state is active (which selects both the enabled model list and the
 * camera scale/offset/skew baked into vertex positions), on the pan offset, and
 * on the viewport.
 *
 * <p>Deliberately excluded from the key: camera yaw and pitch, and depth lift.
 * Those reach the screen through the MVP and view matrices, not through vertex
 * data, so rotating the scene must not discard the cache.
 *
 * <p>This class is pure Java on purpose. The renderer cannot be exercised on the
 * JVM, so the decision of *when* to rebuild lives here where it can be tested.
 * Storage is allocated lazily per pass, because in practice only a couple of
 * passes ever receive static geometry.
 */
final class StaticGeometryCache {
    /**
     * Vertices one pass may hold. Authored frames are a few dozen parts; this is
     * generous. Overflow disables the cache rather than dropping geometry, so a
     * profile that outgrows it still renders correctly, just without the reuse.
     */
    static final int MAX_VERTICES_PER_PASS = 32768;

    private final int passCount;
    private final int floatsPerVertex;
    private final float[][] vertices;
    private final int[] counts;

    private boolean valid;
    private boolean overflowed;
    private int rebuildCount;

    // Key of the geometry currently held.
    private int profileGeneration = -1;
    private String stateName = null;
    private int viewportWidth = -1;
    private int viewportHeight = -1;
    private float viewOffsetX = Float.NaN;
    private float viewOffsetY = Float.NaN;

    StaticGeometryCache(int passCount, int floatsPerVertex) {
        this.passCount = passCount;
        this.floatsPerVertex = floatsPerVertex;
        this.vertices = new float[passCount][];
        this.counts = new int[passCount];
    }

    /**
     * Whether the held geometry still describes these inputs. A cache that has
     * overflowed never reports a hit, so its consumer keeps emitting normally.
     */
    boolean matches(int profileGeneration, String stateName,
                    int viewportWidth, int viewportHeight,
                    float viewOffsetX, float viewOffsetY) {
        return valid
                && !overflowed
                && this.profileGeneration == profileGeneration
                && this.viewportWidth == viewportWidth
                && this.viewportHeight == viewportHeight
                // Compared bitwise: these are copied verbatim, never arithmetic
                // results, so an exact comparison is what "unchanged" means.
                && Float.compare(this.viewOffsetX, viewOffsetX) == 0
                && Float.compare(this.viewOffsetY, viewOffsetY) == 0
                && (this.stateName == null ? stateName == null
                        : this.stateName.equals(stateName));
    }

    /** Clears the held geometry and records the key it is about to be built for. */
    void beginRebuild(int profileGeneration, String stateName,
                      int viewportWidth, int viewportHeight,
                      float viewOffsetX, float viewOffsetY) {
        this.profileGeneration = profileGeneration;
        this.stateName = stateName;
        this.viewportWidth = viewportWidth;
        this.viewportHeight = viewportHeight;
        this.viewOffsetX = viewOffsetX;
        this.viewOffsetY = viewOffsetY;
        Arrays.fill(counts, 0);
        valid = false;
        overflowed = false;
        rebuildCount++;
    }

    /** Marks the geometry built for the key given to {@link #beginRebuild}. */
    void endRebuild() {
        valid = !overflowed;
    }

    /**
     * Reserves room for one vertex in a pass and returns its float offset, or
     * -1 when the pass is full. A full pass sets the overflow flag, which keeps
     * the cache from ever being treated as a hit.
     */
    int reserve(int pass) {
        if (pass < 0 || pass >= passCount) {
            return -1;
        }
        if (counts[pass] >= MAX_VERTICES_PER_PASS) {
            overflowed = true;
            return -1;
        }
        float[] storage = vertices[pass];
        if (storage == null) {
            storage = new float[MAX_VERTICES_PER_PASS * floatsPerVertex];
            vertices[pass] = storage;
        }
        return counts[pass]++ * floatsPerVertex;
    }

    float[] verticesFor(int pass) {
        return vertices[pass];
    }

    int countFor(int pass) {
        return counts[pass];
    }

    int totalVertices() {
        int total = 0;
        for (int i = 0; i < passCount; i++) {
            total += counts[i];
        }
        return total;
    }

    boolean isValid() {
        return valid;
    }

    boolean hasOverflowed() {
        return overflowed;
    }

    /** How many times geometry has been built. The instrumentation for reuse. */
    int rebuildCount() {
        return rebuildCount;
    }

    /** Drops the geometry without forgetting how many rebuilds have happened. */
    void invalidate() {
        valid = false;
        overflowed = false;
        Arrays.fill(counts, 0);
        profileGeneration = -1;
        stateName = null;
        viewportWidth = -1;
        viewportHeight = -1;
        viewOffsetX = Float.NaN;
        viewOffsetY = Float.NaN;
    }
}
