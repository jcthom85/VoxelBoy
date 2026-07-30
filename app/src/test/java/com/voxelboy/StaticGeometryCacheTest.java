package com.voxelboy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The rule for when authored scenery may be reused.
 *
 * <p>The renderer cannot run on the JVM, so the decision this class encodes -
 * rebuild or reuse - is pinned here rather than in the renderer. A cache that
 * reuses too eagerly shows stale scenery; one that rebuilds too eagerly is the
 * per-frame cost the cache exists to remove.
 */
public class StaticGeometryCacheTest {

    private static final int PASSES = 5;
    private static final int FLOATS = 10;

    private static StaticGeometryCache cache() {
        return new StaticGeometryCache(PASSES, FLOATS);
    }

    /** Fills a pass with n vertices, as the renderer's emitters would. */
    private static void emit(StaticGeometryCache cache, int pass, int vertices) {
        for (int i = 0; i < vertices; i++) {
            int offset = cache.reserve(pass);
            assertTrue("reserve must succeed", offset >= 0);
            cache.verticesFor(pass)[offset] = i;
        }
    }

    private static StaticGeometryCache built() {
        StaticGeometryCache cache = cache();
        cache.beginRebuild(1, "gameplay", 1080, 2400, 0f, 0f);
        emit(cache, 1, 12);
        emit(cache, 4, 6);
        cache.endRebuild();
        return cache;
    }

    // --- reuse ------------------------------------------------------------

    @Test
    public void identicalInputsReuseTheGeometry() {
        StaticGeometryCache cache = built();
        assertTrue(cache.isValid());
        assertEquals(1, cache.rebuildCount());

        // Sixty frames of an unchanged scene must not rebuild once.
        for (int frame = 0; frame < 60; frame++) {
            assertTrue(cache.matches(1, "gameplay", 1080, 2400, 0f, 0f));
        }
        assertEquals("a steady scene must never rebuild", 1, cache.rebuildCount());
        assertEquals(12, cache.countFor(1));
        assertEquals(6, cache.countFor(4));
        assertEquals(18, cache.totalVertices());
    }

    @Test
    public void geometryIsRetainedVerbatimBetweenFrames() {
        StaticGeometryCache cache = built();
        float[] pass = cache.verticesFor(1);
        assertNotNull(pass);
        for (int i = 0; i < 12; i++) {
            assertEquals(i, pass[i * FLOATS], 1e-6f);
        }
    }

    // --- invalidation -----------------------------------------------------

    @Test
    public void profileChangeInvalidates() {
        assertFalse(built().matches(2, "gameplay", 1080, 2400, 0f, 0f));
    }

    @Test
    public void stateChangeInvalidates() {
        // A state selects both the enabled placed models and the camera scale
        // and offsets baked into vertex positions.
        assertFalse(built().matches(1, "pause", 1080, 2400, 0f, 0f));
        assertFalse(built().matches(1, "", 1080, 2400, 0f, 0f));
        assertFalse(built().matches(1, null, 1080, 2400, 0f, 0f));
    }

    @Test
    public void viewportChangeInvalidates() {
        assertFalse(built().matches(1, "gameplay", 1080, 1920, 0f, 0f));
        assertFalse(built().matches(1, "gameplay", 720, 2400, 0f, 0f));
    }

    @Test
    public void panChangeInvalidates() {
        // Pan is added to vertex positions, not carried in the MVP matrix.
        assertFalse(built().matches(1, "gameplay", 1080, 2400, 0.05f, 0f));
        assertFalse(built().matches(1, "gameplay", 1080, 2400, 0f, -0.05f));
    }

    @Test
    public void explicitInvalidateForcesARebuild() {
        StaticGeometryCache cache = built();
        cache.invalidate();
        assertFalse(cache.isValid());
        assertFalse(cache.matches(1, "gameplay", 1080, 2400, 0f, 0f));
        assertEquals("invalidate must not lose the rebuild tally", 1, cache.rebuildCount());
        assertEquals(0, cache.totalVertices());
    }

    @Test
    public void rebuildReplacesRatherThanAppends() {
        StaticGeometryCache cache = built();
        cache.beginRebuild(2, "pause", 1080, 2400, 0f, 0f);
        emit(cache, 1, 3);
        cache.endRebuild();

        assertEquals("counts must reset, not accumulate", 3, cache.countFor(1));
        assertEquals("a pass not re-emitted must be empty", 0, cache.countFor(4));
        assertEquals(2, cache.rebuildCount());
        assertTrue(cache.matches(2, "pause", 1080, 2400, 0f, 0f));
    }

    @Test
    public void aFreshCacheNeverMatches() {
        assertFalse(cache().matches(0, "", 0, 0, 0f, 0f));
        assertFalse(cache().isValid());
        assertEquals(0, cache().rebuildCount());
    }

    @Test
    public void unfinishedRebuildIsNotUsable() {
        StaticGeometryCache cache = cache();
        cache.beginRebuild(1, "gameplay", 1080, 2400, 0f, 0f);
        emit(cache, 1, 4);
        // endRebuild not called: a half-built cache must not be drawn.
        assertFalse(cache.isValid());
        assertFalse(cache.matches(1, "gameplay", 1080, 2400, 0f, 0f));
    }

    // --- overflow ---------------------------------------------------------

    @Test
    public void overflowDisablesReuseInsteadOfDroppingGeometry() {
        StaticGeometryCache cache = cache();
        cache.beginRebuild(1, "gameplay", 1080, 2400, 0f, 0f);
        for (int i = 0; i < StaticGeometryCache.MAX_VERTICES_PER_PASS; i++) {
            assertTrue(cache.reserve(1) >= 0);
        }
        assertEquals("the pass is full", -1, cache.reserve(1));
        assertTrue(cache.hasOverflowed());
        cache.endRebuild();

        // The renderer keys off this to fall back to emitting every frame.
        assertFalse(cache.isValid());
        assertFalse(cache.matches(1, "gameplay", 1080, 2400, 0f, 0f));
    }

    @Test
    public void reserveRejectsPassesOutsideTheRange() {
        StaticGeometryCache cache = cache();
        cache.beginRebuild(1, "gameplay", 1080, 2400, 0f, 0f);
        assertEquals(-1, cache.reserve(-1));
        assertEquals(-1, cache.reserve(PASSES));
        assertFalse("an out-of-range pass is a caller bug, not an overflow",
                cache.hasOverflowed());
    }

    // --- allocation -------------------------------------------------------

    @Test
    public void storageIsAllocatedOnlyForPassesThatAreUsed() {
        StaticGeometryCache cache = built();
        assertNotNull(cache.verticesFor(1));
        assertNotNull(cache.verticesFor(4));
        // Most passes never receive authored scenery; they must not reserve
        // megabytes of float storage for nothing.
        for (int pass : new int[] {0, 2, 3}) {
            org.junit.Assert.assertNull(cache.verticesFor(pass));
        }
    }

    @Test
    public void repeatedRebuildsReuseTheSameStorage() {
        StaticGeometryCache cache = built();
        float[] first = cache.verticesFor(1);
        cache.beginRebuild(2, "pause", 1080, 2400, 0f, 0f);
        emit(cache, 1, 5);
        cache.endRebuild();
        assertTrue("rebuilding must not reallocate", first == cache.verticesFor(1));
    }
}
