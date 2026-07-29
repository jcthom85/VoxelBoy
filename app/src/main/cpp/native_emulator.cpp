#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#include "gb.h"

namespace {

constexpr int kFrameWidth = 160;
constexpr int kFrameHeight = 144;
constexpr int kPixelCount = kFrameWidth * kFrameHeight;
constexpr int kSceneHeaderInts = 13;
constexpr int kSceneTilesWide = 20;
constexpr int kSceneTilesHigh = 18;
constexpr int kSceneTileInts = 7;

// Canonical tile identity, packed as (bank << 12) | (palette << 9) | index.
// A raw tile id is not an identity: LCDC.4 selects signed or unsigned tile-data
// addressing, so id 0x00 is a different tile in each mode, and on CGB the same
// id in VRAM bank 1 or under a different palette is different graphics too.
// The index is the 16-byte tile slot from 0x8000, so it spans 0..383.
constexpr int kTileIndexCount = 384;
constexpr int kTileKeyPaletteShift = 9;
constexpr int kTileKeyBankShift = 12;

// Bits in a tile's flags int (index 5).
constexpr int kTileFlagWindow = 1 << 0;   // resolved from the window map, not BG
constexpr int kTileFlagBgEnabled = 1 << 1;// LCDC.0 - on DMG, clear means BG/window are blank
constexpr int kSceneSpriteCount = 40;
constexpr int kSceneSpriteInts = 132;

// Per-scanline register snapshot. Games change LCDC/SCX/SCY/WX/WY mid-frame far
// too often for a single end-of-frame sample to describe the screen: status
// bars, raster splits and parallax all depend on it.
constexpr int kSceneLineCount = 144;
constexpr int kSceneLineInts = 9;  // LCDC, SCX, SCY, WX, WY, BGP, OBP0, OBP1, windowLine
constexpr int kSceneLineOffset = kSceneHeaderInts
        + (kSceneTilesWide * kSceneTilesHigh * kSceneTileInts)
        + (kSceneSpriteCount * kSceneSpriteInts);
constexpr int kSceneIntCount = kSceneLineOffset + (kSceneLineCount * kSceneLineInts);

// Indices into a line's register snapshot.
enum {
    kLineLcdc = 0,
    kLineScx,
    kLineScy,
    kLineWx,
    kLineWy,
    kLineBgp,
    kLineObp0,
    kLineObp1,
    kLineWindowLine,
};

constexpr int kSampleRate = 44100;
// Interleaved stereo shorts, drained by nativeStepFrame. One frame at 59.73 Hz
// is ~1476 shorts, so this has generous headroom.
constexpr size_t kAudioCapacityShorts = 4096;

constexpr int kVramBankSize = 0x2000;

// SameBoy's GB_key_mask_t has the same bit order as NativeEmulator's BUTTON_*
// constants (RIGHT, LEFT, UP, DOWN, A, B, SELECT, START in bits 0..7), so the
// Java mask is passed through unchanged.
constexpr int kButtonMaskAll = 0xFF;

struct Emulator {
    GB_gameboy_t* gb = nullptr;
    std::vector<uint32_t> frameArgb;
    std::vector<jint> sceneInts;
    // Registers as they stood at the start of each visible scanline, captured
    // live because they are gone by the time the frame ends.
    uint8_t lineRegs[kSceneLineCount][kSceneLineInts] = {};
    int windowLineCounter = 0;
    std::vector<int16_t> audio;
    size_t audioCount = 0;
    std::vector<uint8_t> bootRomDmg;
    std::vector<uint8_t> bootRomCgb;
    std::string savePath;
    uint32_t frameCounter = 0;
    int buttons = 0;
    bool loaded = false;

    Emulator();
    ~Emulator();

