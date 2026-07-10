package com.voxelboy;

final class SceneDecision {
    private SceneDecision() {
    }

    static Info forTile(SceneProfile profile, int tileId, int x, int y) {
        if (profile == null) {
            profile = SceneProfile.NONE;
        }
        SceneProfile.Region region = regionFor(profile, x, y);
        Float regionHeight = region == null ? null : region.heightOverrides.get(tileId & 0xFF);
        Float exactHeight = profile.heightOverrides.get(tileId & 0xFF);
        float height = regionHeight != null ? regionHeight
                : exactHeight != null ? exactHeight
                : defaultHeight(profile, tileId);
        String model = null;
        if (region != null) {
            model = region.modelTiles.get(tileId & 0xFF);
        }
        if (model == null) {
            model = profile.modelTiles.get(tileId & 0xFF);
        }
        boolean hidden = profile.hidden.contains(tileId & 0xFF)
                || (region != null && region.hidden.contains(tileId & 0xFF));
        boolean flat = !hidden && (height <= profile.flatHeight + 0.003f
                || profile.floor.contains(tileId & 0xFF)
                || profile.water.contains(tileId & 0xFF)
                || profile.ui.contains(tileId & 0xFF));
        boolean pixelDetail = profile.pixelDetail.contains(tileId & 0xFF)
                || (region != null && region.pixelDetail.contains(tileId & 0xFF));
        boolean voxelDetail = profile.voxelDetail.contains(tileId & 0xFF)
                || (region != null && region.voxelDetail.contains(tileId & 0xFF));
        boolean voxelSolid = region != null && region.voxelSolid.contains(tileId & 0xFF);
        return new Info(region == null ? "" : region.name, model == null ? "" : model,
                height, flat, hidden, pixelDetail, voxelDetail, voxelSolid);
    }

    private static SceneProfile.Region regionFor(SceneProfile profile, int x, int y) {
        for (int i = 0; i < profile.regions.size(); i++) {
            SceneProfile.Region region = profile.regions.get(i);
            if (region.contains(x, y)) {
                return region;
            }
        }
        return null;
    }

    private static float defaultHeight(SceneProfile profile, int tileId) {
        int key = tileId & 0xFF;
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
