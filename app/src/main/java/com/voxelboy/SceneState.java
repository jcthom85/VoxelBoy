package com.voxelboy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * A named, profile-authored description of one recognizable screen - gameplay,
 * pause, game over - matched against a resolved {@link SceneModel} frame.
 *
 * <p>Rules are compiled here once when the profile is parsed and evaluated with
 * no per-frame allocation. Every primitive reads only information the scene
 * model already resolved from the captured frame: tile keys, window presence,
 * visible sprite count. Nothing reads wall-clock time, file names, or renderer
 * state, so the same resolved frame always matches the same state.
 *
 * <p>Parsing is strict. An unknown operator, a missing field, or an
 * out-of-range coordinate throws instead of compiling into a rule that
 * silently never - or worse, always - matches. A profile containing a
 * malformed state is rejected exactly the way any other malformed profile is.
 */
final class SceneState {
    final String name;
    final int priority;
    private final Rule match;
    private final Apply apply;

    private SceneState(String name, int priority, Rule match, Apply apply) {
        this.name = name;
        this.priority = priority;
        this.match = match;
        this.apply = apply;
    }

    static SceneState fromJson(JSONObject object) throws Exception {
        String name = object.optString("name", "").trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("A state requires a non-empty name");
        }
        JSONObject match = object.optJSONObject("match");
        if (match == null) {
            throw new IllegalArgumentException("State '" + name + "' requires a match rule");
        }
        JSONObject applyObject = object.optJSONObject("apply");
        return new SceneState(name, object.optInt("priority", 0), parseRule(match),
                applyObject == null ? null : Apply.fromJson(applyObject));
    }

    boolean matches(SceneModel model) {
        return match.matches(model);
    }

    /** The state's presentation overrides, or null when it declares none. */
    Apply apply() {
        return apply;
    }

    JSONObject toJson() throws Exception {
        JSONObject object = new JSONObject();
        object.put("name", name);
        object.put("priority", priority);
        object.put("match", match.toJson());
        if (apply != null) {
            object.put("apply", apply.toJson());
        }
        return object;
    }

    /**
     * Presentation a state applies while active: named base regions and placed
     * models toggled on or off, plus optional camera overrides. Everything is
     * parsed here once with the profile; per-frame consumers only read the
     * precompiled result. Referenced names are validated against the profile
     * after parsing, so a typo cannot silently toggle nothing.
     */
    static final class Apply {
        final java.util.List<String> enableRegions = new java.util.ArrayList<>();
        final java.util.List<String> disableRegions = new java.util.ArrayList<>();
        final java.util.Map<String, Boolean> placedModels = new java.util.HashMap<>();
        /** Camera overrides; NaN means "inherit the base profile value". */
        float yaw = Float.NaN;
        float pitch = Float.NaN;
        float depthSkew = Float.NaN;
        float depthLift = Float.NaN;
        float scale = Float.NaN;
        float offsetX = Float.NaN;
        float offsetY = Float.NaN;

        static Apply fromJson(JSONObject object) throws Exception {
            Apply apply = new Apply();
            readNames(object.optJSONArray("enableRegions"), apply.enableRegions);
            readNames(object.optJSONArray("disableRegions"), apply.disableRegions);
            JSONObject placed = object.optJSONObject("placedModels");
            if (placed != null) {
                JSONArray names = placed.names();
                for (int i = 0; names != null && i < names.length(); i++) {
                    String name = names.getString(i);
                    apply.placedModels.put(name, placed.getBoolean(name));
                }
            }
            JSONObject camera = object.optJSONObject("camera");
            if (camera != null) {
                apply.yaw = (float) camera.optDouble("yaw", Double.NaN);
                apply.pitch = (float) camera.optDouble("pitch", Double.NaN);
                apply.depthSkew = (float) camera.optDouble("depthSkew", Double.NaN);
                apply.depthLift = (float) camera.optDouble("depthLift", Double.NaN);
                apply.scale = (float) camera.optDouble("scale", Double.NaN);
                apply.offsetX = (float) camera.optDouble("offsetX", Double.NaN);
                apply.offsetY = (float) camera.optDouble("offsetY", Double.NaN);
            }
            return apply;
        }

        private static void readNames(JSONArray array, java.util.List<String> out) throws Exception {
            for (int i = 0; array != null && i < array.length(); i++) {
                String value = array.getString(i).trim();
                if (!value.isEmpty()) {
                    out.add(value);
                }
            }
        }

        JSONObject toJson() throws Exception {
            JSONObject object = new JSONObject();
            if (!enableRegions.isEmpty()) {
                object.put("enableRegions", new JSONArray(enableRegions));
            }
            if (!disableRegions.isEmpty()) {
                object.put("disableRegions", new JSONArray(disableRegions));
            }
            if (!placedModels.isEmpty()) {
                JSONObject placed = new JSONObject();
                for (java.util.Map.Entry<String, Boolean> entry : placedModels.entrySet()) {
                    placed.put(entry.getKey(), entry.getValue());
                }
                object.put("placedModels", placed);
            }
            JSONObject camera = new JSONObject();
            putIfSet(camera, "yaw", yaw);
            putIfSet(camera, "pitch", pitch);
            putIfSet(camera, "depthSkew", depthSkew);
            putIfSet(camera, "depthLift", depthLift);
            putIfSet(camera, "scale", scale);
            putIfSet(camera, "offsetX", offsetX);
            putIfSet(camera, "offsetY", offsetY);
            if (camera.length() > 0) {
                object.put("camera", camera);
            }
            return object;
        }

        private static void putIfSet(JSONObject object, String field, float value) throws Exception {
            if (!Float.isNaN(value)) {
                object.put(field, value);
            }
        }
    }

    private static Rule parseRule(JSONObject rule) throws Exception {
        JSONArray names = rule.names();
        if (names == null || names.length() != 1) {
            throw new IllegalArgumentException(
                    "A match rule must have exactly one operator: " + rule);
        }
        String operator = names.getString(0);
        switch (operator) {
            case "all":
                return new Compound(true, parseRules(rule.getJSONArray("all")));
            case "any":
                return new Compound(false, parseRules(rule.getJSONArray("any")));
            case "not":
                return new Not(parseRule(rule.getJSONObject("not")));
            case "tileAt":
                return parseTileAt(rule.getJSONObject("tileAt"));
            case "count":
                return parseCount(rule.getJSONObject("count"));
            case "windowVisible":
                return new WindowVisible(rule.getBoolean("windowVisible"));
            case "spriteCount":
                return parseSpriteCount(rule.getJSONObject("spriteCount"));
            default:
                throw new IllegalArgumentException("Unknown match operator '" + operator + "'");
        }
    }

    private static Rule[] parseRules(JSONArray array) throws Exception {
        if (array.length() == 0) {
            throw new IllegalArgumentException("all/any requires at least one rule");
        }
        Rule[] rules = new Rule[array.length()];
        for (int i = 0; i < array.length(); i++) {
            rules[i] = parseRule(array.getJSONObject(i));
        }
        return rules;
    }

    private static Rule parseTileAt(JSONObject object) throws Exception {
        int x = requireInt(object, "x", 0, SceneModel.TILES_WIDE - 1);
        int y = requireInt(object, "y", 0, SceneModel.TILES_HIGH - 1);
        return new TileAt(x, y, parseKey(object));
    }

    private static Rule parseCount(JSONObject object) throws Exception {
        int key = parseKey(object);
        boolean hasRegion = object.has("x") || object.has("y")
                || object.has("w") || object.has("h");
        int x = 0;
        int y = 0;
        int w = SceneModel.TILES_WIDE;
        int h = SceneModel.TILES_HIGH;
        if (hasRegion) {
            if (!object.has("x") || !object.has("y") || !object.has("w") || !object.has("h")) {
                throw new IllegalArgumentException("A count region requires all of x, y, w, h");
            }
            x = requireInt(object, "x", 0, SceneModel.TILES_WIDE - 1);
            y = requireInt(object, "y", 0, SceneModel.TILES_HIGH - 1);
            w = requireInt(object, "w", 1, SceneModel.TILES_WIDE - x);
            h = requireInt(object, "h", 1, SceneModel.TILES_HIGH - y);
        }
        Bounds bounds = parseBounds(object, "count");
        return new Count(key, x, y, w, h, hasRegion, bounds);
    }

    private static Rule parseSpriteCount(JSONObject object) throws Exception {
        return new SpriteCount(parseBounds(object, "spriteCount"));
    }

    /** Tile keys use the same hex form as the profile's tile sets. */
    private static int parseKey(JSONObject object) throws Exception {
        if (!object.has("key")) {
            throw new IllegalArgumentException("Missing tile key in " + object);
        }
        String value = object.getString("key").trim().toLowerCase(Locale.US);
        int key = Integer.parseInt(value, 16);
        if (key < 0 || key >= TileKey.KEY_SPACE) {
            throw new IllegalArgumentException("Tile key out of range: " + value);
        }
        return key;
    }

    private static int requireInt(JSONObject object, String field, int min, int max) throws Exception {
        if (!object.has(field)) {
            throw new IllegalArgumentException("Missing '" + field + "' in " + object);
        }
        int value = object.getInt(field);
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    "'" + field + "' = " + value + " outside [" + min + ", " + max + "]");
        }
        return value;
    }

    private static Bounds parseBounds(JSONObject object, String operator) throws Exception {
        boolean hasMin = object.has("min");
        boolean hasMax = object.has("max");
        if (!hasMin && !hasMax) {
            throw new IllegalArgumentException(operator + " requires min and/or max");
        }
        int min = hasMin ? object.getInt("min") : 0;
        int max = hasMax ? object.getInt("max") : Integer.MAX_VALUE;
        if (min < 0 || max < min) {
            throw new IllegalArgumentException(
                    operator + " bounds invalid: min " + min + ", max " + max);
        }
        return new Bounds(min, max, hasMin, hasMax);
    }

    /** Inclusive occurrence bounds; the has* flags keep serialization faithful. */
    private static final class Bounds {
        final int min;
        final int max;
        final boolean hasMin;
        final boolean hasMax;

        Bounds(int min, int max, boolean hasMin, boolean hasMax) {
            this.min = min;
            this.max = max;
            this.hasMin = hasMin;
            this.hasMax = hasMax;
        }

        boolean contains(int value) {
            return value >= min && value <= max;
        }

        void writeTo(JSONObject object) throws Exception {
            if (hasMin) {
                object.put("min", min);
            }
            if (hasMax) {
                object.put("max", max);
            }
        }
    }

    private abstract static class Rule {
        abstract boolean matches(SceneModel model);

        abstract JSONObject toJson() throws Exception;
    }

    private static final class TileAt extends Rule {
        private final int x;
        private final int y;
        private final int key;

        TileAt(int x, int y, int key) {
            this.x = x;
            this.y = y;
            this.key = key;
        }

        @Override
        boolean matches(SceneModel model) {
            return model.keyAt(x, y) == key;
        }

        @Override
        JSONObject toJson() throws Exception {
            JSONObject inner = new JSONObject();
            inner.put("x", x);
            inner.put("y", y);
            inner.put("key", String.format(Locale.US, "%04x", key));
            return new JSONObject().put("tileAt", inner);
        }
    }

    private static final class Count extends Rule {
        private final int key;
        private final int x;
        private final int y;
        private final int w;
        private final int h;
        private final boolean explicitRegion;
        private final Bounds bounds;

        Count(int key, int x, int y, int w, int h, boolean explicitRegion, Bounds bounds) {
            this.key = key;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.explicitRegion = explicitRegion;
            this.bounds = bounds;
        }

        @Override
        boolean matches(SceneModel model) {
            int occurrences = 0;
            for (int ty = y; ty < y + h; ty++) {
                for (int tx = x; tx < x + w; tx++) {
                    if (model.keyAt(tx, ty) == key) {
                        occurrences++;
                    }
                }
            }
            return bounds.contains(occurrences);
        }

        @Override
        JSONObject toJson() throws Exception {
            JSONObject inner = new JSONObject();
            inner.put("key", String.format(Locale.US, "%04x", key));
            if (explicitRegion) {
                inner.put("x", x);
                inner.put("y", y);
                inner.put("w", w);
                inner.put("h", h);
            }
            bounds.writeTo(inner);
            return new JSONObject().put("count", inner);
        }
    }

    private static final class WindowVisible extends Rule {
        private final boolean expected;

        WindowVisible(boolean expected) {
            this.expected = expected;
        }

        @Override
        boolean matches(SceneModel model) {
            return model.windowVisible() == expected;
        }

        @Override
        JSONObject toJson() throws Exception {
            return new JSONObject().put("windowVisible", expected);
        }
    }

    private static final class SpriteCount extends Rule {
        private final Bounds bounds;

        SpriteCount(Bounds bounds) {
            this.bounds = bounds;
        }

        @Override
        boolean matches(SceneModel model) {
            return bounds.contains(model.visibleSpriteCount());
        }

        @Override
        JSONObject toJson() throws Exception {
            JSONObject inner = new JSONObject();
            bounds.writeTo(inner);
            return new JSONObject().put("spriteCount", inner);
        }
    }

    private static final class Compound extends Rule {
        private final boolean requireAll;
        private final Rule[] rules;

        Compound(boolean requireAll, Rule[] rules) {
            this.requireAll = requireAll;
            this.rules = rules;
        }

        @Override
        boolean matches(SceneModel model) {
            if (requireAll) {
                for (int i = 0; i < rules.length; i++) {
                    if (!rules[i].matches(model)) {
                        return false;
                    }
                }
                return true;
            }
            for (int i = 0; i < rules.length; i++) {
                if (rules[i].matches(model)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        JSONObject toJson() throws Exception {
            JSONArray array = new JSONArray();
            for (int i = 0; i < rules.length; i++) {
                array.put(rules[i].toJson());
            }
            return new JSONObject().put(requireAll ? "all" : "any", array);
        }
    }

    private static final class Not extends Rule {
        private final Rule rule;

        Not(Rule rule) {
            this.rule = rule;
        }

        @Override
        boolean matches(SceneModel model) {
            return !rule.matches(model);
        }

        @Override
        JSONObject toJson() throws Exception {
            return new JSONObject().put("not", rule.toJson());
        }
    }
}
