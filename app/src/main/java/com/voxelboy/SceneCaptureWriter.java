package com.voxelboy;

import org.json.JSONArray;
import org.json.JSONObject;

import android.graphics.Bitmap;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class SceneCaptureWriter {
    private SceneCaptureWriter() {
    }

    static File write(File directory, EmulationRuntime runtime, RomInfo rom, RomProfile romProfile,
                      SceneProfile sceneProfile) throws Exception {
        if (directory == null) {
            throw new IllegalStateException("No capture directory");
        }
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Could not create " + directory);
        }

        int[] framePixels = new int[NativeEmulator.FRAME_WIDTH * NativeEmulator.FRAME_HEIGHT];
        int[] sceneData = new int[NativeEmulator.SCENE_INT_COUNT];
        if (!runtime.copySnapshot(framePixels, sceneData)) {
            throw new IllegalStateException("No completed emulator frame is available");
        }

        // Resolve the frame the same way the renderer does, so the capture
        // reports the state that actually matched and the regions that state
        // put in effect - not the profile's unfiltered base list.
        SceneModel model = new SceneModel();
        model.update(sceneData, sceneProfile, romProfile);

        JSONObject root = new JSONObject();
        root.put("format", "voxelboy-scene-capture-v1");
        root.put("capturedAt", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(new Date()));
        root.put("rom", romJson(rom));
        root.put("romProfile", romProfile == null ? JSONObject.NULL : romProfile.name);
        root.put("activeState", model.activeStateName());
        root.put("sceneProfile", sceneProfileJson(sceneProfile));
        root.put("header", headerJson(sceneData));
        root.put("scanlineBands", scanlineBandsJson(sceneData));
        root.put("tiles", tilesJson(sceneData, sceneProfile, model));
        root.put("sprites", spritesJson(sceneData));

        String base = rom == null ? "unknown" : rom.stableBaseName();
        int frame = sceneData[12];
        File png = new File(directory, base + "-frame-" + frame + ".png");
        writeFramePng(png, framePixels);

        File out = new File(directory, base + "-frame-" + frame + ".json");
        try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
            writer.write(root.toString(2));
            writer.write('\n');
        }
        if (sceneProfile != null) {
            File profileOut = new File(directory, base + "-frame-" + frame + "-profile.json");
            try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(profileOut), StandardCharsets.UTF_8)) {
                writer.write(sceneProfile.toJson());
            }
        }
        return out;
    }

    private static void writeFramePng(File out, int[] pixels) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(pixels, NativeEmulator.FRAME_WIDTH,
                NativeEmulator.FRAME_HEIGHT, Bitmap.Config.ARGB_8888);
        try (FileOutputStream output = new FileOutputStream(out)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            bitmap.recycle();
        }
    }

    private static JSONObject romJson(RomInfo rom) throws Exception {
        JSONObject object = new JSONObject();
        if (rom == null) {
            return object;
        }
        object.put("title", rom.title);
        object.put("fileName", rom.fileName);
        object.put("crc32", String.format(Locale.US, "%08x", rom.crc32));
        object.put("colorCapable", rom.colorCapable);
        object.put("stableBaseName", rom.stableBaseName());
        return object;
    }

    private static JSONObject sceneProfileJson(SceneProfile profile) throws Exception {
        JSONObject object = new JSONObject();
        if (profile == null) {
            profile = SceneProfile.NONE;
        }
        object.put("name", profile.name);
        object.put("authored", profile.isAuthored());
        // Reported separately: a profile can exist for the editor and still
        // describe nothing, in which case the heuristics are what drew the frame.
        object.put("describesScene", profile.describesScene());
        object.put("floor", hexArray(profile.floor));
        object.put("water", hexArray(profile.water));
        object.put("ui", hexArray(profile.ui));
        object.put("low", hexArray(profile.low));
        object.put("mid", hexArray(profile.mid));
        object.put("high", hexArray(profile.high));
        object.put("solid", hexArray(profile.solid));
        object.put("hidden", hexArray(profile.hidden));
        object.put("pixelDetail", hexArray(profile.pixelDetail));
        object.put("voxelDetail", hexArray(profile.voxelDetail));
        object.put("tileModels", tileModelsArray(profile.tileModels.keySet()));
        object.put("modelTiles", modelTilesMap(profile.modelTiles));
        object.put("placedModels", placedModelsArray(profile.placedModels));
        object.put("regions", regionsArray(profile.regions));
        object.put("heightOverrides", heightMap(profile.heightOverrides));
        object.put("spriteHeight", profile.spriteHeight);
        JSONObject camera = new JSONObject();
        camera.put("yaw", profile.cameraYaw);
        camera.put("pitch", profile.cameraPitch);
        camera.put("depthSkew", profile.depthSkew);
        camera.put("depthLift", profile.depthLift);
        camera.put("scale", profile.screenScale);
        camera.put("offsetX", profile.screenOffsetX);
        camera.put("offsetY", profile.screenOffsetY);
        object.put("camera", camera);
        object.put("flatHeight", profile.flatHeight);
        object.put("waterHeight", profile.waterHeight);
        return object;
    }

    private static JSONObject headerJson(int[] data) throws Exception {
        JSONObject object = new JSONObject();
        object.put("version", data[0]);
        object.put("cgb", data[1] != 0);
        object.put("lcdc", hexByte(data[2]));
        object.put("scx", data[3] & 0xFF);
        object.put("scy", data[4] & 0xFF);
        object.put("wx", data[5] & 0xFF);
        object.put("wy", data[6] & 0xFF);
        object.put("ly", data[7] & 0xFF);
        object.put("bgMapBase", String.format(Locale.US, "0x%04x", data[8] & 0xFFFF));
        object.put("vramBank", data[9]);
        object.put("tilesWide", data[10]);
        object.put("tilesHigh", data[11]);
        object.put("frame", data[12]);
        return object;
    }

    /**
     * Per-scanline registers collapsed into runs of identical values. Emitting
     * all 144 rows would be mostly repetition; the run boundaries are the
     * interesting part, because they are exactly where a game splits the screen
     * into bands (status bar, parallax layer, raster effect).
     */
    private static JSONArray scanlineBandsJson(int[] data) throws Exception {
        JSONArray bands = new JSONArray();
        int base = NativeEmulator.SCENE_LINE_OFFSET;
        int stride = NativeEmulator.SCENE_LINE_INTS;
        int runStart = 0;
        for (int line = 1; line <= NativeEmulator.SCENE_LINE_COUNT; line++) {
            boolean same = line < NativeEmulator.SCENE_LINE_COUNT;
            if (same) {
                for (int i = 0; i < stride; i++) {
                    // The window line counter advances every windowed scanline,
                    // so it must not split a band on its own.
                    if (i == NativeEmulator.LINE_WINDOW_LINE) {
                        continue;
                    }
                    if (data[base + line * stride + i] != data[base + runStart * stride + i]) {
                        same = false;
                        break;
                    }
                }
            }
            if (same) {
                continue;
            }
            int o = base + runStart * stride;
            JSONObject band = new JSONObject();
            band.put("firstLine", runStart);
            band.put("lastLine", line - 1);
            band.put("lcdc", hexByte(data[o + NativeEmulator.LINE_LCDC]));
            band.put("scx", data[o + NativeEmulator.LINE_SCX] & 0xFF);
            band.put("scy", data[o + NativeEmulator.LINE_SCY] & 0xFF);
            band.put("wx", data[o + NativeEmulator.LINE_WX] & 0xFF);
            band.put("wy", data[o + NativeEmulator.LINE_WY] & 0xFF);
            band.put("bgp", hexByte(data[o + NativeEmulator.LINE_BGP]));
            band.put("obp0", hexByte(data[o + NativeEmulator.LINE_OBP0]));
            band.put("obp1", hexByte(data[o + NativeEmulator.LINE_OBP1]));
            band.put("windowLineAtStart", data[o + NativeEmulator.LINE_WINDOW_LINE] & 0xFF);
            band.put("windowLineAtEnd",
                    data[base + (line - 1) * stride + NativeEmulator.LINE_WINDOW_LINE] & 0xFF);
            band.put("windowEnabled", (data[o + NativeEmulator.LINE_LCDC] & 0x20) != 0);
            bands.put(band);
            runStart = line;
        }
        return bands;
    }

    private static JSONArray tilesJson(int[] data, SceneProfile profile, SceneModel model) throws Exception {
        JSONArray tiles = new JSONArray();
        int offset = NativeEmulator.SCENE_HEADER_INTS;
        for (int y = 0; y < NativeEmulator.SCENE_TILES_HIGH; y++) {
            for (int x = 0; x < NativeEmulator.SCENE_TILES_WIDE; x++) {
                int tileId = data[offset] & 0xFF;
                SceneDecision.Info info = SceneDecision.forTile(profile, model.activeRegions(),
                        data[offset + 6], x, y);
                JSONObject tile = new JSONObject();
                tile.put("x", x);
                tile.put("y", y);
                tile.put("tileId", hexByte(tileId));
                tile.put("attr", hexByte(data[offset + 1]));
                tile.put("mapCol", data[offset + 2]);
                tile.put("mapRow", data[offset + 3]);
                tile.put("avgArgb", argb(data[offset + 4]));
                int flags = data[offset + 5];
                tile.put("layer", (flags & NativeEmulator.TILE_FLAG_WINDOW) != 0 ? "window" : "bg");
                tile.put("bgEnabled", (flags & NativeEmulator.TILE_FLAG_BG_ENABLED) != 0);
                int key = data[offset + 6];
                tile.put("tileKey", String.format(Locale.US, "%04x", key));
                tile.put("tileAddr", String.format(Locale.US, "0x%04x", TileKey.address(key)));
                tile.put("tileBank", TileKey.bank(key));
                tile.put("tilePalette", TileKey.palette(key));
                tile.put("region", info.region);
                tile.put("model", info.model);
                tile.put("height", info.height);
                tile.put("flat", info.flat);
                tile.put("hidden", info.hidden);
                tile.put("pixelDetail", info.pixelDetail);
                tile.put("voxelDetail", info.voxelDetail);
                tile.put("voxelSolid", info.voxelSolid);
                tiles.put(tile);
                offset += NativeEmulator.SCENE_TILE_INTS;
            }
        }
        return tiles;
    }

    private static JSONArray spritesJson(int[] data) throws Exception {
        JSONArray sprites = new JSONArray();
        int offset = NativeEmulator.SCENE_HEADER_INTS
                + NativeEmulator.SCENE_TILES_WIDE * NativeEmulator.SCENE_TILES_HIGH * NativeEmulator.SCENE_TILE_INTS;
        for (int i = 0; i < NativeEmulator.SCENE_SPRITE_COUNT; i++) {
            JSONObject sprite = new JSONObject();
            sprite.put("index", i);
            sprite.put("y", data[offset]);
            sprite.put("x", data[offset + 1]);
            sprite.put("tileId", hexByte(data[offset + 2]));
            sprite.put("flags", hexByte(data[offset + 3]));
            sprites.put(sprite);
            offset += NativeEmulator.SCENE_SPRITE_INTS;
        }
        return sprites;
    }

    private static JSONArray hexArray(Set<Integer> values) {
        JSONArray array = new JSONArray();
        for (int value : values) {
            array.put(hexByte(value));
        }
        return array;
    }

    private static JSONArray tileModelsArray(Set<String> values) {
        JSONArray array = new JSONArray();
        for (String value : values) {
            array.put(value);
        }
        return array;
    }

    private static JSONObject modelTilesMap(Map<Integer, String> values) throws Exception {
        JSONObject object = new JSONObject();
        for (Map.Entry<Integer, String> entry : values.entrySet()) {
            object.put(hexByte(entry.getKey()), entry.getValue());
        }
        return object;
    }

    private static JSONArray placedModelsArray(Iterable<SceneProfile.PlacedModel> values) throws Exception {
        JSONArray array = new JSONArray();
        for (SceneProfile.PlacedModel placed : values) {
            JSONObject object = new JSONObject();
            object.put("name", placed.name);
            object.put("model", placed.model);
            object.put("x", placed.x);
            object.put("y", placed.y);
            array.put(object);
        }
        return array;
    }

    private static JSONObject heightMap(Map<Integer, Float> values) throws Exception {
        JSONObject object = new JSONObject();
        for (Map.Entry<Integer, Float> entry : values.entrySet()) {
            object.put(hexByte(entry.getKey()), entry.getValue());
        }
        return object;
    }

    private static JSONArray regionsArray(Iterable<SceneProfile.Region> regions) throws Exception {
        JSONArray array = new JSONArray();
        for (SceneProfile.Region region : regions) {
            JSONObject object = new JSONObject();
            object.put("name", region.name);
            object.put("x1", region.x1);
            object.put("y1", region.y1);
            object.put("x2", region.x2);
            object.put("y2", region.y2);
            object.put("hidden", hexArray(region.hidden));
            object.put("pixelDetail", hexArray(region.pixelDetail));
            object.put("voxelDetail", hexArray(region.voxelDetail));
            object.put("voxelSolid", hexArray(region.voxelSolid));
            object.put("heightOverrides", heightMap(region.heightOverrides));
            object.put("modelTiles", modelTilesMap(region.modelTiles));
            array.put(object);
        }
        return array;
    }

    private static String hexByte(int value) {
        return String.format(Locale.US, "%02x", value & 0xFF);
    }

    private static String argb(int value) {
        return String.format(Locale.US, "#%08x", value);
    }
}
