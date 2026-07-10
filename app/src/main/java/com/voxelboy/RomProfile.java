package com.voxelboy;

final class RomProfile {
    static final RomProfile GENERIC = new RomProfile("Generic 2D fallback", 0.08f, 0.10f, 0.92f);

    final String name;
    final float depthBias;
    final float spriteLift;
    final float cameraTilt;

    RomProfile(String name, float depthBias, float spriteLift, float cameraTilt) {
        this.name = name;
        this.depthBias = depthBias;
        this.spriteLift = spriteLift;
        this.cameraTilt = cameraTilt;
    }
}