    Emulator(const Emulator&) = delete;
    Emulator& operator=(const Emulator&) = delete;
};

Emulator* fromHandle(jlong handle) {
    return reinterpret_cast<Emulator*>(handle);
}

Emulator* emulatorFor(GB_gameboy_t* gb) {
    return gb == nullptr ? nullptr : static_cast<Emulator*>(GB_get_user_data(gb));
}

uint32_t rgbEncode(GB_gameboy_t*, uint8_t r, uint8_t g, uint8_t b) {
    return 0xFF000000u | (static_cast<uint32_t>(r) << 16)
           | (static_cast<uint32_t>(g) << 8) | static_cast<uint32_t>(b);
}

void audioCallback(GB_gameboy_t* gb, GB_sample_t* sample) {
    Emulator* emulator = emulatorFor(gb);
    if (emulator == nullptr || sample == nullptr) {
        return;
    }
    if (emulator->audioCount + 2 > emulator->audio.size()) {
        return;
    }
    emulator->audio[emulator->audioCount++] = sample->left;
    emulator->audio[emulator->audioCount++] = sample->right;
}

// Fires at the start of every line, before it is drawn, so these are the
// register values that line is actually fetched with.
void lcdLineCallback(GB_gameboy_t* gb, uint8_t line) {
    Emulator* emulator = emulatorFor(gb);
    if (emulator == nullptr) {
        return;
    }
    if (line == 0) {
        emulator->windowLineCounter = 0;
    }
    if (line >= kSceneLineCount) {
        return;
    }
    const uint8_t* io = static_cast<const uint8_t*>(
            GB_get_direct_access(gb, GB_DIRECT_ACCESS_IO, nullptr, nullptr));
    if (io == nullptr) {
        return;
    }
    uint8_t* regs = emulator->lineRegs[line];
    regs[kLineLcdc] = io[GB_IO_LCDC];
    regs[kLineScx] = io[GB_IO_SCX];
    regs[kLineScy] = io[GB_IO_SCY];
    regs[kLineWx] = io[GB_IO_WX];
    regs[kLineWy] = io[GB_IO_WY];
    regs[kLineBgp] = io[GB_IO_BGP];
    regs[kLineObp0] = io[GB_IO_OBP0];
    regs[kLineObp1] = io[GB_IO_OBP1];

    // The window has its own line counter that only advances on lines where the
    // window is actually shown, which is why "screenY - WY" is wrong whenever a
    // game toggles the window mid-frame.
    bool windowShown = (regs[kLineLcdc] & 0x20) != 0
            && line >= regs[kLineWy]
            && regs[kLineWx] <= 166;
    regs[kLineWindowLine] = static_cast<uint8_t>(emulator->windowLineCounter);
    if (windowShown) {
        emulator->windowLineCounter++;
    }
}

void bootRomCallback(GB_gameboy_t* gb, GB_boot_rom_t type) {
    Emulator* emulator = emulatorFor(gb);
    if (emulator == nullptr) {
        return;
    }
    const std::vector<uint8_t>* rom = nullptr;
    switch (type) {
        case GB_BOOT_ROM_DMG:
        case GB_BOOT_ROM_MGB:
            rom = &emulator->bootRomDmg;
            break;
        case GB_BOOT_ROM_CGB_0:
        case GB_BOOT_ROM_CGB:
        case GB_BOOT_ROM_CGB_E:
        case GB_BOOT_ROM_AGB_0:
        case GB_BOOT_ROM_AGB:
            rom = &emulator->bootRomCgb;
            break;
        default:
            // SGB models are never selected by VoxelBoy.
            return;
    }
    if (rom != nullptr && !rom->empty()) {
        GB_load_boot_rom_from_buffer(gb, rom->data(), rom->size());
    }
}

Emulator::Emulator()
        : frameArgb(kPixelCount),
          sceneInts(kSceneIntCount),
          audio(kAudioCapacityShorts) {
    gb = GB_alloc();
    GB_init(gb, GB_MODEL_CGB_E);
    GB_set_user_data(gb, this);
    GB_set_boot_rom_load_callback(gb, bootRomCallback);
    GB_set_lcd_line_callback(gb, lcdLineCallback);
    GB_set_rgb_encode_callback(gb, rgbEncode);
    GB_set_pixels_output(gb, frameArgb.data());
    GB_apu_set_sample_callback(gb, audioCallback);
    GB_set_sample_rate(gb, kSampleRate);
    GB_set_palette(gb, &GB_PALETTE_DMG);
    GB_set_border_mode(gb, GB_BORDER_NEVER);
}

Emulator::~Emulator() {
    if (gb != nullptr) {
        // GB_dealloc calls GB_free internally when the instance is inited.
        GB_dealloc(gb);
        gb = nullptr;
    }
}

uint32_t averageTileArgb(const Emulator& emulator, int tileX, int tileY) {
    int r = 0;
    int g = 0;
    int b = 0;
    int count = 0;
    for (int py = 0; py < 8; ++py) {
        int y = tileY * 8 + py;
        if (y < 0 || y >= kFrameHeight) {
            continue;
        }
        for (int px = 0; px < 8; ++px) {
            int x = tileX * 8 + px;
            if (x < 0 || x >= kFrameWidth) {
                continue;
            }
            uint32_t argb = emulator.frameArgb[y * kFrameWidth + x];
            r += static_cast<int>((argb >> 16) & 0xFF);
            g += static_cast<int>((argb >> 8) & 0xFF);
            b += static_cast<int>(argb & 0xFF);
            count++;
        }
    }
    if (count == 0) {
        return 0xFF000000u;
    }
    return 0xFF000000u | (static_cast<uint32_t>(r / count) << 16)
            | (static_cast<uint32_t>(g / count) << 8) | static_cast<uint32_t>(b / count);
}

// DMG shade s (0 = lightest) maps to GB_palette_t::colors[3 - s].
uint32_t dmgShadeArgb(const GB_palette_t& palette, int shade) {
    const auto& color = palette.colors[3 - (shade & 0x03)];
    return rgbEncode(nullptr, color.r, color.g, color.b);
}

uint32_t cgbPaletteArgb(GB_gameboy_t* gb, const uint8_t* paletteData, int paletteIndex, int shade) {
    int offset = (paletteIndex & 0x07) * 8 + (shade & 0x03) * 2;
    uint16_t color15 = static_cast<uint16_t>(paletteData[offset] | (paletteData[offset + 1] << 8));
    return GB_convert_rgb15(gb, color15, false);
}

void applyButtons(Emulator& emulator, int nextMask) {
    int bounded = nextMask & kButtonMaskAll;
    if (emulator.buttons == bounded) {
        return;
    }
    emulator.buttons = bounded;
    GB_set_key_mask(emulator.gb, static_cast<GB_key_mask_t>(bounded));
}

void saveBatteryIfDirty(Emulator& emulator) {
    if (!emulator.loaded || emulator.savePath.empty()) {
        return;
    }
    if (GB_save_battery_size(emulator.gb) <= 0) {
        return;
    }
    GB_save_battery(emulator.gb, emulator.savePath.c_str());
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_voxelboy_NativeEmulator_nativeCreate(JNIEnv*, jclass) {
    return reinterpret_cast<jlong>(new Emulator());
}

extern "C" JNIEXPORT void JNICALL
Java_com_voxelboy_NativeEmulator_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    Emulator* emulator = fromHandle(handle);
    if (emulator != nullptr) {
        saveBatteryIfDirty(*emulator);
    }
    delete emulator;
}

extern "C" JNIEXPORT void JNICALL
Java_com_voxelboy_NativeEmulator_nativeSetBootRom(JNIEnv* env, jclass, jlong handle,
                                                   jint type, jbyteArray data) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || data == nullptr) {
        return;
    }
    jsize size = env->GetArrayLength(data);
    if (size <= 0) {
        return;
    }
    std::vector<uint8_t>& target = type == 0 ? emulator->bootRomDmg : emulator->bootRomCgb;
    target.resize(static_cast<size_t>(size));
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(target.data()));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_voxelboy_NativeEmulator_nativeLoadRom(JNIEnv* env, jclass, jlong handle, jbyteArray romBytes,
                                               jboolean forceDmg, jstring savePath) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || romBytes == nullptr) {
        return JNI_FALSE;
    }

    saveBatteryIfDirty(*emulator);

    jsize size = env->GetArrayLength(romBytes);
    if (size <= 0) {
        return JNI_FALSE;
    }

    std::vector<uint8_t> rom(static_cast<size_t>(size));
    env->GetByteArrayRegion(romBytes, 0, size, reinterpret_cast<jbyte*>(rom.data()));

    const char* save_path = savePath != nullptr ? env->GetStringUTFChars(savePath, nullptr) : nullptr;
    emulator->savePath = save_path != nullptr ? save_path : "";
    if (save_path != nullptr) {
        env->ReleaseStringUTFChars(savePath, save_path);
    }

    GB_load_rom_from_buffer(emulator->gb, rom.data(), static_cast<size_t>(size));
    // Reset after the ROM is in place; the boot ROM callback fires from here.
    GB_switch_model_and_reset(emulator->gb, forceDmg == JNI_TRUE ? GB_MODEL_DMG_B : GB_MODEL_CGB_E);

    emulator->loaded = true;
    if (!emulator->savePath.empty() && GB_save_battery_size(emulator->gb) > 0) {
        GB_load_battery(emulator->gb, emulator->savePath.c_str());
    }

    emulator->frameCounter = 0;
    emulator->audioCount = 0;
    emulator->windowLineCounter = 0;
    std::memset(emulator->lineRegs, 0, sizeof(emulator->lineRegs));
    emulator->buttons = -1;
    applyButtons(*emulator, 0);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_voxelboy_NativeEmulator_nativeIsRomLoaded(JNIEnv*, jclass, jlong handle) {
    Emulator* emulator = fromHandle(handle);
    return emulator != nullptr && emulator->loaded ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_voxelboy_NativeEmulator_nativeSetButtons(JNIEnv*, jclass, jlong handle, jint buttonMask) {
    Emulator* emulator = fromHandle(handle);
    if (emulator != nullptr && emulator->loaded) {
        applyButtons(*emulator, buttonMask);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_voxelboy_NativeEmulator_nativeStepFrame(JNIEnv* env, jclass, jlong handle,
                                                  jintArray pixels, jshortArray audio) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || pixels == nullptr || audio == nullptr || !emulator->loaded) {
        return 0;
    }

    jsize pixelCount = env->GetArrayLength(pixels);
    jsize audioCapacity = env->GetArrayLength(audio);
    if (pixelCount < kPixelCount || audioCapacity < static_cast<jsize>(emulator->audio.size())) {
        return 0;
    }

    emulator->audioCount = 0;
    GB_run_frame(emulator->gb);
    emulator->frameCounter++;

    env->SetIntArrayRegion(pixels, 0, kPixelCount,
                           reinterpret_cast<const jint*>(emulator->frameArgb.data()));

    int boundedSampleCount = static_cast<int>(
            std::min(emulator->audioCount, emulator->audio.size()));
    if (boundedSampleCount > 0) {
        env->SetShortArrayRegion(audio, 0, boundedSampleCount,
                reinterpret_cast<const jshort*>(emulator->audio.data()));
    }
    return boundedSampleCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_voxelboy_NativeEmulator_nativeFillSceneData(JNIEnv* env, jclass, jlong handle, jintArray sceneData) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || sceneData == nullptr || !emulator->loaded) {
        return;
    }
    jsize dataCount = env->GetArrayLength(sceneData);
    if (dataCount < kSceneIntCount) {
        return;
    }
    jint* out = emulator->sceneInts.data();
    GB_gameboy_t* gb = emulator->gb;

    size_t vramSize = 0;
    uint16_t vramBank = 0;
    const uint8_t* vram = static_cast<const uint8_t*>(
            GB_get_direct_access(gb, GB_DIRECT_ACCESS_VRAM, &vramSize, &vramBank));
    const uint8_t* oam = static_cast<const uint8_t*>(
            GB_get_direct_access(gb, GB_DIRECT_ACCESS_OAM, nullptr, nullptr));
    const uint8_t* io = static_cast<const uint8_t*>(
            GB_get_direct_access(gb, GB_DIRECT_ACCESS_IO, nullptr, nullptr));
    const uint8_t* objPalettes = static_cast<const uint8_t*>(
            GB_get_direct_access(gb, GB_DIRECT_ACCESS_OBP, nullptr, nullptr));
    if (vram == nullptr || oam == nullptr || io == nullptr) {
        return;
    }
    bool hasBank1 = vramSize >= static_cast<size_t>(kVramBankSize) * 2;

    uint8_t lcdc = io[GB_IO_LCDC];
    uint8_t scy = io[GB_IO_SCY];
    uint8_t scx = io[GB_IO_SCX];
    uint8_t ly = io[GB_IO_LY];
    uint8_t wy = io[GB_IO_WY];
    uint8_t wx = io[GB_IO_WX];
    bool cgb = GB_is_cgb_in_cgb_mode(gb);
    int bgMapBase = (lcdc & 0x08) != 0 ? 0x9C00 : 0x9800;

    out[0] = 1;
    out[1] = cgb ? 1 : 0;
    out[2] = lcdc;
    out[3] = scx;
    out[4] = scy;
    out[5] = wx;
    out[6] = wy;
    out[7] = ly;
    out[8] = bgMapBase;
    out[9] = vramBank;
    out[10] = kSceneTilesWide;
    out[11] = kSceneTilesHigh;
    out[12] = static_cast<jint>(emulator->frameCounter);

    int offset = kSceneHeaderInts;
    for (int ty = 0; ty < kSceneTilesHigh; ++ty) {
        // Resolve each tile row with the registers that were live on the
        // scanline where the row begins, not one sample for the whole frame.
        const uint8_t* rowRegs = emulator->lineRegs[ty * 8];
        uint8_t rowLcdc = rowRegs[kLineLcdc];
        uint8_t rowScx = rowRegs[kLineScx];
        uint8_t rowScy = rowRegs[kLineScy];
        uint8_t rowWx = rowRegs[kLineWx];
        int rowBgMapBase = (rowLcdc & 0x08) != 0 ? 0x9C00 : 0x9800;
        int rowWinMapBase = (rowLcdc & 0x40) != 0 ? 0x9C00 : 0x9800;
        bool rowWindowEnabled = (rowLcdc & 0x20) != 0 && rowWx <= 166;
        int windowRow = rowRegs[kLineWindowLine] >> 3;

        for (int tx = 0; tx < kSceneTilesWide; ++tx) {
            int screenX = tx * 8;
            int screenY = ty * 8;
            bool isWindow = rowWindowEnabled && (screenX >= rowWx - 7);

            int mapCol = 0;
            int mapRow = 0;
            int mapAddr = 0;
            if (isWindow) {
                mapCol = (screenX - (rowWx - 7)) >> 3;
                mapRow = windowRow;
                mapAddr = rowWinMapBase + ((mapRow & 0x1F) * 32) + (mapCol & 0x1F);
            } else {
                int bgX = (static_cast<int>(rowScx) + screenX) & 0xFF;
                int bgY = (static_cast<int>(rowScy) + screenY) & 0xFF;
                mapCol = bgX >> 3;
                mapRow = bgY >> 3;
                mapAddr = rowBgMapBase + mapRow * 32 + mapCol;
            }

            int mapOffset = mapAddr - 0x8000;
            uint8_t tileId = vram[mapOffset];
            // CGB tile attributes live at the same map offset in VRAM bank 1.
            uint8_t attr = (cgb && hasBank1) ? vram[kVramBankSize + mapOffset] : 0;
            // Signed mode addresses from 0x9000, which is slot 256; ids 0x80-0xFF
            // land on the same slots in both modes, ids 0x00-0x7F do not.
            int tileIndex = (rowLcdc & 0x10) != 0
                    ? static_cast<int>(tileId)
                    : 256 + static_cast<int>(static_cast<int8_t>(tileId));
            int tileBank = (cgb && (attr & 0x08) != 0) ? 1 : 0;
            int tilePalette = cgb ? (attr & 0x07) : 0;
            int tileKey = (tileBank << kTileKeyBankShift)
                    | (tilePalette << kTileKeyPaletteShift)
                    | tileIndex;

            out[offset++] = tileId;
            out[offset++] = attr;
            out[offset++] = mapCol;
            out[offset++] = mapRow;
            out[offset++] = static_cast<jint>(averageTileArgb(*emulator, tx, ty));
            out[offset++] = (isWindow ? kTileFlagWindow : 0)
                    | ((rowLcdc & 0x01) != 0 ? kTileFlagBgEnabled : 0);
            out[offset++] = tileKey;
        }
    }

    const GB_palette_t& dmgPalette = GB_PALETTE_DMG;

    for (int i = 0; i < kSceneSpriteCount; ++i) {
        int sprite = i * 4;
        int sprite_y = static_cast<int>(oam[sprite]) - 16;
        int sprite_x = static_cast<int>(oam[sprite + 1]) - 8;
        uint8_t sprite_tile = oam[sprite + 2];
        uint8_t sprite_flags = oam[sprite + 3];

        out[offset++] = sprite_y;
        out[offset++] = sprite_x;
        out[offset++] = sprite_tile;
        out[offset++] = sprite_flags;

        int sprite_height = (lcdc & 0x04) != 0 ? 16 : 8;
        int sprite_tile_16 = (sprite_tile & ((sprite_height == 16) ? 0xFE : 0xFF)) << 4;
        int sprite_palette = (sprite_flags & 0x10) != 0 ? 1 : 0;
        uint8_t palette = io[sprite_palette ? GB_IO_OBP1 : GB_IO_OBP0];
        bool xflip = (sprite_flags & 0x20) != 0;
        bool yflip = (sprite_flags & 0x40) != 0;
        bool cgb_tile_bank = (sprite_flags & 0x08) != 0;
        int cgb_tile_pal = sprite_flags & 0x07;

        for (int py = 0; py < 16; ++py) {
            if (py >= sprite_height) {
                for (int px = 0; px < 8; ++px) {
                    out[offset++] = 0;
                }
                continue;
            }

            int pixel_y = yflip ? (sprite_height - 1 - py) : py;
            int pixel_y_2 = 0;
            int tile_offset = 0;
            if (sprite_height == 16 && (pixel_y >= 8)) {
                pixel_y_2 = (pixel_y - 8) << 1;
                tile_offset = 16;
            } else {
                pixel_y_2 = pixel_y << 1;
            }

            // Objects always address tile data from 0x8000 unsigned.
            int tileOffset = sprite_tile_16 + pixel_y_2 + tile_offset;
            if (cgb && hasBank1 && cgb_tile_bank) {
                tileOffset += kVramBankSize;
            }
            uint8_t byte1 = vram[tileOffset];
            uint8_t byte2 = vram[tileOffset + 1];

            for (int px = 0; px < 8; ++px) {
                int shift = xflip ? px : (7 - px);
                int pixel = ((byte1 >> shift) & 0x01) | (((byte2 >> shift) & 0x01) << 1);

                if (pixel == 0) {
                    out[offset++] = 0;
                } else if (cgb && objPalettes != nullptr) {
                    out[offset++] = static_cast<jint>(cgbPaletteArgb(gb, objPalettes, cgb_tile_pal, pixel));
                } else {
                    int shade = (palette >> (pixel << 1)) & 0x03;
                    out[offset++] = static_cast<jint>(dmgShadeArgb(dmgPalette, shade));
                }
            }
        }
    }

    // Per-scanline register table, appended after the sprite block so the
    // existing header/tile/sprite offsets are untouched.
    offset = kSceneLineOffset;
    for (int line = 0; line < kSceneLineCount; ++line) {
        for (int i = 0; i < kSceneLineInts; ++i) {
            out[offset++] = emulator->lineRegs[line][i];
        }
    }

    env->SetIntArrayRegion(sceneData, 0, kSceneIntCount, out);
}

