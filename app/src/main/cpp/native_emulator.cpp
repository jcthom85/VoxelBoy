#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <string>
#include <vector>

#include "GearboyCore.h"
#include "Memory.h"

bool g_mcp_stdio_mode = false;

namespace {

constexpr int kFrameWidth = 160;
constexpr int kFrameHeight = 144;
constexpr int kPixelCount = kFrameWidth * kFrameHeight;
constexpr int kSceneHeaderInts = 13;
constexpr int kSceneTilesWide = 20;
constexpr int kSceneTilesHigh = 18;
constexpr int kSceneTileInts = 5;
constexpr int kSceneSpriteCount = 40;
constexpr int kSceneSpriteInts = 132;
constexpr int kSceneIntCount = kSceneHeaderInts
        + (kSceneTilesWide * kSceneTilesHigh * kSceneTileInts)
        + (kSceneSpriteCount * kSceneSpriteInts);

constexpr int kButtonRight = 1 << 0;
constexpr int kButtonLeft = 1 << 1;
constexpr int kButtonUp = 1 << 2;
constexpr int kButtonDown = 1 << 3;
constexpr int kButtonA = 1 << 4;
constexpr int kButtonB = 1 << 5;
constexpr int kButtonSelect = 1 << 6;
constexpr int kButtonStart = 1 << 7;

struct ButtonMapping {
    int mask;
    Gameboy_Keys key;
};

constexpr ButtonMapping kButtonMappings[] = {
        {kButtonRight, Right_Key},
        {kButtonLeft, Left_Key},
        {kButtonUp, Up_Key},
        {kButtonDown, Down_Key},
        {kButtonA, A_Key},
        {kButtonB, B_Key},
        {kButtonSelect, Select_Key},
        {kButtonStart, Start_Key},
};

struct Emulator {
    GearboyCore core;
    std::vector<uint16_t> frame565;
    std::vector<jint> frameArgb;
    std::vector<jint> sceneInts;
    std::vector<int16_t> audio;
    std::string savePath;
    uint32_t frameCounter = 0;
    int buttons = 0;
    bool loaded = false;

