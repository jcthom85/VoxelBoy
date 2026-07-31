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
    /**
     * Named screen states in declaration order. Order is semantic: when two
     * matching states share a priority, the one declared first wins.
     */
    final List<SceneState> states = new ArrayList<>();
    /** Name of the state assumed when no rule matches; may be empty. */
    String defaultState = "";
    /**
     * Presentation styles for connected block meshes, keyed by tile-model name.
     * These carry every number the renderer used to hardcode per Tetris model
     * name; a model without a declared style gets {@link ConnectedBlockStyle#DEFAULT}.
     */
    final Map<String, ConnectedBlockStyle> connectedBlockStyles = new HashMap<>();
    // Compiled per-state views, built once at parse time so per-frame lookups
    // allocate nothing. Keyed by state name; absent keys fall back to the base
    // profile lists.
    private final Map<String, List<Region>> regionsByState = new HashMap<>();
    private final Map<String, List<PlacedModel>> placedModelsByState = new HashMap<>();
    private final Map<String, SceneState.Apply> applyByState = new HashMap<>();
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
        readStates(object.optJSONArray("states"), profile.states);
        profile.defaultState = object.optString("defaultState", "").trim();
        readConnectedBlockStyles(object.optJSONObject("connectedBlockStyles"), profile.connectedBlockStyles);
        profile.compileStates();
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

    /**
     * The declared fallback state, or null when {@link #defaultState} is empty
     * or names no declared state. A dangling name means "no fallback" - the
     * scene simply has no active state - rather than an error, so a profile
     * whose states are edited out from under its defaultState keeps loading.
     */
    SceneState defaultSceneState() {
        for (int i = 0; i < states.size(); i++) {
            if (states.get(i).name.equals(defaultState)) {
                return states.get(i);
            }
        }
        return null;
    }

    /**
     * Regions in effect for the given active state (empty string for none).
     * Falls back to the base list, minus regions authored as disabled, when the
     * state is unknown - so a profile without states behaves exactly as before.
     */
    List<Region> regionsFor(String stateName) {
        List<Region> compiled = regionsByState.get(stateName);
        return compiled != null ? compiled : baseEnabledRegions();
    }

    List<PlacedModel> placedModelsFor(String stateName) {
        List<PlacedModel> compiled = placedModelsByState.get(stateName);
        return compiled != null ? compiled : baseEnabledPlacedModels();
    }

    /** The state's presentation overrides, or null when it declares none. */
    SceneState.Apply applyFor(String stateName) {
        return applyByState.get(stateName);
    }

    private List<Region> baseEnabledRegions() {
        List<Region> compiled = regionsByState.get("");
        return compiled != null ? compiled : regions;
    }

    private List<PlacedModel> baseEnabledPlacedModels() {
        List<PlacedModel> compiled = placedModelsByState.get("");
        return compiled != null ? compiled : placedModels;
    }

    /**
     * Builds the per-state region/placed-model views once, and rejects apply
     * blocks that reference names the profile never declared - a silent typo
     * there would just quietly not toggle anything.
     */
    private void compileStates() {
        boolean anyDefaultDisabled = false;
        for (int i = 0; i < regions.size(); i++) {
            if (!regions.get(i).enabled) {
                anyDefaultDisabled = true;
            }
        }
        for (int i = 0; i < placedModels.size(); i++) {
            if (!placedModels.get(i).enabled) {
                anyDefaultDisabled = true;
            }
        }
        if (anyDefaultDisabled) {
            regionsByState.put("", filterRegions(null));
            placedModelsByState.put("", filterPlacedModels(null));
        }
        for (int i = 0; i < states.size(); i++) {
            SceneState state = states.get(i);
            SceneState.Apply apply = state.apply();
            if (apply == null) {
                continue;
            }
            validateRegionNames(state.name, apply.enableRegions);
            validateRegionNames(state.name, apply.disableRegions);
            for (String name : apply.placedModels.keySet()) {
                if (!hasPlacedModel(name)) {
                    throw new IllegalArgumentException("State '" + state.name
                            + "' toggles unknown placed model '" + name + "'");
                }
            }
            regionsByState.put(state.name, filterRegions(apply));
            placedModelsByState.put(state.name, filterPlacedModels(apply));
            applyByState.put(state.name, apply);
        }
    }

    private void validateRegionNames(String stateName, List<String> names) {
        for (int i = 0; i < names.size(); i++) {
            if (!hasRegion(names.get(i))) {
                throw new IllegalArgumentException("State '" + stateName
                        + "' toggles unknown region '" + names.get(i) + "'");
            }
        }
    }

    private boolean hasRegion(String name) {
        for (int i = 0; i < regions.size(); i++) {
            if (regions.get(i).name.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasPlacedModel(String name) {
        for (int i = 0; i < placedModels.size(); i++) {
            if (placedModels.get(i).name.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private List<Region> filterRegions(SceneState.Apply apply) {
        List<Region> out = new ArrayList<>();
        for (int i = 0; i < regions.size(); i++) {
            Region region = regions.get(i);
            boolean on = region.enabled;
            if (apply != null) {
                if (apply.enableRegions.contains(region.name)) {
                    on = true;
                } else if (apply.disableRegions.contains(region.name)) {
                    on = false;
                }
            }
            if (on) {
                out.add(region);
            }
        }
        return out;
    }

    private List<PlacedModel> filterPlacedModels(SceneState.Apply apply) {
        List<PlacedModel> out = new ArrayList<>();
        for (int i = 0; i < placedModels.size(); i++) {
            PlacedModel placed = placedModels.get(i);
            boolean on = placed.enabled;
            if (apply != null) {
                Boolean toggled = apply.placedModels.get(placed.name);
                if (toggled != null) {
                    on = toggled;
                }
            }
            if (on) {
                out.add(placed);
            }
        }
        return out;
    }

    /** The connected-block style for a model name; never null. */
    ConnectedBlockStyle connectedBlockStyle(String modelName) {
        ConnectedBlockStyle style = connectedBlockStyles.get(modelName);
        return style == null ? ConnectedBlockStyle.DEFAULT : style;
    }

    /**
     * Whether this is a real profile object rather than the shared heuristic
     * placeholder. The editor asks this to decide whether it has somewhere to
     * write; it says nothing about whether the profile describes anything yet.
     */
    boolean isAuthored() {
        return this != NONE;
    }

    /**
     * Whether an author has actually classified anything on screen.
     *
     * <p>Kept separate from {@link #isAuthored()} because the two answer
     * different questions, and conflating them was a real bug: an empty profile
     * created so the editor has a target would otherwise claim the author had
     * decided nothing on screen is scenery, which suppresses the heuristic flat
     * floor and turns every tile into relief.
     */
    boolean describesScene() {
        return !floor.isEmpty() || !water.isEmpty() || !ui.isEmpty()
                || !low.isEmpty() || !mid.isEmpty() || !high.isEmpty()
                || !solid.isEmpty() || !hidden.isEmpty()
                || !pixelDetail.isEmpty() || !voxelDetail.isEmpty()
                || !heightOverrides.isEmpty() || !modelTiles.isEmpty()
                || !regions.isEmpty() || !placedModels.isEmpty()
                || !states.isEmpty();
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
        if (!connectedBlockStyles.isEmpty()) {
            object.put("connectedBlockStyles", stylesJson(connectedBlockStyles));
        }
        // Only profiles that declare states carry the fields, so a profile
        // authored before states existed serializes exactly as it always has.
        if (!states.isEmpty()) {
            JSONArray stateArray = new JSONArray();
            for (int i = 0; i < states.size(); i++) {
                stateArray.put(states.get(i).toJson());
            }
            object.put("states", stateArray);
            if (!defaultState.isEmpty()) {
                object.put("defaultState", defaultState);
            }
        }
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

    private static void readConnectedBlockStyles(JSONObject object,
                                                 Map<String, ConnectedBlockStyle> out) throws Exception {
        if (object == null) {
            return;
        }
        JSONArray names = object.names();
        if (names == null) {
            return;
        }
        for (int i = 0; i < names.length(); i++) {
            String name = names.getString(i);
            JSONObject s = object.getJSONObject(name);
            ConnectedBlockStyle style = new ConnectedBlockStyle();
            style.zBase = (float) s.optDouble("zBase", style.zBase);
            style.zTop = (float) s.optDouble("zTop", style.zTop);
            style.baseColor = styleColor(s, "baseColor", style.baseColor);
            style.topInset = (float) s.optDouble("topInset", style.topInset);
            style.mergedTopShade = (float) s.optDouble("mergedTopShade", style.mergedTopShade);
            style.shadowSpread = (float) s.optDouble("shadowSpread", style.shadowSpread);
            style.shadowDrop = (float) s.optDouble("shadowDrop", style.shadowDrop);
            style.shadowWidthFactor = (float) s.optDouble("shadowWidthFactor", style.shadowWidthFactor);
            style.shadowDepthFactor = (float) s.optDouble("shadowDepthFactor", style.shadowDepthFactor);
            style.shadowColor = styleColor(s, "shadowColor", style.shadowColor);
            style.contactDrop = (float) s.optDouble("contactDrop", style.contactDrop);
            style.clampContactToBase = s.optBoolean("clampContactToBase", style.clampContactToBase);
            style.contactCenterColor = styleColor(s, "contactCenterColor", style.contactCenterColor);
            style.contactEdgeColor = styleColor(s, "contactEdgeColor", style.contactEdgeColor);
            style.contactInset = (float) s.optDouble("contactInset", style.contactInset);
            style.contactEdge = (float) s.optDouble("contactEdge", style.contactEdge);
            style.ambientGapColor = styleColor(s, "ambientGapColor", style.ambientGapColor);
            style.ambientGapSpread = (float) s.optDouble("ambientGapSpread", style.ambientGapSpread);
            style.rimInset = (float) s.optDouble("rimInset", style.rimInset);
            style.rimThickness = (float) s.optDouble("rimThickness", style.rimThickness);
            style.rimLift = (float) s.optDouble("rimLift", style.rimLift);
            style.rimLightColor = styleColor(s, "rimLightColor", style.rimLightColor);
            style.rimDarkColor = styleColor(s, "rimDarkColor", style.rimDarkColor);
            style.rimSideColor = styleColor(s, "rimSideColor", style.rimSideColor);
            style.rimTopShade = (float) s.optDouble("rimTopShade", style.rimTopShade);
            style.rimBottomShade = (float) s.optDouble("rimBottomShade", style.rimBottomShade);
            style.rimLeftShade = (float) s.optDouble("rimLeftShade", style.rimLeftShade);
            style.rimRightShade = (float) s.optDouble("rimRightShade", style.rimRightShade);
            style.cornerCutSize = (float) s.optDouble("cornerCutSize", style.cornerCutSize);
            style.cornerCutLift = (float) s.optDouble("cornerCutLift", style.cornerCutLift);
            style.cornerCutColor = styleColor(s, "cornerCutColor", style.cornerCutColor);
            style.silhouetteInset = (float) s.optDouble("silhouetteInset", style.silhouetteInset);
            style.silhouetteWidth = (float) s.optDouble("silhouetteWidth", style.silhouetteWidth);
            style.silhouetteTopColor = styleColor(s, "silhouetteTopColor", style.silhouetteTopColor);
            style.silhouetteDarkColor = styleColor(s, "silhouetteDarkColor", style.silhouetteDarkColor);
            style.capSize = (float) s.optDouble("capSize", style.capSize);
            style.capLightColor = styleColor(s, "capLightColor", style.capLightColor);
            style.capDarkColor = styleColor(s, "capDarkColor", style.capDarkColor);
            style.sideLeftShade = (float) s.optDouble("sideLeftShade", style.sideLeftShade);
            style.sideRightShade = (float) s.optDouble("sideRightShade", style.sideRightShade);
            style.sideBackShade = (float) s.optDouble("sideBackShade", style.sideBackShade);
            style.sideFrontShade = (float) s.optDouble("sideFrontShade", style.sideFrontShade);
            style.bevelThickness = (float) s.optDouble("bevelThickness", style.bevelThickness);
            style.bevelDrop = (float) s.optDouble("bevelDrop", style.bevelDrop);
            style.bevelTopColor = styleColor(s, "bevelTopColor", style.bevelTopColor);
            style.bevelSideColor = styleColor(s, "bevelSideColor", style.bevelSideColor);
            style.bevelTopShade = (float) s.optDouble("bevelTopShade", style.bevelTopShade);
            style.bevelRightShade = (float) s.optDouble("bevelRightShade", style.bevelRightShade);
            style.bevelFrontShade = (float) s.optDouble("bevelFrontShade", style.bevelFrontShade);
            out.put(name, style);
        }
    }

    /** Style colors are #aarrggbb (or #rrggbb, taken as opaque). */
    private static int styleColor(JSONObject object, String field, int fallback) throws Exception {
        if (!object.has(field)) {
            return fallback;
        }
        return parseColor(object.getString(field));
    }

    private static void readStates(JSONArray array, List<SceneState> out) throws Exception {
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            SceneState state = SceneState.fromJson(array.getJSONObject(i));
            for (int j = 0; j < out.size(); j++) {
                if (out.get(j).name.equals(state.name)) {
                    // Two states with one name would make the winner depend on
                    // which copy is examined; reject rather than pick silently.
                    throw new IllegalArgumentException("Duplicate state name '" + state.name + "'");
                }
            }
            out.add(state);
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
            region.enabled = object.optBoolean("enabled", true);
            region.pixelDetailAll = object.optBoolean("pixelDetailAll", false);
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
            placed.enabled = object.optBoolean("enabled", true);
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
            if (!placed.enabled) {
                object.put("enabled", false);
            }
            array.put(object);
        }
        return array;
    }

    private static JSONObject stylesJson(Map<String, ConnectedBlockStyle> styles) throws Exception {
        JSONObject object = new JSONObject();
        for (Map.Entry<String, ConnectedBlockStyle> entry : styles.entrySet()) {
            ConnectedBlockStyle v = entry.getValue();
            JSONObject s = new JSONObject();
            s.put("zBase", v.zBase);
            s.put("zTop", v.zTop);
            s.put("baseColor", colorString(v.baseColor));
            s.put("topInset", v.topInset);
            s.put("mergedTopShade", v.mergedTopShade);
            s.put("shadowSpread", v.shadowSpread);
            s.put("shadowDrop", v.shadowDrop);
            s.put("shadowWidthFactor", v.shadowWidthFactor);
            s.put("shadowDepthFactor", v.shadowDepthFactor);
            s.put("shadowColor", colorString(v.shadowColor));
            s.put("contactDrop", v.contactDrop);
            s.put("clampContactToBase", v.clampContactToBase);
            s.put("contactCenterColor", colorString(v.contactCenterColor));
            s.put("contactEdgeColor", colorString(v.contactEdgeColor));
            s.put("contactInset", v.contactInset);
            s.put("contactEdge", v.contactEdge);
            s.put("ambientGapColor", colorString(v.ambientGapColor));
            s.put("ambientGapSpread", v.ambientGapSpread);
            s.put("rimInset", v.rimInset);
            s.put("rimThickness", v.rimThickness);
            s.put("rimLift", v.rimLift);
            s.put("rimLightColor", colorString(v.rimLightColor));
            s.put("rimDarkColor", colorString(v.rimDarkColor));
            s.put("rimSideColor", colorString(v.rimSideColor));
            s.put("rimTopShade", v.rimTopShade);
            s.put("rimBottomShade", v.rimBottomShade);
            s.put("rimLeftShade", v.rimLeftShade);
            s.put("rimRightShade", v.rimRightShade);
            s.put("cornerCutSize", v.cornerCutSize);
            s.put("cornerCutLift", v.cornerCutLift);
            s.put("cornerCutColor", colorString(v.cornerCutColor));
            s.put("silhouetteInset", v.silhouetteInset);
            s.put("silhouetteWidth", v.silhouetteWidth);
            s.put("silhouetteTopColor", colorString(v.silhouetteTopColor));
            s.put("silhouetteDarkColor", colorString(v.silhouetteDarkColor));
            s.put("capSize", v.capSize);
            s.put("capLightColor", colorString(v.capLightColor));
            s.put("capDarkColor", colorString(v.capDarkColor));
            s.put("sideLeftShade", v.sideLeftShade);
            s.put("sideRightShade", v.sideRightShade);
            s.put("sideBackShade", v.sideBackShade);
            s.put("sideFrontShade", v.sideFrontShade);
            s.put("bevelThickness", v.bevelThickness);
            s.put("bevelDrop", v.bevelDrop);
            s.put("bevelTopColor", colorString(v.bevelTopColor));
            s.put("bevelSideColor", colorString(v.bevelSideColor));
            s.put("bevelTopShade", v.bevelTopShade);
            s.put("bevelRightShade", v.bevelRightShade);
            s.put("bevelFrontShade", v.bevelFrontShade);
            object.put(entry.getKey(), s);
        }
        return object;
    }

    private static String colorString(int argb) {
        return String.format(Locale.US, "#%08x", argb);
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
            if (!region.enabled) {
                object.put("enabled", false);
            }
            if (region.pixelDetailAll) {
                object.put("pixelDetailAll", true);
            }
            array.put(object);
        }
        return array;
    }

    /**
     * Every number the renderer needs to draw one connected block mesh. These
     * used to be four hardcoded value sets selected by comparing Tetris model
     * names inside VoxelBoyRenderer; now any profile can declare a style per
     * model name. Defaults are the values unnamed models always got.
     *
     * <p>The block itself is the merged top face and its side walls, and is
     * always drawn. Everything else is trim, and each piece of trim is optional:
     * a zero size or a fully transparent colour skips that layer entirely.
     *
     * <ul>
     *   <li>{@code shadowColor} 0 - no cast shadow
     *   <li>{@code contactCenterColor} and {@code contactEdgeColor} both 0 - no
     *       contact occlusion under the block
     *   <li>{@code ambientGapColor} 0 - no ambient wash
     *   <li>{@code bevelThickness} 0 - no chamfer between top face and walls
     *   <li>{@code rimThickness} 0 - no rim inside the top face
     *   <li>{@code cornerCutSize} 0 - no inner corner shadows
     *   <li>{@code silhouetteWidth} 0 - no edge highlight
     *   <li>{@code capSize} 0 - no corner caps
     * </ul>
     *
     * <p>The trim is drawn above the top face, so a game whose blocks carry
     * their own artwork - Dr. Mario's viruses have faces - needs to switch it
     * off rather than have it painted over.
     */
    static final class ConnectedBlockStyle {
        static final ConnectedBlockStyle DEFAULT = new ConnectedBlockStyle();

        float zBase = -0.018f;
        float zTop = 0.172f;
        int baseColor = 0xFF34730D;
        float topInset = 0f;
        float mergedTopShade = 1.30f;
        float shadowSpread = 0.095f;
        float shadowDrop = 0.046f;
        float shadowWidthFactor = 0.36f;
        float shadowDepthFactor = 0.28f;
        int shadowColor = 0x54000000;
        float contactDrop = 0.055f;
        boolean clampContactToBase = true;
        int contactCenterColor = 0x32000000;
        int contactEdgeColor = 0x24000000;
        float contactInset = 0.070f;
        float contactEdge = 0.105f;
        /** Zero disables the ambient gap wash entirely. */
        int ambientGapColor = 0;
        float ambientGapSpread = 0.050f;
        float rimInset = 0.060f;
        float rimThickness = 0.090f;
        float rimLift = 0.012f;
        int rimLightColor = 0xA096D034;
        int rimDarkColor = 0xA0143003;
        int rimSideColor = 0xB83F7C12;
        float rimTopShade = 0.92f;
        float rimBottomShade = 0.50f;
        float rimLeftShade = 0.54f;
        float rimRightShade = 0.76f;
        /** Zero disables inner corner cuts entirely. */
        float cornerCutSize = 0f;
        float cornerCutLift = 0.012f;
        int cornerCutColor = 0xA0143204;
        float silhouetteInset = 0.125f;
        float silhouetteWidth = 0.085f;
        int silhouetteTopColor = 0xB88FC431;
        int silhouetteDarkColor = 0xCC173704;
        float capSize = 0.190f;
        int capLightColor = 0xAA9ACD35;
        int capDarkColor = 0xBB123204;
        float sideLeftShade = 0.22f;
        float sideRightShade = 0.64f;
        float sideBackShade = 0.56f;
        float sideFrontShade = 0.24f;
        float bevelThickness = 0.130f;
        float bevelDrop = 0.042f;
        int bevelTopColor = 0xFF72AB21;
        int bevelSideColor = 0xFF2D650A;
        float bevelTopShade = 1.18f;
        float bevelRightShade = 0.88f;
        float bevelFrontShade = 0.62f;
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
        /** False when the model only exists for states that enable it. */
        boolean enabled = true;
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
        /** False when the region only exists for states that enable it. */
        boolean enabled = true;
        /**
         * Treat every tile in the region as pixel detail, whatever its key.
         * Menu and title screens draw their lettering from tile ranges that
         * differ per screen, so enumerating a font list cannot cover them.
         */
        boolean pixelDetailAll;

        boolean contains(int x, int y) {
            return x >= x1 && x <= x2 && y >= y1 && y <= y2;
        }
    }
}