extern "C" JNIEXPORT void JNICALL
Java_com_voxelboy_NativeEmulator_nativeSaveRam(JNIEnv*, jclass, jlong handle) {
    Emulator* emulator = fromHandle(handle);
    if (emulator != nullptr) {
        saveBatteryIfDirty(*emulator);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_voxelboy_NativeEmulator_nativeSaveState(JNIEnv* env, jclass, jlong handle, jstring statePath) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || statePath == nullptr || !emulator->loaded) {
        return JNI_FALSE;
    }
    const char* path = env->GetStringUTFChars(statePath, nullptr);
    if (path == nullptr) {
        return JNI_FALSE;
    }
    bool ok = GB_save_state(emulator->gb, path) == 0;
    env->ReleaseStringUTFChars(statePath, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_voxelboy_NativeEmulator_nativeLoadState(JNIEnv* env, jclass, jlong handle, jstring statePath) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || statePath == nullptr || !emulator->loaded) {
        return JNI_FALSE;
    }
    const char* path = env->GetStringUTFChars(statePath, nullptr);
    if (path == nullptr) {
        return JNI_FALSE;
    }
    bool ok = GB_load_state(emulator->gb, path) == 0;
    env->ReleaseStringUTFChars(statePath, path);
    if (ok) {
        emulator->buttons = -1;
        applyButtons(*emulator, 0);
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}