    Emulator() : frame565(kPixelCount), frameArgb(kPixelCount), sceneInts(kSceneIntCount), audio(4096) {
        core.Init(GB_PIXEL_RGB565);
        core.SetSGBEnabled(false);
        core.SetSGBBorder(false);
        core.SetSoundSampleRate(44100);
        core.SetSoundMute(false);
    }
};

Emulator* fromHandle(jlong handle) {
    return reinterpret_cast<Emulator*>(handle);
}

uint32_t rgb565ToArgb(uint16_t pixel) {
    uint8_t r5 = static_cast<uint8_t>((pixel >> 11) & 0x1F);
    uint8_t g6 = static_cast<uint8_t>((pixel >> 5) & 0x3F);
    uint8_t b5 = static_cast<uint8_t>(pixel & 0x1F);
    uint8_t r8 = static_cast<uint8_t>((r5 << 3) | (r5 >> 2));
    uint8_t g8 = static_cast<uint8_t>((g6 << 2) | (g6 >> 4));
    uint8_t b8 = static_cast<uint8_t>((b5 << 3) | (b5 >> 2));
    return 0xFF000000u | (static_cast<uint32_t>(r8) << 16)
           | (static_cast<uint32_t>(g8) << 8) | static_cast<uint32_t>(b8);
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
            uint32_t argb = rgb565ToArgb(emulator.frame565[y * kFrameWidth + x]);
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

void applyButtons(Emulator& emulator, int nextMask) {
    int changed = emulator.buttons ^ nextMask;
    if (changed == 0) {
        return;
    }
    for (const ButtonMapping& mapping : kButtonMappings) {
        if ((changed & mapping.mask) == 0) {
            continue;
        }
        if ((nextMask & mapping.mask) != 0) {
            emulator.core.KeyPressed(mapping.key);
        } else {
            emulator.core.KeyReleased(mapping.key);
        }
    }
    emulator.buttons = nextMask;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_voxelboy_NativeEmulator_nativeCreate(JNIEnv*, jclass) {
    return reinterpret_cast<jlong>(new Emulator());
}

extern "C" JNIEXPORT void JNICALL
Java_com_voxelboy_NativeEmulator_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    Emulator* emulator = fromHandle(handle);
    if (emulator != nullptr && emulator->loaded && !emulator->savePath.empty()) {
        emulator->core.SaveRam(emulator->savePath.c_str(), true);
    }
    delete emulator;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_voxelboy_NativeEmulator_nativeLoadRom(JNIEnv* env, jclass, jlong handle, jbyteArray romBytes,
                                               jboolean forceDmg, jstring savePath) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || romBytes == nullptr) {
        return JNI_FALSE;
    }

    if (emulator->loaded && !emulator->savePath.empty()) {
        emulator->core.SaveRam(emulator->savePath.c_str(), true);
    }

    jsize size = env->GetArrayLength(romBytes);
    if (size <= 0) {
        return JNI_FALSE;
    }

    std::vector<uint8_t> rom(static_cast<size_t>(size));
    env->GetByteArrayRegion(romBytes, 0, size, reinterpret_cast<jbyte*>(rom.data()));

    const char* save_path = savePath != nullptr ? env->GetStringUTFChars(savePath, nullptr) : nullptr;
    emulator->savePath = save_path != nullptr ? save_path : "";

    emulator->core.SetSGBEnabled(false);
    emulator->core.SetSGBBorder(false);
    bool loaded = emulator->core.LoadROMFromBuffer(rom.data(), size, forceDmg == JNI_TRUE);
    if (loaded && !emulator->savePath.empty()) {
        emulator->core.LoadRam(emulator->savePath.c_str(), true);
    }

    if (save_path != nullptr) {
        env->ReleaseStringUTFChars(savePath, save_path);
    }

    emulator->loaded = loaded;
    emulator->frameCounter = 0;
    applyButtons(*emulator, 0);
    return loaded ? JNI_TRUE : JNI_FALSE;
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

    int sampleCount = 0;
    emulator->core.RunToVBlank(emulator->frame565.data(), emulator->audio.data(), &sampleCount);
    emulator->frameCounter++;
    jint* out = emulator->frameArgb.data();
    for (int i = 0; i < kPixelCount; ++i) {
        out[i] = static_cast<jint>(rgb565ToArgb(emulator->frame565[i]));
    }

    env->SetIntArrayRegion(pixels, 0, kPixelCount, out);
    int boundedSampleCount = std::max(0, std::min(sampleCount, static_cast<int>(emulator->audio.size())));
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

    Memory* memory = emulator->core.GetMemory();
    u8 lcdc = memory->DebugRetrieve(0xFF40);
    u8 scy = memory->DebugRetrieve(0xFF42);
    u8 scx = memory->DebugRetrieve(0xFF43);
    u8 ly = memory->DebugRetrieve(0xFF44);
    u8 wy = memory->DebugRetrieve(0xFF4A);
    u8 wx = memory->DebugRetrieve(0xFF4B);
    bool cgb = emulator->core.IsCGB();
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
    out[9] = memory->GetCurrentLCDRAMBank();
    out[10] = kSceneTilesWide;
    out[11] = kSceneTilesHigh;
    out[12] = static_cast<jint>(emulator->frameCounter);

    bool windowEnabled = (lcdc & 0x20) != 0;
    int winMapBase = (lcdc & 0x40) != 0 ? 0x9C00 : 0x9800;

    int offset = kSceneHeaderInts;
    for (int ty = 0; ty < kSceneTilesHigh; ++ty) {
        for (int tx = 0; tx < kSceneTilesWide; ++tx) {
            int screenX = tx * 8;
            int screenY = ty * 8;
            bool isWindow = windowEnabled && (screenY >= wy) && (screenX >= wx - 7);
            
            int mapCol = 0;
            int mapRow = 0;
            int mapAddr = 0;
            if (isWindow) {
                mapCol = (screenX - (wx - 7)) >> 3;
                mapRow = (screenY - wy) >> 3;
                mapAddr = winMapBase + mapRow * 32 + mapCol;
            } else {
                int bgX = (static_cast<int>(scx) + screenX) & 0xFF;
                int bgY = (static_cast<int>(scy) + screenY) & 0xFF;
                mapCol = bgX >> 3;
                mapRow = bgY >> 3;
                mapAddr = bgMapBase + mapRow * 32 + mapCol;
            }
            
            u8 tileId = memory->DebugRetrieve(static_cast<u16>(mapAddr));
            u8 attr = cgb ? memory->ReadCGBLCDRAM(static_cast<u16>(mapAddr), true) : 0;
            out[offset++] = tileId;
            out[offset++] = attr;
            out[offset++] = mapCol;
            out[offset++] = mapRow;
            out[offset++] = static_cast<jint>(averageTileArgb(*emulator, tx, ty));
        }
    }

    Video* video = emulator->core.GetVideo();
    u16 (*cgbSpritePalettes)[8][4][2] = video->GetCGBSpritePalettes();
    u16* dmgInternalPalette = emulator->core.GetDMGInternalPalette();

    for (int i = 0; i < kSceneSpriteCount; ++i) {
        int sprite = 0xFE00 + i * 4;
        int sprite_y = static_cast<int>(memory->DebugRetrieve(static_cast<u16>(sprite))) - 16;
        int sprite_x = static_cast<int>(memory->DebugRetrieve(static_cast<u16>(sprite + 1))) - 8;
        u8 sprite_tile = memory->DebugRetrieve(static_cast<u16>(sprite + 2));
        u8 sprite_flags = memory->DebugRetrieve(static_cast<u16>(sprite + 3));

        out[offset++] = sprite_y;
        out[offset++] = sprite_x;
        out[offset++] = sprite_tile;
        out[offset++] = sprite_flags;

        int sprite_height = (lcdc & 0x04) != 0 ? 16 : 8;
        int sprite_tile_16 = (sprite_tile & ((sprite_height == 16) ? 0xFE : 0xFF)) << 4;
        int sprite_palette = (sprite_flags & 0x10) != 0 ? 1 : 0;
        u8 palette = memory->DebugRetrieve(sprite_palette ? 0xFF49 : 0xFF48);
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

            int tile_address = 0x8000 + sprite_tile_16 + pixel_y_2 + tile_offset;
            u8 byte1 = 0;
            u8 byte2 = 0;
            if (cgb && cgb_tile_bank) {
                byte1 = memory->ReadCGBLCDRAM(tile_address, true);
                byte2 = memory->ReadCGBLCDRAM(tile_address + 1, true);
            } else {
                byte1 = memory->DebugRetrieve(tile_address);
                byte2 = memory->DebugRetrieve(tile_address + 1);
            }

            for (int px = 0; px < 8; ++px) {
                int shift = xflip ? px : (7 - px);
                int pixel = ((byte1 >> shift) & 0x01) | (((byte2 >> shift) & 0x01) << 1);

                if (pixel == 0) {
                    out[offset++] = 0;
                } else {
                    u16 color565 = 0;
                    if (cgb) {
                        color565 = (*cgbSpritePalettes)[cgb_tile_pal][pixel][1];
                    } else {
                        u8 colorIndex = (palette >> (pixel << 1)) & 0x03;
                        color565 = dmgInternalPalette[colorIndex];
                    }
                    out[offset++] = static_cast<jint>(rgb565ToArgb(color565));
                }
            }
        }
    }

