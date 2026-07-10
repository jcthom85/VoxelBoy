package com.voxelboy;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

final class SceneProfileRepository {
    private final List<SceneProfile> profiles = new ArrayList<>();

    SceneProfileRepository(Context context) {
        loadExternalProfiles(context);
        loadBundledProfiles(context);
    }

    SceneProfile match(RomInfo info) {
        for (SceneProfile profile : profiles) {
            if (profile.matches(info)) {
                return profile;
            }
        }
        return SceneProfile.NONE;
    }

    private void loadBundledProfiles(Context context) {
        try {
            String[] files = context.getAssets().list("profiles");
            if (files == null) {
                return;
            }
            for (String file : files) {
                if (!file.endsWith(".json")) {
                    continue;
                }
                try (InputStream input = context.getAssets().open("profiles/" + file)) {
                    profiles.add(SceneProfile.fromJson(readAll(input)));
                }
            }
        } catch (Exception ignored) {
            profiles.clear();
        }
    }

    private void loadExternalProfiles(Context context) {
        File root = context.getExternalFilesDir(null);
        File directory = root == null ? new File(context.getFilesDir(), "profiles") : new File(root, "profiles");
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (!file.isFile() || !file.getName().endsWith(".json")) {
                continue;
            }
            try (InputStream input = new FileInputStream(file)) {
                profiles.add(SceneProfile.fromJson(readAll(input)));
            } catch (Exception ignored) {
            }
        }
    }

    private static String readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        return output.toString("UTF-8");
    }
}
