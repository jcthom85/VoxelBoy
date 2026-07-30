package com.voxelboy;

/**
 * Authored-rule view of a single tile, used by the profile editor and scene
 * captures. {@link SceneModel} is authoritative for rendering; this resolves the
 * same authored precedence for one tile without the whole-frame heuristics, and
 * SceneModelAgreementTest pins the two together.
 */
final class SceneDecision {
    private SceneDecision() {
    }

    static Info forTile(SceneProfile profile, int tileKey, int x, int y) {
        return forTile(profile, null, tileKey, x, y);
    }

    /**
     * @param activeRegions regions in effect for the frame's active state, or
     *                      null to use the profile's base list. Callers that
     *                      have a resolved {@link SceneModel} should pass its
     *                      {@link SceneModel#activeRegions()}, or a state that
     *                      toggles regions would be reported wrongly.
     */
    static Info forTile(SceneProfile profile, java.util.List<SceneProfile.Region> activeRegions,
                        int tileKey, int x, int y) {
        if (profile == null) {
            profile = SceneProfile.NONE;
        }
        java.util.List<SceneProfile.Region> regions =
                activeRegions == null ? profile.regions : activeRegions;
        SceneProfile.Region region = regionFor(regions, x, y);
        boolean isHidden = profile.hidden.contains(tileKey)
                || (region != null && region.hidden.contains(tileKey));
        Float regionHeight = region == null ? null : region.heightOverrides.get(tileKey);
        Float exactHeight = profile.heightOverrides.get(tileKey);
        // A hidden tile is never drawn, so it has no height. Reporting one made
        // this disagree with SceneModel.
        float height = isHidden ? 0f
                : regionHeight != null ? regionHeight
                : exactHeight != null ? exactHeight
                : defaultHeight(profile, tileKey);
        String model = null;
        if (region != null) {
            model = region.modelTiles.get(tileKey);
        }
        if (model == null) {
            model = profile.modelTiles.get(tileKey);
        }
        boolean hidden = isHidden;
        boolean flat = !hidden && (height <= profile.flatHeight + 0.003f
                || profile.floor.contains(tileKey)
                || profile.water.contains(tileKey)
                || profile.ui.contains(tileKey));
        boolean pixelDetail = profile.pixelDetail.contains(tileKey)
                || (region != null && (region.pixelDetailAll || region.pixelDetail.contains(tileKey)));
        boolean voxelDetail = profile.voxelDetail.contains(tileKey)
                || (region != null && region.voxelDetail.contains(tileKey));
        boolean voxelSolid = region != null && region.voxelSolid.contains(tileKey);
        return new Info(region == null ? "" : region.name, model == null ? "" : model,
                height, flat, hidden, pixelDetail, voxelDetail, voxelSolid);
    }

    private static SceneProfile.Region regionFor(java.util.List<SceneProfile.Region> regions, int x, int y) {
        for (int i = 0; i < regions.size(); i++) {
            SceneProfile.Region region = regions.get(i);
            if (region.contains(x, y)) {
                return region;
            }
        }
        return null;
    }

    private static float defaultHeight(SceneProfile profile, int tileKey) {
        int key = tileKey;
        if (profile.floor.contains(key) || profile.ui.contains(key)) {
            return profile.flatHeight;
        }
        if (profile.water.contains(key)) {
            return profile.waterHeight;
        }
        if (profile.solid.contains(key)) {
            return 0.125f;
        }
        if (profile.low.contains(key)) {
            return 0.032f;
        }
        if (profile.mid.contains(key)) {
            return 0.062f;
        }
        if (profile.high.contains(key)) {
            return 0.105f;
        }
        return profile.flatHeight;
    }

    static final class Info {
        final String region;
        final String model;
        final float height;
        final boolean flat;
        final boolean hidden;
        final boolean pixelDetail;
        final boolean voxelDetail;
        final boolean voxelSolid;

        Info(String region, String model, float height, boolean flat, boolean hidden,
             boolean pixelDetail, boolean voxelDetail, boolean voxelSolid) {
            this.region = region;
            this.model = model;
            this.height = height;
            this.flat = flat;
            this.hidden = hidden;
            this.pixelDetail = pixelDetail;
            this.voxelDetail = voxelDetail;
            this.voxelSolid = voxelSolid;
        }
    }
}
