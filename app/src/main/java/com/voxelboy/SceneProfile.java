package com.voxelboy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class SceneProfile {
    static final SceneProfile NONE = new SceneProfile("Heuristic profile");

    final String name;
    final Set<Long> crc32 = new HashSet<>();
    final Set<Integer> floor = new HashSet<>();
    final Set<Integer> water = new HashSet<>();
    final Set<Integer> ui = new HashSet<>();
    final Set<Integer> low = new HashSet<>();
    final Set<Integer> mid = new HashSet<>();
    final Set<Integer> high = new HashSet<>();
    final Set<Integer> solid = new HashSet<>();
    final Set<Integer> hidden = new HashSet<>();
    final Set<Integer> pixelDetail = new HashSet<>();
    final Set<Integer> voxelDetail = new HashSet<>();
    final Map<Integer, Float> heightOverrides = new HashMap<>();
    final Map<String, TileModel> tileModels = new HashMap<>();
    final Map<Integer, String> modelTiles = new HashMap<>();
    /**
     * Names of tile models whose adjacent tiles should be merged into one solid
     * block instead of drawn as separate cubes. This used to be a hardcoded list
     * of Tetris model names inside the renderer.
     */
    final Set<String> connectedModels = new HashSet<>();
    final List<PlacedModel> placedModels = new ArrayList<>();
    final List<Region> regions = new ArrayList<>();
    float spriteHeight = 0.060f;
    float cameraYaw = 0.030f;
    float cameraPitch = 1.18f;
    float depthSkew = 0.180f;
    float depthLift = 1.42f;
    float screenScale = 1.0f;
    float screenOffsetX = 0.0f;
    float screenOffsetY = 0.0f;
    float flatHeight = 0.004f;
    float waterHeight = -0.006f;

    private SceneProfile(String name) {
        this.name = name;
    }

    static SceneProfile forRom(RomInfo info) {
        SceneProfile profile = new SceneProfile(info == null ? "Authored profile" : info.title + " authored profile");
        if (info != null) {
            profile.crc32.add(info.crc32);
        }
        return profile;
    }

    static SceneProfile fromJson(String json) throws Exception {
        JSONObject object = new JSONObject(json);
        SceneProfile profile = new SceneProfile(object.optString("name", "Unnamed profile"));
        readLongHexSet(object.optJSONArray("matchCrc32"), profile.crc32);
        readTileSet(object.optJSONArray("floor"), profile.floor);
        readTileSet(object.optJSONArray("water"), profile.water);
        readTileSet(object.optJSONArray("ui"), profile.ui);
        readTileSet(object.optJSONArray("low"), profile.low);
        readTileSet(object.optJSONArray("mid"), profile.mid);
        readTileSet(object.optJSONArray("high"), profile.high);
        readTileSet(object.optJSONArray("solid"), profile.solid);
        readTileSet(object.optJSONArray("object"), profile.solid);
        readTileSet(object.optJSONArray("objects"), profile.solid);
        readTileSet(object.optJSONArray("hidden"), profile.hidden);
        readTileSet(object.optJSONArray("pixelDetail"), profile.pixelDetail);
        readTileSet(object.optJSONArray("voxelDetail"), profile.voxelDetail);
        readHeightMap(object.optJSONObject("height"), profile.heightOverrides);
        readHeightMap(object.optJSONObject("heightOverrides"), profile.heightOverrides);
        readStringSet(object.optJSONArray("connectedModels"), profile.connectedModels);
        readTileModels(object.optJSONObject("tileModels"), profile.tileModels);
        readModelTiles(object.optJSONObject("modelTiles"), profile.modelTiles);
        readPlacedModels(object.optJSONArray("placedModels"), profile.placedModels);
        readRegions(object.optJSONArray("regions"), profile.regions);
        profile.spriteHeight = (float) object.optDouble("spriteHeight", profile.spriteHeight);
        JSONObject camera = object.optJSONObject("camera");
        if (camera != null) {
            profile.cameraYaw = (float) camera.optDouble("yaw", profile.cameraYaw);
            profile.cameraPitch = (float) camera.optDouble("pitch", profile.cameraPitch);
            profile.depthSkew = (float) camera.optDouble("depthSkew", profile.depthSkew);
            profile.depthLift = (float) camera.optDouble("depthLift", profile.depthLift);
            profile.screenScale = (float) camera.optDouble("scale", profile.screenScale);
            profile.screenOffsetX = (float) camera.optDouble("offsetX", profile.screenOffsetX);
            profile.screenOffsetY = (float) camera.optDouble("offsetY", profile.screenOffsetY);
        }
        profile.flatHeight = (float) object.optDouble("flatHeight", profile.flatHeight);
        profile.waterHeight = (float) object.optDouble("waterHeight", profile.waterHeight);
        return profile;
    }

    boolean matches(RomInfo info) {
        return crc32.contains(info.crc32);
    }

    boolean isAuthored() {
        return this != NONE;
    }

    String toJson() throws Exception {
        JSONObject object = new JSONObject();
        object.put("name", name);
        object.put("matchCrc32", longHexArray(crc32));
        JSONObject camera = new JSONObject();
        camera.put("yaw", cameraYaw);
        camera.put("pitch", cameraPitch);
        camera.put("depthSkew", depthSkew);
        camera.put("depthLift", depthLift);
        camera.put("scale", screenScale);
        camera.put("offsetX", screenOffsetX);
        camera.put("offsetY", screenOffsetY);
        object.put("camera", camera);
        object.put("flatHeight", flatHeight);
        object.put("waterHeight", waterHeight);
        object.put("floor", hexArray(floor));
        object.put("water", hexArray(water));
        object.put("ui", hexArray(ui));
        object.put("low", hexArray(low));
        object.put("mid", hexArray(mid));
        object.put("high", hexArray(high));
        object.put("solid", hexArray(solid));
        object.put("hidden", hexArray(hidden));
        object.put("pixelDetail", hexArray(pixelDetail));
        object.put("voxelDetail", hexArray(voxelDetail));
        object.put("connectedModels", new JSONArray(connectedModels));
        object.put("tileModels", tileModelsJson(tileModels));
        object.put("modelTiles", modelTilesJson(modelTiles));
        object.put("placedModels", placedModelsJson(placedModels));
        object.put("regions", regionsJson(regions));
        object.put("heightOverrides", heightJson(heightOverrides));
        object.put("spriteHeight", spriteHeight);
        return object.toString(2) + "\n";
    }

    private static void readLongHexSet(JSONArray array, Set<Long> out) throws Exception {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            String value = array.getString(i).trim().toLowerCase(Locale.US);
            out.add(Long.parseLong(value, 16));
        }
    }

    private static void readStringSet(JSONArray array, Set<String> out) throws Exception {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            String value = array.getString(i).trim();
            if (!value.isEmpty()) {
                out.add(value);
            }
        }
    }

    private static void readTileSet(JSONArray array, Set<Integer> out) throws Exception {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            String value = array.getString(i).trim().toLowerCase(Locale.US);
            out.add(Integer.parseInt(value, 16));
        }
    }

    private static void readHeightMap(JSONObject object, Map<Integer, Float> out) throws Exception {
        if (object == null) {
            return;
        }
        JSONArray names = object.names();
        if (names == null) {
            return;
        }
        for (int i = 0; i < names.length(); i++) {
            String key = names.getString(i).trim().toLowerCase(Locale.US);
            out.put(Integer.parseInt(key, 16), (float) object.getDouble(key));
        }
    }

    private static void readRegions(JSONArray array, List<Region> out) throws Exception {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject object = array.getJSONObject(i);
            Region region = new Region();
            region.name = object.optString("name", "region-" + i);
            region.x1 = object.optInt("x", object.optInt("x1", 0));
            region.y1 = object.optInt("y", object.optInt("y1", 0));
            int width = object.optInt("width", object.optInt("w", -1));
            int height = object.optInt("height", object.optInt("h", -1));
            region.x2 = width >= 0 ? region.x1 + width - 1 : object.optInt("x2", region.x1);
            region.y2 = height >= 0 ? region.y1 + height - 1 : object.optInt("y2", region.y1);
            readTileSet(object.optJSONArray("hidden"), region.hidden);
            readTileSet(object.optJSONArray("pixelDetail"), region.pixelDetail);
            readTileSet(object.optJSONArray("voxelDetail"), region.voxelDetail);
            readTileSet(object.optJSONArray("voxelSolid"), region.voxelSolid);
            readTileSet(object.optJSONArray("solidVoxels"), region.voxelSolid);
            readHeightMap(object.optJSONObject("height"), region.heightOverrides);
            readHeightMap(object.optJSONObject("heightOverrides"), region.heightOverrides);
            readModelTiles(object.optJSONObject("modelTiles"), region.modelTiles);
            region.pixelModel = object.optString("pixelModel", "");
            region.pixelMaterial = object.optString("pixelMaterial", "");
            region.pixelHeight = (float) object.optDouble("pixelHeight", region.pixelHeight);
            if (object.has("pixelBase")) {
                region.pixelBase = (float) object.optDouble("pixelBase", region.pixelBase);
            }
            out.add(region);
        }
    }

    private static void readTileModels(JSONObject object, Map<String, TileModel> out) throws Exception {
        if (object == null) {
            return;
        }
        JSONArray names = object.names();
        if (names == null) {
            return;
        }
        for (int i = 0; i < names.length(); i++) {
            String name = names.getString(i);
            JSONObject modelObject = object.getJSONObject(name);
            TileModel model = new TileModel();
            model.name = name;
            JSONArray parts = modelObject.optJSONArray("parts");
            if (parts != null) {
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject partObject = parts.getJSONObject(j);
                    ModelPart part = new ModelPart();
                    part.type = partObject.optString("type", "box");
                    part.x = (float) partObject.optDouble("x", 0f);
                    part.y = (float) partObject.optDouble("y", 0f);
                    part.width = (float) partObject.optDouble("width", partObject.optDouble("w", 1f));
                    part.depth = (float) partObject.optDouble("depth", partObject.optDouble("d", 1f));
                    part.inset = (float) partObject.optDouble("inset", 0.08f);
                    part.zBase = (float) partObject.optDouble("zBase", partObject.optDouble("z", 0f));
                    part.zTop = (float) partObject.optDouble("zTop", partObject.optDouble("top", part.zBase));
                    part.color = parseColor(partObject.optString("color", "source"));
                    part.topShade = (float) partObject.optDouble("topShade", partObject.optDouble("shade", 1f));
                    part.frontShade = (float) partObject.optDouble("frontShade", 0.42f);
                    part.rightShade = (float) partObject.optDouble("rightShade", 0.64f);
                    part.backShade = (float) partObject.optDouble("backShade", 0.52f);
                    part.leftShade = (float) partObject.optDouble("leftShade", 0.38f);
                    part.side = partObject.optString("side", "");
                    part.openSide = partObject.optString("openSide", "");
                    part.material = partObject.optString("material", "");
                    part.cullSameModelSides = partObject.optBoolean("cullSameModelSides", false);
                    model.parts.add(part);
                }
            }
            out.put(name, model);
        }
    }

    private static void readModelTiles(JSONObject object, Map<Integer, String> out) throws Exception {
        if (object == null) {
            return;
        }
        JSONArray names = object.names();
        if (names == null) {
            return;
        }
        for (int i = 0; i < names.length(); i++) {
            String key = names.getString(i).trim().toLowerCase(Locale.US);
            out.put(Integer.parseInt(key, 16), object.getString(key));
        }
    }

    private static void readPlacedModels(JSONArray array, List<PlacedModel> out) throws Exception {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject object = array.getJSONObject(i);
            PlacedModel placed = new PlacedModel();
            placed.name = object.optString("name", "placed-" + i);
            placed.model = object.getString("model");
            placed.x = (float) object.optDouble("x", 0f);
            placed.y = (float) object.optDouble("y", 0f);
            out.add(placed);
        }
    }

    private static int parseColor(String value) {
        String color = value == null ? "source" : value.trim();
        if ("source".equalsIgnoreCase(color)) {
            return 0;
        }
        if (color.startsWith("#")) {
            color = color.substring(1);
        }
        long parsed = Long.parseLong(color, 16);
        if (color.length() <= 6) {
            parsed |= 0xFF000000L;
        }
        return (int) parsed;
    }

    private static JSONArray longHexArray(Set<Long> values) {
        JSONArray array = new JSONArray();
        for (long value : values) {
            array.put(String.format(Locale.US, "%08x", value));
        }
        return array;
    }

    private static JSONArray hexArray(Set<Integer> values) {
        JSONArray array = new JSONArray();
        for (int value : values) {
            array.put(String.format(Locale.US, "%04x", value));
        }
        return array;
    }

    private static JSONObject tileModelsJson(Map<String, TileModel> values) throws Exception {
        JSONObject object = new JSONObject();
        for (Map.Entry<String, TileModel> entry : values.entrySet()) {
            JSONObject modelObject = new JSONObject();
            JSONArray parts = new JSONArray();
            for (ModelPart part : entry.getValue().parts) {
                JSONObject partObject = new JSONObject();
                partObject.put("type", part.type);
                partObject.put("x", part.x);
                partObject.put("y", part.y);
                partObject.put("width", part.width);
                partObject.put("depth", part.depth);
                partObject.put("inset", part.inset);
                partObject.put("zBase", part.zBase);
                partObject.put("zTop", part.zTop);
                partObject.put("color", part.color == 0 ? "source" : String.format(Locale.US, "#%08x", part.color));
                partObject.put("topShade", part.topShade);
                partObject.put("frontShade", part.frontShade);
                partObject.put("rightShade", part.rightShade);
                partObject.put("backShade", part.backShade);
                partObject.put("leftShade", part.leftShade);
                partObject.put("side", part.side);
                partObject.put("openSide", part.openSide);
                partObject.put("material", part.material);
                partObject.put("cullSameModelSides", part.cullSameModelSides);
                parts.put(partObject);
            }
            modelObject.put("parts", parts);
            object.put(entry.getKey(), modelObject);
        }
        return object;
    }

    private static JSONObject modelTilesJson(Map<Integer, String> values) throws Exception {
        JSONObject object = new JSONObject();
        for (Map.Entry<Integer, String> entry : values.entrySet()) {
            object.put(String.format(Locale.US, "%04x", entry.getKey()), entry.getValue());
        }
        return object;
    }

    private static JSONArray placedModelsJson(List<PlacedModel> values) throws Exception {
        JSONArray array = new JSONArray();
        for (PlacedModel placed : values) {
            JSONObject object = new JSONObject();
            object.put("name", placed.name);
            object.put("model", placed.model);
            object.put("x", placed.x);
            object.put("y", placed.y);
            array.put(object);
        }
        return array;
    }

    private static JSONObject heightJson(Map<Integer, Float> values) throws Exception {
        JSONObject object = new JSONObject();
        for (Map.Entry<Integer, Float> entry : values.entrySet()) {
            object.put(String.format(Locale.US, "%04x", entry.getKey()), entry.getValue());
        }
        return object;
    }

    private static JSONArray regionsJson(List<Region> regions) throws Exception {
        JSONArray array = new JSONArray();
        for (Region region : regions) {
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
            object.put("height", heightJson(region.heightOverrides));
            object.put("modelTiles", modelTilesJson(region.modelTiles));
            object.put("pixelModel", region.pixelModel);
            object.put("pixelMaterial", region.pixelMaterial);
            object.put("pixelHeight", region.pixelHeight);
            if (!Float.isNaN(region.pixelBase)) {
                object.put("pixelBase", region.pixelBase);
            }
            array.put(object);
        }
        return array;
    }

    static final class TileModel {
        String name;
        final List<ModelPart> parts = new ArrayList<>();
    }

    static final class PlacedModel {
        String name;
        String model;
        float x;
        float y;
    }

    static final class ModelPart {
        String type;
        float x;
        float y;
        float width;
        float depth;
        float inset;
        float zBase;
        float zTop;
        int color;
        float topShade;
        float frontShade;
        float rightShade;
        float backShade;
        float leftShade;
        String side = "";
        String openSide = "";
        String material = "";
        boolean cullSameModelSides;
    }

    static final class Region {
        String name;
        int x1;
        int y1;
        int x2;
        int y2;
        final Set<Integer> hidden = new HashSet<>();
        final Set<Integer> pixelDetail = new HashSet<>();
        final Set<Integer> voxelDetail = new HashSet<>();
        final Set<Integer> voxelSolid = new HashSet<>();
        final Map<Integer, Float> heightOverrides = new HashMap<>();
        final Map<Integer, String> modelTiles = new HashMap<>();
        String pixelModel = "";
        String pixelMaterial = "";
        float pixelHeight = 0.018f;
        float pixelBase = Float.NaN;

        boolean contains(int x, int y) {
            return x >= x1 && x <= x2 && y >= y1 && y <= y2;
        }
    }
}