    env->SetIntArrayRegion(sceneData, 0, kSceneIntCount, out);
}

extern "C" JNIEXPORT void JNICALL
Java_com_voxelboy_NativeEmulator_nativeSaveRam(JNIEnv*, jclass, jlong handle) {
    Emulator* emulator = fromHandle(handle);
    if (emulator != nullptr && emulator->loaded && !emulator->savePath.empty()) {
        emulator->core.SaveRam(emulator->savePath.c_str(), true);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_voxelboy_NativeEmulator_nativeSaveState(JNIEnv* env, jclass, jlong handle, jstring statePath) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || statePath == nullptr || !emulator->loaded) {
        return JNI_FALSE;
    }
    const char* state_path = env->GetStringUTFChars(statePath, nullptr);
    bool saved = state_path != nullptr && emulator->core.SaveState(state_path, -1, false);
    if (state_path != nullptr) {
        env->ReleaseStringUTFChars(statePath, state_path);
    }
    return saved ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_voxelboy_NativeEmulator_nativeLoadState(JNIEnv* env, jclass, jlong handle, jstring statePath) {
    Emulator* emulator = fromHandle(handle);
    if (emulator == nullptr || statePath == nullptr || !emulator->loaded) {
        return JNI_FALSE;
    }
    const char* state_path = env->GetStringUTFChars(statePath, nullptr);
    bool loaded = state_path != nullptr && emulator->core.LoadState(state_path, -1, false);
    if (state_path != nullptr) {
        env->ReleaseStringUTFChars(statePath, state_path);
    }
    if (loaded) {
        applyButtons(*emulator, 0);
    }
    return loaded ? JNI_TRUE : JNI_FALSE;
}
