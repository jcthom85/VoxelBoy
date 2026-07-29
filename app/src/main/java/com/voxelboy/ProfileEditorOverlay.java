package com.voxelboy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

final class ProfileEditorOverlay extends View {
    interface Listener {
        void onSelectionChanged(Selection selection);
    }

    static final class Selection {
        final int x1;
        final int y1;
        final int x2;
        final int y2;
        final int tileId;
        /** Canonical identity; this is what authored profiles are keyed on. */
        final int tileKey;
        final SceneDecision.Info info;
        final int placedIndex;
        final String placedName;
        final int partIndex;

        Selection(int x1, int y1, int x2, int y2, int tileId, int tileKey, SceneDecision.Info info) {
            this(x1, y1, x2, y2, tileId, tileKey, info, -1, "", -1);
        }

        Selection(int x1, int y1, int x2, int y2, int tileId, int tileKey, SceneDecision.Info info,
                  int placedIndex, String placedName) {
            this(x1, y1, x2, y2, tileId, tileKey, info, placedIndex, placedName, -1);
        }

        Selection(int x1, int y1, int x2, int y2, int tileId, int tileKey, SceneDecision.Info info,
                  int placedIndex, String placedName, int partIndex) {
            this.x1 = Math.min(x1, x2);
            this.y1 = Math.min(y1, y2);
            this.x2 = Math.max(x1, x2);
            this.y2 = Math.max(y1, y2);
            this.tileId = tileId;
            this.tileKey = tileKey;
            this.info = info;
            this.placedIndex = placedIndex;
            this.placedName = placedName == null ? "" : placedName;
            this.partIndex = partIndex;
        }

        int width() {
            return x2 - x1 + 1;
        }

        int height() {
            return y2 - y1 + 1;
        }

        String label() {
            return String.format(Locale.US, "x%d y%d %dx%d tile $%02x", x1, y1, width(), height(), tileId);
        }

        String detailLabel() {
            if (placedIndex >= 0) {
                String part = partIndex >= 0 ? " part " + partIndex : "";
                return String.format(Locale.US, "placed %s  index %d%s  %s",
                        placedName, placedIndex, part, label());
            }
            if (info == null) {
                return label();
            }
            String region = info.region.isEmpty() ? "-" : info.region;
            String model = info.model.isEmpty() ? "-" : info.model;
            return String.format(Locale.US, "%s  model %s  h %.3f  %s%s%s%s%s",
                    label(), model, info.height,
                    info.flat ? "flat " : "",
                    info.hidden ? "hidden " : "",
                    info.pixelDetail ? "pix " : "",
                    info.voxelDetail ? "voxDetail " : "",
                    info.voxelSolid ? "solid " : "") + "region " + region;
        }
    }

    private final Paint gridPaint = new Paint();
    private final Paint placedPaint = new Paint();
    private final Paint selectedPlacedPaint = new Paint();
    private final Paint partPaint = new Paint();
    private final Paint selectedPartPaint = new Paint();
    private final Paint placedTextPaint = new Paint();
    private final Paint selectionPaint = new Paint();
    private final Paint textPaint = new Paint();
    private final int[] sceneData = new int[NativeEmulator.SCENE_INT_COUNT];
    private SceneProfile sceneProfile = SceneProfile.NONE;
    private Listener listener;
    private int startX = -1;
    private int startY = -1;
    private Selection selection;
    private int selectedPlacedIndex = -1;
    private int selectedPartIndex = -1;

