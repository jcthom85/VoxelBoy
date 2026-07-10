package com.voxelboy;

import java.util.Locale;

final class ProfileMatcher {
    private ProfileMatcher() {
    }

    static RomProfile match(RomInfo info) {
        String haystack = ((info.title == null ? "" : info.title) + " " + info.fileName).toUpperCase(Locale.US);
        if (haystack.contains("ZELDA") || haystack.contains("LINK")) {
            return new RomProfile("Top-down adventure profile", 0.18f, 0.15f, 0.82f);
        }
        if (haystack.contains("POKEMON") || haystack.contains("DRAGON WARRIOR")
                || haystack.contains("FINAL FANTASY") || haystack.contains("GREAT GREED")) {
            return new RomProfile("Top-down RPG profile", 0.16f, 0.14f, 0.84f);
        }
        if (haystack.contains("MARIO") || haystack.contains("MEGAMAN") || haystack.contains("KIRBY")
                || haystack.contains("WARIO") || haystack.contains("SHANTAE")) {
            return new RomProfile("Side-scroller profile stub", 0.12f, 0.10f, 0.90f);
        }
        if (haystack.contains("TETRIS") || haystack.contains("PICROSS") || haystack.contains("PUZZLE")) {
            return new RomProfile("Puzzle profile stub", 0.05f, 0.06f, 0.96f);
        }
        return RomProfile.GENERIC;
    }
}
