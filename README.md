# VoxelBoy

VoxelBoy is an Android phone/tablet Game Boy and Game Boy Color emulator prototype with a portrait handheld layout and an OpenGL ES rendering path for 3D profile work.

## Current State

- Native Android application, not Wear OS.
- Portrait-only Game Boy-style shell.
- Android document picker for user-owned `.gb` and `.gbc` ROMs.
- Gearboy C++ core behind a small JNI bridge.
- Touch controls for D-pad, A, B, Start, and Select.
- SRAM persistence in app-private storage.
- Matching `.srm` files are auto-copied from the test ROM directory into the active app save path.
- Matching `.state` files are attempted after ROM load; incompatible states fall back cleanly to ROM + SRAM.
- Scene captures can be exported from the `CAP` button as JSON for profile authoring.
- `CAP` also writes the raw 160x144 Game Boy frame as PNG beside the JSON capture.
- OpenGL ES renderer builds a screen-aligned, slightly angled tile scene with authored profile hooks.
- Flat floor/water tiles are merged into larger surfaces; raised authored tiles and sprites keep side faces.
- Gearboy runs on a dedicated 59.7 Hz emulation thread, independently of OpenGL rendering.
- Gearboy's interleaved stereo PCM is streamed through Android `AudioTrack` at 44.1 kHz.
- Rendering and scene captures consume completed frame/scene snapshots without advancing emulation.
- ROM profile matcher identifies broad top-down RPG/adventure, side-scroller, and puzzle categories without shipping ROM data.

## Build

Clone with the Gearboy submodule, or initialize it after cloning:

```powershell
git clone --recurse-submodules https://github.com/jcthom85/VoxelBoy.git
# Existing clone:
git submodule update --init --recursive
```

```powershell
.\gradlew.bat assembleDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Emulator Smoke Test

Use the running Android emulator, not a USB phone:

```powershell
.\tools\run-emulator-test.ps1
```

The script targets `emulator-5554`, builds the debug APK, installs it, pushes the Link's Awakening DX ROM companions from `roms/gbc`, runs a simple title/menu input macro, taps `CAP`, pulls the latest JSON capture, and pulls a screenshot.

Useful variants:

```powershell
.\tools\run-emulator-test.ps1 -RunGameplayMacro $false -CaptureScene $false
.\tools\run-emulator-test.ps1 -SaveState $true -CaptureScene $false
```

The first command verifies autoload without advancing input. The second creates a Gearboy-compatible state from the current emulator scene using the app's `SAVE` button.

ROM companions are pushed into:

```text
/sdcard/Android/data/com.voxelboy/files/roms
```

It then launches the app and pulls a screenshot to:

```text
voxelboy-emulator-smoke.png
```

Scene captures from the app's `CAP` button are written on the emulator under:

```text
/sdcard/Android/data/com.voxelboy/files/captures
```

Pulled capture JSON files are stored locally in:

```text
captures/
```

Each capture pair is:

```text
<rom>-frame-<n>.json
<rom>-frame-<n>.png
```

Compatible states saved by VoxelBoy are stored under:

```text
/sdcard/Android/data/com.voxelboy/files/states
```

## Deterministic Tetris Regression

Save the emulator's current Tetris position as a named local test state:

```powershell
.\tools\save-tetris-test-state.ps1 -Name gameplay
```

Capture every state under `test-states/tetris` as a frozen raw frame, scene JSON, and 3D screenshot:

```powershell
.\tools\tetris-regression.ps1
```

Capture selected states without rebuilding or reinstalling:

```powershell
.\tools\tetris-regression.ps1 -SkipBuild -SkipInstall -States gameplay,continue-menu
```

The regression runner pauses emulation, restores a state, advances exactly one frame, resets the 3D view, and captures the resulting snapshot. Output is written to `captures/regression`.

## Scene Profiles

Profiles in `app/src/main/assets/profiles` can tune both geometry and camera:

- `floor` and `water` render as merged flat surfaces.
- `low`, `mid`, `high`, and `solid` render as raised tiles.
- `ui` and `hidden` are omitted from geometry.
- `camera.yaw`, `camera.pitch`, `camera.depthSkew`, and `camera.depthLift` control the subtle 3D angle.

Current authored profiles:

- Link's Awakening: profile scaffolding and title/name-entry captures.
- Tetris: verified gameplay state, raw capture, and authored gameplay profile.

## Legal Notes

Gearboy is GPLv3. Distributing VoxelBoy APKs means complying with GPLv3 source and license obligations.

VoxelBoy does not include ROMs, BIOS files, or commercial game assets. Use ROMs you own.

## Next Milestone

The next major step is stabilizing scene interpretation and finishing Tetris as the reference profile:

1. Resolve each tile into one semantic role before geometry generation.
2. Add named states for startup, gameplay, tall stack, line clear, pause, game over, and continue.
3. Use regression captures to repair text, overlays, camera framing, lighting, and occlusion.
4. Cache static profile geometry and update only dynamic tile and sprite meshes each frame.
