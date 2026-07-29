package com.voxelboy;

final class NativeEmulator implements AutoCloseable {
    static final int FRAME_WIDTH = 160;
    static final int FRAME_HEIGHT = 144;
    static final int SCENE_TILES_WIDE = 20;
    static final int SCENE_TILES_HIGH = 18;
    static final int SCENE_HEADER_INTS = 13;
    static final int SCENE_TILE_INTS = 6;

    /** Bits in a tile's flags int (index 5 of its record). */
    static final int TILE_FLAG_WINDOW = 1;
    static final int TILE_FLAG_BG_ENABLED = 1 << 1;
    static final int SCENE_SPRITE_COUNT = 40;
    static final int SCENE_SPRITE_INTS = 132;

    /**
     * Registers as they stood at the start of each visible scanline. Games change
     * LCDC/SCX/SCY/WX/WY mid-frame constantly (status bars, raster splits,
     * parallax), so one sample per frame cannot describe the screen.
     */
    static final int SCENE_LINE_COUNT = 144;
    static final int SCENE_LINE_INTS = 9;
    static final int SCENE_LINE_OFFSET = SCENE_HEADER_INTS
            + SCENE_TILES_WIDE * SCENE_TILES_HIGH * SCENE_TILE_INTS
            + SCENE_SPRITE_COUNT * SCENE_SPRITE_INTS;
    static final int SCENE_INT_COUNT = SCENE_LINE_OFFSET
            + SCENE_LINE_COUNT * SCENE_LINE_INTS;

    /** Offsets within one scanline's register snapshot. */
    static final int LINE_LCDC = 0;
    static final int LINE_SCX = 1;
    static final int LINE_SCY = 2;
    static final int LINE_WX = 3;
    static final int LINE_WY = 4;
    static final int LINE_BGP = 5;
    static final int LINE_OBP0 = 6;
    static final int LINE_OBP1 = 7;
    static final int LINE_WINDOW_LINE = 8;
    // Bit order matches SameBoy's GB_key_mask_t, so the mask is passed through unchanged.
    static final int BUTTON_RIGHT = 1;
    static final int BUTTON_LEFT = 1 << 1;
    static final int BUTTON_UP = 1 << 2;
    static final int BUTTON_DOWN = 1 << 3;
    static final int BUTTON_A = 1 << 4;
    static final int BUTTON_B = 1 << 5;
    static final int BUTTON_SELECT = 1 << 6;
    static final int BUTTON_START = 1 << 7;

    static final int BOOT_ROM_DMG = 0;
    static final int BOOT_ROM_CGB = 1;

    private long handle;

    static {
        System.loadLibrary("voxelboy");
    }

    NativeEmulator() {
        handle = nativeCreate();
        if (handle == 0L) {
            throw new IllegalStateException("Failed to create emulator");
        }
    }

    /** Must be called before {@link #loadRom}; the core requires a boot ROM to start. */
    synchronized void setBootRom(int type, byte[] data) {
        ensureOpen();
        if (data != null && data.length > 0) {
            nativeSetBootRom(handle, type, data);
        }
    }

    synchronized boolean loadRom(byte[] rom, boolean forceDmg, String savePath) {
        ensureOpen();
        return nativeLoadRom(handle, rom, forceDmg, savePath);
    }

    synchronized boolean isRomLoaded() {
        ensureOpen();
        return nativeIsRomLoaded(handle);
    }

    synchronized void setButtons(int buttonMask) {
        ensureOpen();
        nativeSetButtons(handle, buttonMask);
    }

    synchronized int stepFrame(int[] pixels, short[] audio) {
        ensureOpen();
        if (pixels.length < FRAME_WIDTH * FRAME_HEIGHT) {
            throw new IllegalArgumentException("Frame buffer too small");
        }
        if (audio == null || audio.length < 4096) {
            throw new IllegalArgumentException("Audio buffer too small");
        }
        return nativeStepFrame(handle, pixels, audio);
    }

    synchronized void fillSceneData(int[] sceneData) {
        ensureOpen();
        if (sceneData.length < SCENE_INT_COUNT) {
            throw new IllegalArgumentException("Scene buffer too small");
        }
        nativeFillSceneData(handle, sceneData);
    }

    synchronized void saveRam() {
        ensureOpen();
        nativeSaveRam(handle);
    }

    synchronized boolean saveState(String statePath) {
        ensureOpen();
        return nativeSaveState(handle, statePath);
    }

    synchronized boolean loadState(String statePath) {
        ensureOpen();
        return nativeLoadState(handle, statePath);
    }

    @Override
    public synchronized void close() {
        long current = handle;
        handle = 0L;
        if (current != 0L) {
            nativeDestroy(current);
        }
    }

    private void ensureOpen() {
        if (handle == 0L) {
            throw new IllegalStateException("Emulator is closed");
        }
    }

    private static native long nativeCreate();
    private static native void nativeDestroy(long handle);
    private static native void nativeSetBootRom(long handle, int type, byte[] data);
    private static native boolean nativeLoadRom(long handle, byte[] rom, boolean forceDmg, String savePath);
    private static native boolean nativeIsRomLoaded(long handle);
    private static native void nativeSetButtons(long handle, int buttonMask);
    private static native int nativeStepFrame(long handle, int[] pixels, short[] audio);
    private static native void nativeFillSceneData(long handle, int[] sceneData);
    private static native void nativeSaveRam(long handle);
    private static native boolean nativeSaveState(long handle, String statePath);
    private static native boolean nativeLoadState(long handle, String statePath);
}
