package com.voxelboy;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.graphics.Color;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class MainActivity extends Activity {
    private static final String TAG = "VoxelBoyActivity";
    private static final int REQUEST_ROM = 1001;
    private static final String EXTRA_DEV_MODE = "voxelboy.devMode";
    private static final String EXTRA_SAVE_STATE = "voxelboy.saveState";
    private static final String EXTRA_LOAD_STATE = "voxelboy.loadState";
    private static final String EXTRA_CAPTURE_SCENE = "voxelboy.captureScene";
    private static final String EXTRA_RESET_VIEW = "voxelboy.resetView";
    private static final String EXTRA_PAUSE_EMULATION = "voxelboy.pauseEmulation";
    private static final String EXTRA_RESUME_EMULATION = "voxelboy.resumeEmulation";
    private static final String EXTRA_STEP_FRAME = "voxelboy.stepFrame";
    private static final String EXTRA_CAPTURE_DELAY_MS = "voxelboy.captureDelayMs";
    /**
     * Button mask held while paused, using {@link NativeEmulator}'s bit order.
     * Stepping frames with buttons held is the only way to drive the game
     * deterministically; sending key events relies on wall-clock timing and
     * cannot land on a chosen frame of a short animation.
     */
    private static final String EXTRA_SET_BUTTONS = "voxelboy.setButtons";
    /** Frames to advance in one go, so a whole input can be applied at once. */
    private static final String EXTRA_STEP_FRAMES = "voxelboy.stepFrames";
    private static final int MAX_AUTOMATION_STEP_FRAMES = 600;

    private EmulationRuntime runtime;
    private GLSurfaceView glView;
    private VoxelBoyRenderer renderer;
    private TextView status;
    private TextView loadingOverlay;
    private LinearLayout toolbar;
    private View toolbarContainer;
    private LinearLayout editorPanel;
    private TextView editorTitle;
    private TextView editorDetails;
    private Spinner materialSpinner;
    private ProfileEditorOverlay editorOverlay;
    private RomInfo currentRom;
    private RomProfile currentRomProfile = RomProfile.GENERIC;
    private SceneProfileRepository sceneProfiles;
    private SceneProfile currentSceneProfile = SceneProfile.NONE;
    private String currentLoadDetails = "";
    private int hardwareButtonMask = 0;
    private boolean devMode = false;
    private int cameraPreset = 0;
    private float sceneTouchStartX;
    private float sceneTouchStartY;
    private float sceneViewYaw;
    private float sceneViewPitch;
    private float sceneViewStartYaw;
    private float sceneViewStartPitch;
    private boolean sceneDragging;
    private boolean sceneLongPressArmed;
    private ProfileEditorOverlay.Selection currentSelection;
    private boolean bindingEditorPanel = false;
    private final List<String> undoProfiles = new ArrayList<>();
    private final int[] sceneSnapshot = new int[NativeEmulator.SCENE_INT_COUNT];
    private static final String[] MATERIALS = {
            "", "plasticPanel", "recess", "labelPlate", "beveledBlock", "rim"
    };
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable sceneLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sceneLongPressArmed || sceneDragging) {
                return;
            }
            sceneLongPressArmed = false;
            setDevMode(!devMode);
        }
    };
    private final Runnable hideLoadingOverlayRunnable = new Runnable() {
        @Override
        public void run() {
            if (loadingOverlay != null) {
                loadingOverlay.setVisibility(View.GONE);
            }
        }
    };
    private final Runnable debugTicker = new Runnable() {
        @Override
        public void run() {
            if (currentRom != null && runtime != null && runtime.isRomLoaded()) {
                String summary = currentRom.title + " - " + ProfileMatcher.match(currentRom).name
                        + " - " + runtime.timingSummary() + " - " + renderer.debugSummary() + currentLoadDetails;
                updateStatus(summary);
                // Also logged, because the status view is GONE outside dev mode
                // and so invisible to uiautomator - which is the only way to
                // read timings back from a physical device.
                if (BuildConfig.DEBUG) {
                    Log.i(TAG, summary);
                }
                if (editorOverlay != null && devMode) {
                    renderer.copySceneData(sceneSnapshot);
                    editorOverlay.setSceneData(sceneSnapshot);
                }
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        runtime = new EmulationRuntime();
        runtime.setBootRoms(readAsset("bootroms/dmg_boot.bin"), readAsset("bootroms/cgb_boot.bin"));
        renderer = new VoxelBoyRenderer(runtime);
        sceneProfiles = new SceneProfileRepository(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(30, 37, 48));

        HorizontalScrollView toolbarScroll = new HorizontalScrollView(this);
        toolbarContainer = toolbarScroll;
        toolbarScroll.setHorizontalScrollBarEnabled(false);
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setPadding(dp(8), dp(8), dp(8), dp(2));
        toolbarScroll.addView(toolbar, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(toolbarScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58)));

        FrameLayout screenShell = new FrameLayout(this);
        screenShell.setPadding(dp(12), dp(8), dp(12), dp(8));
        root.addView(screenShell, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(3);
        renderer.setShaderSources(readAssetText("shaders/scene.vert"),
                readAssetText("shaders/scene.frag"));
        glView.setRenderer(renderer);
        // Driven by vsync rather than a 16ms handler post. The renderer consumes
        // completed emulator snapshots, so the two run independently.
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        installSceneTouchControls();
        screenShell.addView(glView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        loadingOverlay = new TextView(this);
        loadingOverlay.setTextColor(Color.rgb(190, 214, 142));
        loadingOverlay.setTextSize(18f);
        loadingOverlay.setGravity(Gravity.CENTER);
        loadingOverlay.setBackgroundColor(Color.rgb(12, 16, 20));
        loadingOverlay.setText("VoxelBoy\nLoading ROM...");
        screenShell.addView(loadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        editorOverlay = new ProfileEditorOverlay(this);
        editorOverlay.setListener(selection -> {
            currentSelection = selection;
            updateStatus(selection.label());
            updateEditorPanel();
        });
        editorOverlay.setOnLongClickListener(v -> {
            setDevMode(false);
            return true;
        });
        screenShell.addView(editorOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(11f);
        status.setMaxLines(1);
        status.setPadding(dp(10), dp(4), dp(10), dp(4));
        status.setText("VoxelBoy - choose a .gb or .gbc ROM");
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(26)));

        editorPanel = new LinearLayout(this);
        editorPanel.setOrientation(LinearLayout.VERTICAL);
        editorPanel.setPadding(dp(8), dp(4), dp(8), dp(6));
        editorPanel.setBackgroundColor(Color.rgb(24, 30, 39));
        root.addView(editorPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));
        buildEditorPanel();

        addToolbarButton("ROM", v -> openRomPicker());
        addToolbarButton("TEST", v -> loadFirstTestRom());
        addToolbarButton("CAP", v -> captureScene());
        addToolbarButton("DIAG", v -> diagnoseModels());
        addToolbarButton("CAM", v -> cycleCamera());
        addToolbarButton("DEP", v -> cycleDepth());
        addToolbarButton("PM", v -> cyclePlacedModel());
        addToolbarButton("X-", v -> nudgePlacedModel(-0.10f, 0f));
        addToolbarButton("X+", v -> nudgePlacedModel(0.10f, 0f));
        addToolbarButton("Y-", v -> nudgePlacedModel(0f, -0.10f));
        addToolbarButton("Y+", v -> nudgePlacedModel(0f, 0.10f));
        addToolbarButton("PART", v -> cycleModelPart());
        addToolbarButton("PX-", v -> editModelPart(-0.05f, 0f, 0f, 0f, 0f));
        addToolbarButton("PX+", v -> editModelPart(0.05f, 0f, 0f, 0f, 0f));
        addToolbarButton("PY-", v -> editModelPart(0f, -0.05f, 0f, 0f, 0f));
        addToolbarButton("PY+", v -> editModelPart(0f, 0.05f, 0f, 0f, 0f));
        addToolbarButton("PW-", v -> editModelPart(0f, 0f, -0.05f, 0f, 0f));
        addToolbarButton("PW+", v -> editModelPart(0f, 0f, 0.05f, 0f, 0f));
        addToolbarButton("PH-", v -> editModelPart(0f, 0f, 0f, -0.05f, 0f));
        addToolbarButton("PH+", v -> editModelPart(0f, 0f, 0f, 0.05f, 0f));
        addToolbarButton("Z-", v -> editModelPart(0f, 0f, 0f, 0f, -0.01f));
        addToolbarButton("Z+", v -> editModelPart(0f, 0f, 0f, 0f, 0.01f));
        addToolbarButton("MAT", v -> cycleModelPartMaterial());
        addToolbarButton("SAVE", v -> saveCompatibleState());
        addToolbarButton("REL", v -> reloadProfiles());
        addToolbarButton("EXP", v -> exportProfile());
        addToolbarButton("VOX", v -> addRegion("voxelSolid"));
        addToolbarButton("PIX", v -> addRegion("pixelDetail"));
        addToolbarButton("UI", v -> addRegion("ui"));
        addToolbarButton("HIDE", v -> setDevMode(false));

        ControlsView controls = new ControlsView(this);
        controls.setListener(mask -> {
            runtime.setButtons(mask);
            // Test tooling injects real touchscreen events and reads this back
            // from logcat. Keep the evidence surface out of release builds.
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "Touch buttons mask=" + mask);
            }
        });
        root.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(260)));

        setContentView(root);
        setDevMode(false);
        if (BuildConfig.DEBUG) {
            loadFirstTestRom();
            handleCommandIntent(getIntent(), true);
        }
        handler.postDelayed(debugTicker, 1000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        glView.onResume();
        runtime.resume();
    }

    @Override
    protected void onPause() {
        runtime.pause();
        runtime.saveRam();
        glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        runtime.close();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleCommandIntent(intent, false);
    }

    // Automation surface for tools/*.ps1. MainActivity is exported, so this stays
    // out of release builds entirely rather than being a control channel any
    // installed app could drive.
    private void handleCommandIntent(Intent intent, boolean fromCreate) {
        if (!BuildConfig.DEBUG || intent == null) {
            return;
        }
        if (intent.getBooleanExtra(EXTRA_DEV_MODE, false)) {
            setDevMode(true);
        }
        if (intent.getBooleanExtra(EXTRA_PAUSE_EMULATION, false)) {
            runtime.setAutomationPaused(true);
        } else if (intent.getBooleanExtra(EXTRA_RESUME_EMULATION, false)) {
            runtime.setAutomationPaused(false);
        }
        if (intent.getBooleanExtra(EXTRA_RESET_VIEW, false)) {
            resetSceneView();
        }
        if (!fromCreate && intent.getBooleanExtra(EXTRA_LOAD_STATE, false)) {
            handler.post(this::loadCompatibleState);
        }
        // Buttons are set after the pause handling above, because pausing
        // releases every button; setting them first would be undone.
        if (intent.hasExtra(EXTRA_SET_BUTTONS)) {
            final int mask = intent.getIntExtra(EXTRA_SET_BUTTONS, 0) & 0xFF;
            handler.post(() -> runtime.setButtons(mask));
        }
        if (intent.getBooleanExtra(EXTRA_STEP_FRAME, false)) {
            handler.post(runtime::stepFrameForAutomation);
        }
        int stepFrames = intent.getIntExtra(EXTRA_STEP_FRAMES, 0);
        if (stepFrames > 0) {
            final int frames = Math.min(stepFrames, MAX_AUTOMATION_STEP_FRAMES);
            handler.post(() -> {
                for (int i = 0; i < frames; i++) {
                    runtime.stepFrameForAutomation();
                }
            });
        }
        if (intent.getBooleanExtra(EXTRA_SAVE_STATE, false)) {
            handler.post(this::saveCompatibleState);
        }
        if (intent.getBooleanExtra(EXTRA_CAPTURE_SCENE, false)) {
            int delayMs = Math.max(0, Math.min(5000,
                    intent.getIntExtra(EXTRA_CAPTURE_DELAY_MS, 500)));
            handler.postDelayed(this::captureScene, delayMs);
        }
        Log.i(TAG, "Handled command intent: dev=" + intent.getBooleanExtra(EXTRA_DEV_MODE, false)
                + " save=" + intent.getBooleanExtra(EXTRA_SAVE_STATE, false)
                + " load=" + intent.getBooleanExtra(EXTRA_LOAD_STATE, false)
                + " capture=" + intent.getBooleanExtra(EXTRA_CAPTURE_SCENE, false)
                + " paused=" + intent.getBooleanExtra(EXTRA_PAUSE_EMULATION, false));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_ROM && resultCode == RESULT_OK && data != null && data.getData() != null) {
            loadRom(data.getData());
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int button = buttonForKeyCode(event.getKeyCode());
        if (button == 0 || runtime == null) {
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            hardwareButtonMask |= button;
            runtime.setButtons(hardwareButtonMask);
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            hardwareButtonMask &= ~button;
            runtime.setButtons(hardwareButtonMask);
            return true;
        }
        return true;
    }

    private void openRomPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/octet-stream", "application/zip"});
        startActivityForResult(intent, REQUEST_ROM);
    }

    private void loadRom(Uri uri) {
        try {
            byte[] bytes = readAll(uri);
            String name = displayName(uri);
            loadRomBytes(name, bytes);
        } catch (Exception ex) {
            updateStatus("ROM load failed: " + ex.getMessage());
        }
    }

    private void loadFirstTestRom() {
        showLoadingOverlay("VoxelBoy\nLooking for ROM...");
        List<File> roms = new ArrayList<>();
        collectRoms(new File(getFilesDir(), "roms"), roms);
        File externalRoot = getExternalFilesDir(null);
        if (externalRoot != null) {
            collectRoms(new File(externalRoot, "roms"), roms);
        }
        collectRoms(new File("/sdcard/Download/VoxelBoy/roms"), roms);
        if (roms.isEmpty()) {
            updateStatus("No test ROMs found. Use ROM or push to Android/data/com.voxelboy/files/roms.");
            showLoadingOverlay("No ROM found\nPush a .gb or .gbc file");
            return;
        }

        File preferred = roms.get(0);
        for (File rom : roms) {
            String name = rom.getName().toUpperCase(Locale.US);
            if (name.contains("TETRIS")) {
                preferred = rom;
                break;
            }
        }
        if (!preferred.getName().toUpperCase(Locale.US).contains("TETRIS")) {
            for (File rom : roms) {
                String name = rom.getName().toUpperCase(Locale.US);
                if (name.contains("LINK'S AWAKENING DX") || name.contains("LINK'S AWAKENING")) {
                    preferred = rom;
                    break;
                }
            }
        }

        try (InputStream input = new FileInputStream(preferred);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            loadRomBytes(preferred.getName(), output.toByteArray(), preferred);
        } catch (Exception ex) {
            updateStatus("Test ROM load failed: " + ex.getMessage());
        }
    }

    private void loadRomBytes(String name, byte[] bytes) {
        loadRomBytes(name, bytes, null);
    }

    private void loadRomBytes(String name, byte[] bytes, File sourceFile) {
        showLoadingOverlay("VoxelBoy\nLoading " + name);
        currentRom = RomInfo.fromBytes(name, bytes);
        currentRomProfile = ProfileMatcher.match(currentRom);
        currentSceneProfile = sceneProfiles.match(currentRom);
        undoProfiles.clear();
        renderer.setProfile(currentRomProfile);
        renderer.setSceneProfile(currentSceneProfile);
        editorOverlay.setSceneProfile(currentSceneProfile);
        updateEditorPanel();
        File saveFile = new File(getFilesDir(), "saves/" + currentRom.stableBaseName() + ".srm");
        File parent = saveFile.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        String companionStatus = "";
        File companionSave = findCompanion(sourceFile, ".srm");
        if (companionSave != null) {
            try {
                copyFile(companionSave, saveFile);
                companionStatus += " - SRAM " + companionSave.getName();
            } catch (Exception ex) {
                companionStatus += " - SRAM copy failed";
            }
        }
        boolean loaded = runtime.loadRom(bytes, !currentRom.colorCapable, saveFile.getAbsolutePath());
        File companionState = loaded ? findStateCompanion(sourceFile) : null;
        if (companionState != null) {
            boolean stateLoaded = runtime.loadState(companionState.getAbsolutePath());
            companionStatus += stateLoaded ? " - state " + companionState.getName() : " - state incompatible";
        }
        updateStatus(loaded
                ? currentRom.title + " - " + currentRomProfile.name + " - "
                    + currentSceneProfile.name + " - CRC " + Long.toHexString(currentRom.crc32)
                    + companionStatus
                : "Failed to load " + name);
        currentLoadDetails = companionStatus;
        if (loaded) {
            handler.removeCallbacks(hideLoadingOverlayRunnable);
            handler.postDelayed(hideLoadingOverlayRunnable, 2600);
        } else {
            showLoadingOverlay("Failed to load\n" + name);
        }
    }

    private void showLoadingOverlay(String text) {
        handler.removeCallbacks(hideLoadingOverlayRunnable);
        if (loadingOverlay != null) {
            loadingOverlay.setText(text);
            loadingOverlay.setVisibility(View.VISIBLE);
        }
    }

    private void saveCompatibleState() {
        if (currentRom == null || runtime == null || !runtime.isRomLoaded()) {
            updateStatus("No loaded ROM to save state");
            return;
        }
        File root = getExternalFilesDir(null);
        File stateDir = root == null ? new File(getFilesDir(), "states") : new File(root, "states");
        if (!stateDir.exists()) {
            stateDir.mkdirs();
        }
        File stateFile = new File(stateDir, currentRom.stableBaseName() + ".state");
        boolean saved = runtime.saveState(stateFile.getAbsolutePath());
        currentLoadDetails = saved ? " - saved state " + stateFile.getName() : " - state save failed";
        updateStatus(currentRom.title + currentLoadDetails + " in " + stateDir.getAbsolutePath());
    }

    private void loadCompatibleState() {
        if (currentRom == null || runtime == null || !runtime.isRomLoaded()) {
            updateStatus("No loaded ROM to load state");
            return;
        }
        File root = getExternalFilesDir(null);
        File stateDir = root == null ? new File(getFilesDir(), "states") : new File(root, "states");
        File stateFile = new File(stateDir, currentRom.stableBaseName() + ".state");
        boolean loaded = stateFile.isFile() && runtime.loadState(stateFile.getAbsolutePath());
        currentLoadDetails = loaded ? " - loaded state " + stateFile.getName() : " - state load failed";
        updateStatus(currentRom.title + currentLoadDetails);
    }

    private void captureScene() {
        if (currentRom == null || runtime == null || !runtime.isRomLoaded()) {
            updateStatus("No loaded ROM to capture");
            return;
        }
        try {
            File root = getExternalFilesDir(null);
            File captureDir = root == null
                    ? new File(getFilesDir(), "captures")
                    : new File(root, "captures");
            File capture = SceneCaptureWriter.write(captureDir, runtime, currentRom, currentRomProfile, currentSceneProfile);
            updateStatus("Captured " + capture.getName() + " in " + capture.getParent());
        } catch (Exception ex) {
            updateStatus("Capture failed: " + ex.getMessage());
        }
    }

    private void setDevMode(boolean enabled) {
        devMode = enabled;
        int visibility = enabled ? View.VISIBLE : View.GONE;
        toolbarContainer.setVisibility(visibility);
        toolbar.setVisibility(visibility);
        status.setVisibility(visibility);
        editorPanel.setVisibility(visibility);
        editorOverlay.setVisibility(visibility);
        if (enabled) {
            renderer.copySceneData(sceneSnapshot);
            editorOverlay.setSceneData(sceneSnapshot);
            updateStatus(currentRom == null
                    ? "VoxelBoy dev mode - choose or push a ROM"
                    : currentRom.title + " - " + renderer.debugSummary() + currentLoadDetails);
        }
    }

    private void installSceneTouchControls() {
        glView.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    setSceneTouchIntercept(view, true);
                    sceneTouchStartX = event.getX();
                    sceneTouchStartY = event.getY();
                    sceneViewStartYaw = sceneViewYaw;
                    sceneViewStartPitch = sceneViewPitch;
                    sceneDragging = false;
                    sceneLongPressArmed = true;
                    handler.removeCallbacks(sceneLongPressRunnable);
                    handler.postDelayed(sceneLongPressRunnable, 650);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    setSceneTouchIntercept(view, true);
                    updateSceneDrag(view, event.getX(), event.getY());
                    return true;
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(sceneLongPressRunnable);
                    if (sceneDragging) {
                        updateSceneDrag(view, event.getX(), event.getY());
                    }
                    boolean wasTap = sceneLongPressArmed && !sceneDragging;
                    sceneLongPressArmed = false;
                    setSceneTouchIntercept(view, false);
                    if (wasTap) {
                        resetSceneView();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(sceneLongPressRunnable);
                    sceneLongPressArmed = false;
                    sceneDragging = false;
                    setSceneTouchIntercept(view, false);
                    return true;
                default:
                    return true;
            }
        });
    }

    private void updateSceneDrag(View view, float x, float y) {
        float dx = x - sceneTouchStartX;
        float dy = y - sceneTouchStartY;
        if (!sceneDragging && Math.hypot(dx, dy) < dp(2)) {
            return;
        }
        sceneDragging = true;
        sceneLongPressArmed = false;
        handler.removeCallbacks(sceneLongPressRunnable);
        float width = Math.max(1f, view.getWidth());
        float height = Math.max(1f, view.getHeight());
        sceneViewYaw = clampFloat(sceneViewStartYaw + dx / width * 1.250f, -0.450f, 0.450f);
        sceneViewPitch = clampFloat(sceneViewStartPitch - dy / height * 0.950f, -0.360f, 0.360f);
        applySceneViewTransform();
    }

    private void setSceneTouchIntercept(View view, boolean disallow) {
        ViewParent parent = view.getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }

    private void resetSceneView() {
        sceneViewYaw = 0f;
        sceneViewPitch = 0f;
        renderer.resetViewTransform();
        updateStatus("Scene view reset");
        glView.requestRender();
    }

    private void applySceneViewTransform() {
        renderer.setViewTransform(0f, 0f, sceneViewYaw, sceneViewPitch);
        glView.requestRender();
    }

    private void updateStatus(String text) {
        if (status != null) {
            status.setText(text);
        }
    }

    private void addToolbarButton(String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(12f);
        button.setOnClickListener(listener);
        toolbar.addView(button, new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildEditorPanel() {
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        editorPanel.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        editorTitle = new TextView(this);
        editorTitle.setTextColor(Color.WHITE);
        editorTitle.setTextSize(12f);
        editorTitle.setGravity(Gravity.CENTER_VERTICAL);
        topRow.addView(editorTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        topRow.addView(editorButton("PM", v -> cyclePlacedModel()), smallButtonParams());
        topRow.addView(editorButton("PART", v -> cycleModelPart()), smallButtonParams());
        topRow.addView(editorButton("UNDO", v -> undoProfileEdit()), wideButtonParams());
        topRow.addView(editorButton("SAVE", v -> exportProfile()), wideButtonParams());

        LinearLayout moveRow = new LinearLayout(this);
        moveRow.setOrientation(LinearLayout.HORIZONTAL);
        editorPanel.addView(moveRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
        moveRow.addView(label("Pos"), labelParams());
        moveRow.addView(editorButton("X-", v -> nudgePlacedModel(-0.10f, 0f)), smallButtonParams());
        moveRow.addView(editorButton("X+", v -> nudgePlacedModel(0.10f, 0f)), smallButtonParams());
        moveRow.addView(editorButton("Y-", v -> nudgePlacedModel(0f, -0.10f)), smallButtonParams());
        moveRow.addView(editorButton("Y+", v -> nudgePlacedModel(0f, 0.10f)), smallButtonParams());
        moveRow.addView(editorButton("CAP", v -> captureScene()), smallButtonParams());

        LinearLayout partRow = new LinearLayout(this);
        partRow.setOrientation(LinearLayout.HORIZONTAL);
        editorPanel.addView(partRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
        partRow.addView(label("Part"), labelParams());
        partRow.addView(editorButton("PX-", v -> editModelPart(-0.05f, 0f, 0f, 0f, 0f)), smallButtonParams());
        partRow.addView(editorButton("PX+", v -> editModelPart(0.05f, 0f, 0f, 0f, 0f)), smallButtonParams());
        partRow.addView(editorButton("PY-", v -> editModelPart(0f, -0.05f, 0f, 0f, 0f)), smallButtonParams());
        partRow.addView(editorButton("PY+", v -> editModelPart(0f, 0.05f, 0f, 0f, 0f)), smallButtonParams());
        partRow.addView(editorButton("W-", v -> editModelPart(0f, 0f, -0.05f, 0f, 0f)), smallButtonParams());
        partRow.addView(editorButton("W+", v -> editModelPart(0f, 0f, 0.05f, 0f, 0f)), smallButtonParams());

        LinearLayout depthRow = new LinearLayout(this);
        depthRow.setOrientation(LinearLayout.HORIZONTAL);
        editorPanel.addView(depthRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
        depthRow.addView(editorButton("D-", v -> editModelPart(0f, 0f, 0f, -0.05f, 0f)), smallButtonParams());
        depthRow.addView(editorButton("D+", v -> editModelPart(0f, 0f, 0f, 0.05f, 0f)), smallButtonParams());
        depthRow.addView(editorButton("Z-", v -> editModelPart(0f, 0f, 0f, 0f, -0.01f)), smallButtonParams());
        depthRow.addView(editorButton("Z+", v -> editModelPart(0f, 0f, 0f, 0f, 0.01f)), smallButtonParams());
        depthRow.addView(label("Mat"), labelParams());
        materialSpinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, MATERIALS);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        materialSpinner.setAdapter(adapter);
        materialSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!bindingEditorPanel) {
                    setSelectedPartMaterial(MATERIALS[position]);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        depthRow.addView(materialSpinner, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        editorDetails = new TextView(this);
        editorDetails.setTextColor(0xFFE7EDF5);
        editorDetails.setTextSize(11f);
        editorDetails.setMaxLines(1);
        editorPanel.addView(editorDetails, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));
        updateEditorPanel();
    }

    private Button editorButton(String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(10f);
        button.setAllCaps(false);
        button.setOnClickListener(listener);
        return button;
    }

    private TextView label(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(0xFFE7EDF5);
        label.setGravity(Gravity.CENTER);
        label.setTextSize(11f);
        return label;
    }

    private LinearLayout.LayoutParams smallButtonParams() {
        return new LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private LinearLayout.LayoutParams wideButtonParams() {
        return new LinearLayout.LayoutParams(dp(70), ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private LinearLayout.LayoutParams labelParams() {
        return new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private void updateEditorPanel() {
        if (editorTitle == null || editorDetails == null || materialSpinner == null) {
            return;
        }
        bindingEditorPanel = true;
        SceneProfile.PlacedModel placed = selectedPlacedModel();
        SceneProfile.TileModel model = selectedTileModel();
        SceneProfile.ModelPart part = selectedModelPart();
        if (placed == null) {
            editorTitle.setText("Editor: tap or PM-select a placed model");
        } else {
            editorTitle.setText(String.format(Locale.US, "Editor: %s  %.1f,%.1f",
                    placed.name, placed.x, placed.y));
        }
        if (part == null) {
            editorDetails.setText(model == null ? "No part selected" : "Tap a part or press PART");
            materialSpinner.setSelection(0, false);
        } else {
            int partIndex = editorOverlay.selectedPartIndex();
            editorDetails.setText(partStatus("Part", part, partIndex));
            materialSpinner.setSelection(materialIndex(part.material), false);
        }
        bindingEditorPanel = false;
    }

    private void reloadProfiles() {
        sceneProfiles = new SceneProfileRepository(this);
        undoProfiles.clear();
        if (currentRom != null) {
            currentSceneProfile = sceneProfiles.match(currentRom);
            renderer.setSceneProfile(currentSceneProfile);
            editorOverlay.setSceneProfile(currentSceneProfile);
        }
        updateEditorPanel();
        updateStatus("Reloaded profiles - " + currentSceneProfile.name);
    }

    private void addRegion(String mode) {
        if (currentRom == null || currentSelection == null) {
            updateStatus("Select a tile region first");
            return;
        }
        ensureEditableProfile();
        SceneProfile.Region region = new SceneProfile.Region();
        region.name = mode + " $" + hex(currentSelection.tileId) + " "
                + currentSelection.x1 + "," + currentSelection.y1;
        region.x1 = currentSelection.x1;
        region.y1 = currentSelection.y1;
        region.x2 = currentSelection.x2;
        region.y2 = currentSelection.y2;
        if ("voxelSolid".equals(mode)) {
            region.voxelSolid.add(currentSelection.tileKey);
            region.heightOverrides.put(currentSelection.tileKey, 0.070f);
        } else {
            region.pixelDetail.add(currentSelection.tileKey);
            region.heightOverrides.put(currentSelection.tileKey, 0.002f);
        }
        pushUndoProfile();
        currentSceneProfile.regions.add(region);
        applyProfileEdit();
        updateStatus("Added " + mode + " region " + currentSelection.label());
    }

    private void diagnoseModels() {
        if (currentRom == null || renderer == null) {
            updateStatus("No loaded ROM for diagnostics");
            return;
        }
        renderer.copySceneData(sceneSnapshot);
        Map<String, Integer> models = new LinkedHashMap<>();
        Map<String, Integer> regions = new LinkedHashMap<>();
        int tileStart = NativeEmulator.SCENE_HEADER_INTS;
        for (int y = 0; y < NativeEmulator.SCENE_TILES_HIGH; y++) {
            for (int x = 0; x < NativeEmulator.SCENE_TILES_WIDE; x++) {
                int offset = tileStart + (y * NativeEmulator.SCENE_TILES_WIDE + x) * NativeEmulator.SCENE_TILE_INTS;
                int tileKey = sceneSnapshot[offset + 6];
                SceneDecision.Info info = SceneDecision.forTile(currentSceneProfile, tileKey, x, y);
                if (!info.model.isEmpty()) {
                    increment(models, info.model);
                }
                if (!info.region.isEmpty()) {
                    increment(regions, info.region);
                }
            }
        }
        updateStatus("Models " + summary(models)
                + " | Placed " + placedSummary()
                + " | Regions " + summary(regions));
    }

    private String placedSummary() {
        if (currentSceneProfile == null || currentSceneProfile.placedModels.isEmpty()) {
            return "-";
        }
        StringBuilder builder = new StringBuilder();
        int shown = 0;
        for (SceneProfile.PlacedModel placed : currentSceneProfile.placedModels) {
            if (shown > 0) {
                builder.append(", ");
            }
            builder.append(placed.name).append('@')
                    .append(String.format(Locale.US, "%.1f,%.1f", placed.x, placed.y));
            shown++;
            if (shown == 3 && currentSceneProfile.placedModels.size() > shown) {
                builder.append(", +").append(currentSceneProfile.placedModels.size() - shown);
                break;
            }
        }
        return builder.toString();
    }

    private void cyclePlacedModel() {
        if (currentSceneProfile == null || currentSceneProfile.placedModels.isEmpty()) {
            updateStatus("No placed models in current profile");
            return;
        }
        int next = editorOverlay.selectedPlacedIndex() + 1;
        if (next >= currentSceneProfile.placedModels.size()) {
            next = 0;
        }
        editorOverlay.setSelectedPlacedIndex(next);
        SceneProfile.PlacedModel placed = currentSceneProfile.placedModels.get(next);
        updateEditorPanel();
        updateStatus(placedStatus("Selected", placed));
    }

    private void nudgePlacedModel(float dx, float dy) {
        if (currentRom == null) {
            updateStatus("No loaded ROM");
            return;
        }
        ensureEditableProfile();
        int index = editorOverlay.selectedPlacedIndex();
        if (index < 0 || index >= currentSceneProfile.placedModels.size()) {
            updateStatus("Select a placed model first, or tap PM");
            return;
        }
        SceneProfile.PlacedModel placed = currentSceneProfile.placedModels.get(index);
        pushUndoProfile();
        placed.x = roundTenths(placed.x + dx);
        placed.y = roundTenths(placed.y + dy);
        applyProfileEdit();
        editorOverlay.setSelectedPlacedIndex(index);
        glView.requestRender();
        updateStatus(placedStatus("Nudged", placed));
    }

    private void cycleModelPart() {
        SceneProfile.TileModel model = selectedTileModel();
        if (model == null || model.parts.isEmpty()) {
            updateStatus("Select a placed model first");
            return;
        }
        int next = editorOverlay.selectedPartIndex() + 1;
        if (next >= model.parts.size()) {
            next = 0;
        }
        editorOverlay.setSelectedPartIndex(next);
        updateEditorPanel();
        updateStatus(partStatus("Selected", model.parts.get(next), next));
    }

    private void editModelPart(float dx, float dy, float dWidth, float dDepth, float dzTop) {
        if (currentRom == null) {
            updateStatus("No loaded ROM");
            return;
        }
        ensureEditableProfile();
        SceneProfile.TileModel model = selectedTileModel();
        int partIndex = editorOverlay.selectedPartIndex();
        if (model == null || partIndex < 0 || partIndex >= model.parts.size()) {
            updateStatus("Select a placed model part first, or tap PART");
            return;
        }
        SceneProfile.ModelPart part = model.parts.get(partIndex);
        pushUndoProfile();
        part.x = roundHundredths(part.x + dx);
        part.y = roundHundredths(part.y + dy);
        part.width = Math.max(0.02f, roundHundredths(part.width + dWidth));
        part.depth = Math.max(0.02f, roundHundredths(part.depth + dDepth));
        part.zTop = roundHundredths(part.zTop + dzTop);
        applyProfileEdit();
        editorOverlay.setSelectedPlacedIndex(editorOverlay.selectedPlacedIndex());
        editorOverlay.setSelectedPartIndex(partIndex);
        glView.requestRender();
        updateStatus(partStatus("Edited", part, partIndex));
    }

    private void cycleModelPartMaterial() {
        if (currentRom == null) {
            updateStatus("No loaded ROM");
            return;
        }
        ensureEditableProfile();
        SceneProfile.TileModel model = selectedTileModel();
        int partIndex = editorOverlay.selectedPartIndex();
        if (model == null || partIndex < 0 || partIndex >= model.parts.size()) {
            updateStatus("Select a placed model part first, or tap PART");
            return;
        }
        SceneProfile.ModelPart part = model.parts.get(partIndex);
        pushUndoProfile();
        part.material = nextMaterial(part.material);
        applyProfileEdit();
        editorOverlay.setSelectedPlacedIndex(editorOverlay.selectedPlacedIndex());
        editorOverlay.setSelectedPartIndex(partIndex);
        glView.requestRender();
        updateStatus(partStatus("Material", part, partIndex));
    }

    private void setSelectedPartMaterial(String material) {
        if (currentRom == null) {
            updateStatus("No loaded ROM");
            return;
        }
        ensureEditableProfile();
        SceneProfile.ModelPart part = selectedModelPart();
        int partIndex = editorOverlay.selectedPartIndex();
        if (part == null) {
            updateStatus("Select a placed model part first");
            return;
        }
        String value = material == null ? "" : material;
        String current = part.material == null ? "" : part.material;
        if (value.equals(current)) {
            return;
        }
        pushUndoProfile();
        part.material = value;
        applyProfileEdit();
        editorOverlay.setSelectedPlacedIndex(editorOverlay.selectedPlacedIndex());
        editorOverlay.setSelectedPartIndex(partIndex);
        glView.requestRender();
        updateStatus(partStatus("Material", part, partIndex));
    }

    private SceneProfile.TileModel selectedTileModel() {
        if (currentSceneProfile == null) {
            return null;
        }
        SceneProfile.PlacedModel placed = selectedPlacedModel();
        if (placed == null) {
            return null;
        }
        return currentSceneProfile.tileModels.get(placed.model);
    }

    private SceneProfile.PlacedModel selectedPlacedModel() {
        if (currentSceneProfile == null) {
            return null;
        }
        int placedIndex = editorOverlay.selectedPlacedIndex();
        if (placedIndex < 0 || placedIndex >= currentSceneProfile.placedModels.size()) {
            return null;
        }
        return currentSceneProfile.placedModels.get(placedIndex);
    }

    private SceneProfile.ModelPart selectedModelPart() {
        SceneProfile.TileModel model = selectedTileModel();
        int partIndex = editorOverlay.selectedPartIndex();
        if (model == null || partIndex < 0 || partIndex >= model.parts.size()) {
            return null;
        }
        return model.parts.get(partIndex);
    }

    private String partStatus(String verb, SceneProfile.ModelPart part, int partIndex) {
        String material = part.material == null || part.material.isEmpty() ? "-" : part.material;
        return String.format(Locale.US, "%s part %d %s mat %s xy %.2f,%.2f wh %.2f,%.2f z %.2f",
                verb, partIndex, part.type, material, part.x, part.y, part.width, part.depth, part.zTop);
    }

    private static String nextMaterial(String material) {
        String value = material == null ? "" : material;
        switch (value) {
            case "":
                return "plasticPanel";
            case "plasticPanel":
                return "recess";
            case "recess":
                return "labelPlate";
            case "labelPlate":
                return "beveledBlock";
            case "beveledBlock":
                return "rim";
            case "rim":
                return "";
            default:
                return "";
        }
    }

    private static int materialIndex(String material) {
        String value = material == null ? "" : material;
        for (int i = 0; i < MATERIALS.length; i++) {
            if (MATERIALS[i].equals(value)) {
                return i;
            }
        }
        return 0;
    }

    private String placedStatus(String verb, SceneProfile.PlacedModel placed) {
        return String.format(Locale.US, "%s %s %s at %.1f,%.1f",
                verb, placed.name, placed.model, placed.x, placed.y);
    }

    private static float roundTenths(float value) {
        return Math.round(value * 10f) / 10f;
    }

    private static float roundHundredths(float value) {
        return Math.round(value * 100f) / 100f;
    }

    private static float clampFloat(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private void cycleCamera() {
        if (currentRom == null) {
            updateStatus("No loaded ROM");
            return;
        }
        ensureEditableProfile();
        cameraPreset = (cameraPreset + 1) % 4;
        switch (cameraPreset) {
            case 0:
                currentSceneProfile.cameraYaw = 0.016f;
                currentSceneProfile.cameraPitch = 1.38f;
                currentSceneProfile.screenOffsetY = 0.03f;
                break;
            case 1:
                currentSceneProfile.cameraYaw = 0.000f;
                currentSceneProfile.cameraPitch = 1.42f;
                currentSceneProfile.screenOffsetY = 0.02f;
                break;
            case 2:
                currentSceneProfile.cameraYaw = 0.028f;
                currentSceneProfile.cameraPitch = 1.34f;
                currentSceneProfile.screenOffsetY = 0.04f;
                break;
            default:
                currentSceneProfile.cameraYaw = -0.012f;
                currentSceneProfile.cameraPitch = 1.38f;
                currentSceneProfile.screenOffsetY = 0.03f;
                break;
        }
        renderer.setSceneProfile(currentSceneProfile);
        editorOverlay.setSceneProfile(currentSceneProfile);
        updateEditorPanel();
        updateStatus(String.format(Locale.US, "Camera preset %d yaw %.3f pitch %.2f",
                cameraPreset, currentSceneProfile.cameraYaw, currentSceneProfile.cameraPitch));
    }

    private void cycleDepth() {
        if (currentRom == null) {
            updateStatus("No loaded ROM");
            return;
        }
        ensureEditableProfile();
        if (currentSceneProfile.depthLift < 0.95f) {
            currentSceneProfile.depthLift = 1.12f;
            currentSceneProfile.depthSkew = 0.110f;
        } else if (currentSceneProfile.depthLift < 1.30f) {
            currentSceneProfile.depthLift = 1.38f;
            currentSceneProfile.depthSkew = 0.145f;
        } else {
            currentSceneProfile.depthLift = 0.92f;
            currentSceneProfile.depthSkew = 0.090f;
        }
        renderer.setSceneProfile(currentSceneProfile);
        editorOverlay.setSceneProfile(currentSceneProfile);
        updateEditorPanel();
        updateStatus(String.format(Locale.US, "Depth lift %.2f skew %.3f",
                currentSceneProfile.depthLift, currentSceneProfile.depthSkew));
    }

    private static void increment(Map<String, Integer> values, String key) {
        Integer count = values.get(key);
        values.put(key, count == null ? 1 : count + 1);
    }

    private static String summary(Map<String, Integer> values) {
        if (values.isEmpty()) {
            return "-";
        }
        StringBuilder builder = new StringBuilder();
        int shown = 0;
        for (Map.Entry<String, Integer> entry : values.entrySet()) {
            if (shown > 0) {
                builder.append(", ");
            }
            builder.append(entry.getKey()).append(':').append(entry.getValue());
            shown++;
            if (shown == 4 && values.size() > shown) {
                builder.append(", +").append(values.size() - shown);
                break;
            }
        }
        return builder.toString();
    }

    /**
     * Swaps the shared heuristic placeholder for a profile the editor can write
     * into.
     *
     * <p>Deliberately does not hand it to the renderer. {@link
     * VoxelBoyRenderer#setSceneProfile} drops the settled per-tile heights, and
     * this runs often enough that doing so mid-sequence changed the rendered
     * result and cost the render goldens their determinism. The renderer keeps
     * the heuristic profile until a real edit is made, which draws the same
     * frame either way now that an empty profile no longer suppresses the
     * heuristics - see {@link SceneProfile#describesScene()}.
     */
    private void ensureEditableProfile() {
        if (currentSceneProfile == null || !currentSceneProfile.isAuthored()) {
            currentSceneProfile = SceneProfile.forRom(currentRom);
        }
    }

    private void pushUndoProfile() {
        if (currentSceneProfile == null || !currentSceneProfile.isAuthored()) {
            return;
        }
        try {
            undoProfiles.add(currentSceneProfile.toJson());
            if (undoProfiles.size() > 40) {
                undoProfiles.remove(0);
            }
        } catch (Exception ignored) {
        }
    }

    private void undoProfileEdit() {
        if (undoProfiles.isEmpty()) {
            updateStatus("Nothing to undo");
            return;
        }
        try {
            int placedIndex = editorOverlay.selectedPlacedIndex();
            int partIndex = editorOverlay.selectedPartIndex();
            currentSceneProfile = SceneProfile.fromJson(undoProfiles.remove(undoProfiles.size() - 1));
            applyProfileEdit();
            if (placedIndex >= currentSceneProfile.placedModels.size()) {
                placedIndex = currentSceneProfile.placedModels.size() - 1;
            }
            editorOverlay.setSelectedPlacedIndex(placedIndex);
            SceneProfile.TileModel model = selectedTileModel();
            if (model != null && partIndex >= 0 && partIndex < model.parts.size()) {
                editorOverlay.setSelectedPartIndex(partIndex);
            }
            updateEditorPanel();
            glView.requestRender();
            updateStatus("Undid profile edit");
        } catch (Exception ex) {
            updateStatus("Undo failed: " + ex.getMessage());
        }
    }

    private void applyProfileEdit() {
        renderer.setSceneProfile(currentSceneProfile);
        editorOverlay.setSceneProfile(currentSceneProfile);
        updateEditorPanel();
    }

    private void exportProfile() {
        if (currentRom == null) {
            updateStatus("No loaded ROM");
            return;
        }
        try {
            ensureEditableProfile();
            File root = getExternalFilesDir(null);
            File directory = root == null ? new File(getFilesDir(), "profiles") : new File(root, "profiles");
            if (!directory.exists()) {
                directory.mkdirs();
            }
            File out = new File(directory, currentRom.stableBaseName() + ".json");
            try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
                writer.write(currentSceneProfile.toJson());
            }
            updateStatus("Exported profile " + out.getAbsolutePath());
        } catch (Exception ex) {
            updateStatus("Profile export failed: " + ex.getMessage());
        }
    }

    private static String hex(int value) {
        return String.format(Locale.US, "%02x", value & 0xFF);
    }

    private void collectRoms(File directory, List<File> out) {
        if (directory == null || !directory.isDirectory()) {
            return;
        }
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isDirectory()) {
                collectRoms(file, out);
            } else {
                String name = file.getName().toLowerCase(Locale.US);
                if (name.endsWith(".gb") || name.endsWith(".gbc")) {
                    out.add(file);
                }
            }
        }
    }

    private File findCompanion(File sourceFile, String extension) {
        if (sourceFile == null || extension == null) {
            return null;
        }
        File directory = sourceFile.getParentFile();
        if (directory == null || !directory.isDirectory()) {
            return null;
        }
        String romBase = stripExtension(sourceFile.getName()).toLowerCase(Locale.US);
        File exact = new File(directory, stripExtension(sourceFile.getName()) + extension);
        if (exact.isFile()) {
            return exact;
        }
        File[] files = directory.listFiles();
        if (files == null) {
            return null;
        }
        File best = null;
        int bestLength = -1;
        for (File file : files) {
            String name = file.getName().toLowerCase(Locale.US);
            if (!file.isFile() || !name.endsWith(extension)) {
                continue;
            }
            String base = stripExtension(file.getName()).toLowerCase(Locale.US);
            boolean matches = romBase.contains(base) || base.contains(romBase)
                    || currentRom.title.toLowerCase(Locale.US).contains(base);
            if (matches && base.length() > bestLength) {
                best = file;
                bestLength = base.length();
            }
        }
        return best;
    }

    private File findStateCompanion(File sourceFile) {
        if (currentRom != null) {
            File root = getExternalFilesDir(null);
            File externalState = root == null ? null : new File(root, "states/" + currentRom.stableBaseName() + ".state");
            if (externalState != null && externalState.isFile()) {
                return externalState;
            }
            File internalState = new File(getFilesDir(), "states/" + currentRom.stableBaseName() + ".state");
            if (internalState.isFile()) {
                return internalState;
            }
        }
        return findCompanion(sourceFile, ".state");
    }

    private int buttonForKeyCode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return NativeEmulator.BUTTON_RIGHT;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return NativeEmulator.BUTTON_LEFT;
            case KeyEvent.KEYCODE_DPAD_UP:
                return NativeEmulator.BUTTON_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return NativeEmulator.BUTTON_DOWN;
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_ENTER:
                return NativeEmulator.BUTTON_A;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BACK:
                return NativeEmulator.BUTTON_B;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return NativeEmulator.BUTTON_SELECT;
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_MENU:
                return NativeEmulator.BUTTON_START;
            default:
                return 0;
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static void copyFile(File source, File target) throws Exception {
        File parent = target.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try (InputStream input = new FileInputStream(source);
             OutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        }
    }

    private byte[] readAll(Uri uri) throws Exception {
        try (InputStream input = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) {
                throw new IllegalStateException("No input stream");
            }
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private String readAssetText(String path) {
        byte[] bytes = readAsset(path);
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }

    private byte[] readAsset(String path) {
        try (InputStream input = getAssets().open(path);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (Exception ex) {
            Log.e(TAG, "Failed to read asset " + path, ex);
            return null;
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    return cursor.getString(index);
                }
            }
        }
        String path = uri.getLastPathSegment();
        return path == null ? "game.gb" : path;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