    ProfileEditorOverlay(Context context) {
        super(context);
        setWillNotDraw(false);
        gridPaint.setColor(0x55FFFFFF);
        gridPaint.setStrokeWidth(1f);
        placedPaint.setColor(0xCC54D8FF);
        placedPaint.setStrokeWidth(3f);
        placedPaint.setStyle(Paint.Style.STROKE);
        selectedPlacedPaint.setColor(0xFFFFCC33);
        selectedPlacedPaint.setStrokeWidth(5f);
        selectedPlacedPaint.setStyle(Paint.Style.STROKE);
        partPaint.setColor(0xAAFF9F43);
        partPaint.setStrokeWidth(2f);
        partPaint.setStyle(Paint.Style.STROKE);
        selectedPartPaint.setColor(0xFFFF3B30);
        selectedPartPaint.setStrokeWidth(4f);
        selectedPartPaint.setStyle(Paint.Style.STROKE);
        placedTextPaint.setColor(0xFF9EEBFF);
        placedTextPaint.setTextSize(22f);
        placedTextPaint.setShadowLayer(3f, 1f, 1f, Color.BLACK);
        selectionPaint.setColor(0x66FFCC33);
        selectionPaint.setStyle(Paint.Style.FILL);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(30f);
        textPaint.setShadowLayer(3f, 1f, 1f, Color.BLACK);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setSceneData(int[] data) {
        if (data == null || data.length < sceneData.length) {
            return;
        }
        System.arraycopy(data, 0, sceneData, 0, sceneData.length);
        invalidate();
    }

    void setSceneProfile(SceneProfile sceneProfile) {
        this.sceneProfile = sceneProfile == null ? SceneProfile.NONE : sceneProfile;
        invalidate();
    }

    Selection selection() {
        return selection;
    }

    int selectedPlacedIndex() {
        return selectedPlacedIndex;
    }

    void setSelectedPlacedIndex(int index) {
        selectedPlacedIndex = index;
        selectedPartIndex = -1;
        invalidate();
    }

    int selectedPartIndex() {
        return selectedPartIndex;
    }

    void setSelectedPartIndex(int index) {
        selectedPartIndex = index;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float tileW = getWidth() / (float) NativeEmulator.SCENE_TILES_WIDE;
        float tileH = getHeight() / (float) NativeEmulator.SCENE_TILES_HIGH;
        for (int x = 0; x <= NativeEmulator.SCENE_TILES_WIDE; x++) {
            float gx = x * tileW;
            canvas.drawLine(gx, 0, gx, getHeight(), gridPaint);
        }
        for (int y = 0; y <= NativeEmulator.SCENE_TILES_HIGH; y++) {
            float gy = y * tileH;
            canvas.drawLine(0, gy, getWidth(), gy, gridPaint);
        }
        drawPlacedModels(canvas, tileW, tileH);
        if (selection != null) {
            canvas.drawRect(selection.x1 * tileW, selection.y1 * tileH,
                    (selection.x2 + 1) * tileW, (selection.y2 + 1) * tileH, selectionPaint);
            canvas.drawText(selection.detailLabel(), 18f, getHeight() - 24f, textPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int x = clamp((int) (event.getX() / Math.max(1f, getWidth()) * NativeEmulator.SCENE_TILES_WIDE),
                0, NativeEmulator.SCENE_TILES_WIDE - 1);
        int y = clamp((int) (event.getY() / Math.max(1f, getHeight()) * NativeEmulator.SCENE_TILES_HIGH),
                0, NativeEmulator.SCENE_TILES_HIGH - 1);
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            startX = x;
            startY = y;
            int placedIndex = placedModelAt(event.getX(), event.getY());
            if (placedIndex >= 0) {
                updatePlacedSelection(x, y, placedIndex, partAt(placedIndex, event.getX(), event.getY()));
                return true;
            }
            updateSelection(x, y);
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_MOVE || event.getAction() == MotionEvent.ACTION_UP) {
            if (selectedPlacedIndex >= 0 && startX == x && startY == y) {
                updatePlacedSelection(x, y, selectedPlacedIndex, selectedPartIndex);
                return true;
            }
            updateSelection(x, y);
            return true;
        }
        return true;
    }

    private void updateSelection(int x, int y) {
        selectedPlacedIndex = -1;
        selectedPartIndex = -1;
        int tileId = tileIdAt(x, y);
        int tileKey = tileKeyAt(x, y);
        selection = new Selection(startX < 0 ? x : startX, startY < 0 ? y : startY, x, y, tileId,
                tileKey, SceneDecision.forTile(sceneProfile, tileKey, x, y));
        if (listener != null) {
            listener.onSelectionChanged(selection);
        }
        invalidate();
    }

    private void updatePlacedSelection(int x, int y, int placedIndex, int partIndex) {
        selectedPlacedIndex = placedIndex;
        selectedPartIndex = partIndex;
        SceneProfile.PlacedModel placed = sceneProfile.placedModels.get(placedIndex);
        int tileId = tileIdAt(x, y);
        int tileKey = tileKeyAt(x, y);
        selection = new Selection(x, y, x, y, tileId, tileKey,
                SceneDecision.forTile(sceneProfile, tileKey, x, y),
                placedIndex, placed.name, partIndex);
        if (listener != null) {
            listener.onSelectionChanged(selection);
        }
        invalidate();
    }

    private int tileKeyAt(int x, int y) {
        int index = NativeEmulator.SCENE_HEADER_INTS
                + (y * NativeEmulator.SCENE_TILES_WIDE + x) * NativeEmulator.SCENE_TILE_INTS + 6;
        if (index < 0 || index >= sceneData.length) {
            return 0;
        }
        return sceneData[index];
    }

    private int tileIdAt(int x, int y) {
        int index = NativeEmulator.SCENE_HEADER_INTS
                + (y * NativeEmulator.SCENE_TILES_WIDE + x) * NativeEmulator.SCENE_TILE_INTS;
        if (index < 0 || index >= sceneData.length) {
            return 0;
        }
        return sceneData[index] & 0xFF;
    }

    private void drawPlacedModels(Canvas canvas, float tileW, float tileH) {
        for (int i = 0; i < sceneProfile.placedModels.size(); i++) {
            SceneProfile.PlacedModel placed = sceneProfile.placedModels.get(i);
            SceneProfile.TileModel model = sceneProfile.tileModels.get(placed.model);
            if (model == null || model.parts.isEmpty()) {
                continue;
            }
            float minX = Float.MAX_VALUE;
            float minY = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE;
            float maxY = -Float.MAX_VALUE;
            for (int j = 0; j < model.parts.size(); j++) {
                SceneProfile.ModelPart part = model.parts.get(j);
                minX = Math.min(minX, placed.x + part.x);
                minY = Math.min(minY, placed.y + part.y);
                maxX = Math.max(maxX, placed.x + part.x + part.width);
                maxY = Math.max(maxY, placed.y + part.y + part.depth);
            }
            float left = minX * tileW;
            float top = minY * tileH;
            float right = maxX * tileW;
            float bottom = maxY * tileH;
            canvas.drawRect(left, top, right, bottom,
                    i == selectedPlacedIndex ? selectedPlacedPaint : placedPaint);
            canvas.drawText(placed.name, left + 6f, Math.max(24f, top - 6f), placedTextPaint);
            if (i == selectedPlacedIndex) {
                drawModelParts(canvas, tileW, tileH, placed, model);
            }
        }
    }

    private void drawModelParts(Canvas canvas, float tileW, float tileH,
                                SceneProfile.PlacedModel placed, SceneProfile.TileModel model) {
        for (int i = 0; i < model.parts.size(); i++) {
            SceneProfile.ModelPart part = model.parts.get(i);
            float left = (placed.x + part.x) * tileW;
            float top = (placed.y + part.y) * tileH;
            float right = (placed.x + part.x + part.width) * tileW;
            float bottom = (placed.y + part.y + part.depth) * tileH;
            canvas.drawRect(left, top, right, bottom,
                    i == selectedPartIndex ? selectedPartPaint : partPaint);
            if (i == selectedPartIndex) {
                canvas.drawText("part " + i + " " + part.type, left + 6f,
                        Math.max(44f, top + 24f), placedTextPaint);
            }
        }
    }

    private int placedModelAt(float screenX, float screenY) {
        float tileW = getWidth() / (float) NativeEmulator.SCENE_TILES_WIDE;
        float tileH = getHeight() / (float) NativeEmulator.SCENE_TILES_HIGH;
        for (int i = sceneProfile.placedModels.size() - 1; i >= 0; i--) {
            Bounds bounds = placedBounds(sceneProfile.placedModels.get(i));
            if (bounds == null) {
                continue;
            }
            float left = bounds.minX * tileW;
            float top = bounds.minY * tileH;
            float right = bounds.maxX * tileW;
            float bottom = bounds.maxY * tileH;
            if (screenX >= left && screenX <= right && screenY >= top && screenY <= bottom) {
                return i;
            }
        }
        return -1;
    }

    private int partAt(int placedIndex, float screenX, float screenY) {
        if (placedIndex < 0 || placedIndex >= sceneProfile.placedModels.size()) {
            return -1;
        }
        SceneProfile.PlacedModel placed = sceneProfile.placedModels.get(placedIndex);
        SceneProfile.TileModel model = sceneProfile.tileModels.get(placed.model);
        if (model == null || model.parts.isEmpty()) {
            return -1;
        }
        float tileW = getWidth() / (float) NativeEmulator.SCENE_TILES_WIDE;
        float tileH = getHeight() / (float) NativeEmulator.SCENE_TILES_HIGH;
        for (int i = model.parts.size() - 1; i >= 0; i--) {
            SceneProfile.ModelPart part = model.parts.get(i);
            float left = (placed.x + part.x) * tileW;
            float top = (placed.y + part.y) * tileH;
            float right = (placed.x + part.x + part.width) * tileW;
            float bottom = (placed.y + part.y + part.depth) * tileH;
            if (screenX >= left && screenX <= right && screenY >= top && screenY <= bottom) {
                return i;
            }
        }
        return -1;
    }

    private Bounds placedBounds(SceneProfile.PlacedModel placed) {
        SceneProfile.TileModel model = sceneProfile.tileModels.get(placed.model);
        if (model == null || model.parts.isEmpty()) {
            return null;
        }
        Bounds bounds = new Bounds();
        for (int j = 0; j < model.parts.size(); j++) {
            SceneProfile.ModelPart part = model.parts.get(j);
            bounds.minX = Math.min(bounds.minX, placed.x + part.x);
            bounds.minY = Math.min(bounds.minY, placed.y + part.y);
            bounds.maxX = Math.max(bounds.maxX, placed.x + part.x + part.width);
            bounds.maxY = Math.max(bounds.maxY, placed.y + part.y + part.depth);
        }
        return bounds;
    }

    private static final class Bounds {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
