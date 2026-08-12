# VoxelBoy

VoxelBoy is an Android phone/tablet Game Boy and Game Boy Color emulator prototype with a portrait handheld layout and an OpenGL ES rendering path for 3D profile work.

## Current State

- Native Android application, not Wear OS.
- Portrait-only Game Boy-style shell.
- Android document picker for user-owned `.gb` and `.gbc` ROMs.
- SameBoy C core behind a small JNI bridge.
- Touch controls for D-pad, A, B, Start, and Select.
- SRAM persistence in app-private storage.
- Matching `.srm` files are auto-copied from the test ROM directory into the active app save path.
- Matching `.state` files are attempted after ROM load; incompatible states fall back cleanly to ROM + SRAM.
- Scene captures can be exported from the `CAP` button as JSON for profile authoring.
- `CAP` also writes the raw 160x144 Game Boy frame as PNG beside the JSON capture.
- OpenGL ES renderer builds a screen-aligned, slightly angled tile scene with authored profile hooks.
- Flat floor/water tiles are merged into larger surfaces; raised authored tiles and sprites keep side faces.
- SameBoy runs on a dedicated 59.7 Hz emulation thread, independently of OpenGL rendering.
- SameBoy's interleaved stereo PCM is streamed through Android `AudioTrack` at 44.1 kHz.
- Rendering and scene captures consume completed frame/scene snapshots without advancing emulation.
- ROM profile matcher identifies broad top-down RPG/adventure, side-scroller, and puzzle categories without shipping ROM data.

## Build

Clone with the SameBoy submodule, or initialize it after cloning:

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

The script builds the debug APK, installs it, stages the Link's Awakening DX ROM companions from
`roms/gbc`, runs a simple title/menu input macro, requests a scene capture through the debug
automation interface, pulls the frame JSON and PNG, and pulls a screenshot. It fails when the ROM
does not load, the capture is missing, or logcat contains an app, renderer, or audio error.

### Choosing an emulator

Every script in `tools/` resolves the target device by **AVD name**, not by serial, because
`emulator-5554` / `emulator-5556` are handed out in start order and shift when more than one
emulator is running. The default AVD is `Medium_Phone_2`.

```powershell
# Default AVD (Medium_Phone_2)
.\tools\run-emulator-test.ps1

# A different AVD - spaces and parentheses are fine
.\tools\run-emulator-test.ps1 -Avd "Medium Phone (2)"

# Or pin an exact serial, which overrides AVD lookup
.\tools\run-emulator-test.ps1 -Device emulator-5556
```

Set `VOXELBOY_AVD` to change the default without editing the scripts. If the requested AVD is not
running, the script fails with the list of AVDs that are.

> **Staging ROMs by hand:** push into the app-private path rather than
> `/sdcard/Android/data/com.voxelboy/files/roms`. A directory created there by `adb shell mkdir` is
> owned by `shell`, and the app gets `Permission denied` when it scans. Use:
>
> ```powershell
> adb push game.gb /data/local/tmp/game.gb
> adb shell run-as com.voxelboy mkdir -p files/roms
> adb shell "run-as com.voxelboy sh -c 'cat /data/local/tmp/game.gb > files/roms/game.gb'"
> ```

Useful variants:

```powershell
.\tools\run-emulator-test.ps1 -RunGameplayMacro $false -CaptureScene $false
.\tools\run-emulator-test.ps1 -SaveState $true -CaptureScene $false
```

The first command verifies autoload without advancing input. The second creates a SameBoy-compatible
state from the current emulator scene and verifies that the result is non-empty.

ROM companions are staged through `run-as` into the app-private directory:

```text
/data/user/0/com.voxelboy/files/roms
```

The script intentionally does not create these files directly under
`/sdcard/Android/data`: on current Android versions, shell-owned files there may be unreadable by
the app.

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

## Tests

### Unit tests

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

Plain JVM tests (no Robolectric, no AndroidX) covering `SceneDecision` role resolution, `RomInfo`
header parsing, `ProfileMatcher`, and the `SceneProfile` JSON round-trip.

### Emulation accuracy gate

```powershell
.\tools\accuracy-test.ps1
```

Runs the hardware test ROMs from `app/src/test/roms/` in the app, waits for each result screen to
settle, captures the raw 160x144 framebuffer, and compares it byte-for-byte against the goldens in
`app/src/test/goldens/`. Exits non-zero on any mismatch and writes `<test>.actual.png` next to the
golden that failed.

The harness does not wait a fixed duration. After a per-test minimum it polls every six seconds and
only captures once several consecutive captures are identical, so a slow or loaded host takes longer
rather than photographing the boot logo. Tests that never settle are reported as errors instead of
being compared.

This works because a settled blargg screen is deterministic — the same ROM produces a byte-identical
framebuffer regardless of device or elapsed frame count.

| Test | Covers |
| --- | --- |
| `cpu_instrs` | All SM83 instructions (11 subtests) |
| `instr_timing` | Instruction cycle timing |
| `mem_timing` | Memory read/write/modify timing |
| `mem_timing_2` | Memory timing, second variant |
| `halt_bug` | The HALT instruction hardware bug |
| `dmg_acid2` | DMG PPU: background, window, objects, 8x16, flips, priority |
| `cgb_acid2` | CGB PPU: VRAM bank 1, tile attributes, palettes, priority |
| `m3_window_timing` | Window enable/position timing mid-scanline |
| `m3_wx_4_change` | WX written mid-scanline |
| `m3_scy_change` | SCY written mid-scanline |
| `m3_bgp_change` | BGP written mid-scanline |
| `m3_lcdc_win_en_change_multiple` | Window toggled repeatedly mid-frame |

SameBoy v1.0.3 passes all twelve. Baseline hashes are in
`app/src/test/accuracy-baseline.json`.

Both acid2 ROMs were additionally checked against their upstream reference images:
`cgb_acid2` matches pixel-for-pixel, and `dmg_acid2` matches in shade structure (identical shade
index for all 23040 pixels; only the palette differs, since VoxelBoy renders DMG with SameBoy's
green `GB_PALETTE_DMG` rather than grayscale).

The acid2 and mealybug ROMs are also the fixtures for scene-extraction work: they exercise
everything `nativeFillSceneData` has to read, including mid-frame register writes.

```powershell
.\tools\accuracy-test.ps1 -Tests cpu_instrs,halt_bug   # subset
.\tools\accuracy-test.ps1 -SkipBuild -SkipInstall      # reuse installed APK
.\tools\accuracy-test.ps1 -UpdateGoldens               # re-record after an intended change
```

Re-record goldens **only** when a change is intentional, and eyeball the PNGs afterwards — a golden
that captures a failing screen makes the gate meaningless.

### 3D render regression

```powershell
.\tools\render-regression.ps1
```

The accuracy gate above only checks the emulator's 160x144 framebuffer, so it would pass even if the
voxel renderer drew nothing. This drives the rendered scene instead and compares a full screenshot
against `app/src/test/goldens/render/`. Up to 32 isolated pixels may differ because GLES rasterizers
can choose opposite ownership for pixels exactly on shared triangle edges; any larger visual change
fails the gate.

It is deterministic by construction rather than by waiting: emulation is paused, a committed save
state from `app/src/test/states/` is restored, a fixed number of frames is stepped, and the camera is
reset before capture. Verified byte-identical across repeated runs, against roughly 1300 pixels of
variance when simply launching the app twice and screenshotting.

```powershell
.\tools\render-regression.ps1 -Repeat 3        # prove determinism
.\tools\render-regression.ps1 -UpdateGoldens   # re-record after an intended change
.\tools\render-regression.ps1 -RecordStates    # regenerate the save states
```

Goldens here are expected to change whenever the renderer changes on purpose. The point is that an
*unintended* change cannot pass unnoticed.

## Deterministic Tetris Regression

Run the integrated gameplay gate:

```powershell
.\tools\gameplay-flow-test.ps1
```

This restores the committed Tetris gameplay state, proves a held Down+A input changes the raw Game
Boy frame, saves and reloads the state, requires the restored raw frame to match exactly, captures a
stable 3D screenshot, checks real-time emulation and PCM generation rates, and rejects app, audio,
or renderer errors from logcat. Evidence is written to `captures/gameplay-flow/`.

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

VoxelBoy itself is proprietary; see `LICENSE`.

The emulation core is [SameBoy](https://github.com/LIJI32/SameBoy) (Expat/MIT), pinned to `v1.0.3`.
Only SameBoy's `Core/` directory is compiled: `HexFiend/` is excluded from SameBoy's Expat grant,
and files under `iOS/` carry an extra restriction on distribution through digital marketplaces.
Neither is used here, so the shipped binary is plain Expat with attribution only.

The boot ROMs in `app/src/main/assets/bootroms/` are SameBoy's own open-source reimplementations
under the same license — **not** Nintendo boot ROMs.

| File | SHA-256 |
| --- | --- |
| `dmg_boot.bin` | `6f64da4cecd7e54e2f928eb3e3ba7810a7a567d0d247cc71737d1771e073a916` |
| `cgb_boot.bin` | `f767b8e7e510a255f81328c89dba6e0c996b370e1bc86aebb8584a7da47a5bba` |

They were taken from the official `sameboy_winsdl_v1.0.3.zip` release artifact. To rebuild them from
source instead, install [RGBDS](https://rgbds.gbdev.io/) and run `make bootroms` in the SameBoy
submodule, then copy `build/bin/BootROMs/{dmg,cgb}_boot.bin` into the assets directory. RGBDS is
deliberately **not** a Gradle build dependency.

VoxelBoy does not include ROMs, BIOS files, or commercial game assets. Use ROMs you own.

## Scene Interpretation

Scene interpretation is resolved once per frame and is authoritative for rendering.

- `SceneModel` turns one frame of raw scene data into a single semantic description - role, height,
  visibility - before any geometry exists. The renderer consumes it and interprets nothing itself.
  Tiles are keyed by `TileKey`, never by the raw tilemap byte.
- `SceneState` recognises **named screens** from that resolved frame. A profile declares match rules
  over tile keys at coordinates, key counts within a region, window presence and visible sprite
  count, combined with `all` / `any` / `not`. Precedence is explicit `priority`, then declaration
  order. Matching is stateless by design: the regression harness restores save states at arbitrary
  frames, so a decision that depended on preceding frames would render the same frame two ways.
- A matched state may `apply` presentation - enable or disable named regions and placed models, and
  override camera fields. Rules and apply blocks are compiled once with the profile; the render path
  only does map lookups.
- Presentation is entirely profile-driven. Connected-block styling is declared per tile-model name
  under `connectedBlockStyles`; the renderer contains no game-specific names or branches.
- Authored scenery is cached and rebuilt only when the profile, active state, pan offset or viewport
  changes. Camera yaw, pitch and depth lift are excluded - they reach the screen through the MVP and
  view matrices, not vertex data.

The Tetris profile is the reference, authored entirely from captured scene data. It recognises
`startup`, `game-type-menu`, `continue-menu`, `gameplay`, `tall-stack`, `pause` and `game-over`.

Dr. Mario is authored as a second profile, to test that the schema is generic rather than shaped by
Tetris. It carried over without renderer changes to a game with an 8x15 bottle rather than a 10x16
well, three colours of settled piece rather than one, and signed tile addressing - which puts its
tiles, including the same font glyphs, at completely different `TileKey` values.

### What is not inferable from one frame

"This screen is flat artwork" was the strongest inference candidate, and measuring it across both
games disproved it. Neither tile-key diversity, nor the share of the screen taken by the most common
key, nor visible sprite count, nor the absence of scrolling separates an artwork screen from a
gameplay screen - the distributions overlap, and between games they invert:

| screen | distinct keys | most common key | sprites |
| --- | --- | --- | --- |
| Tetris startup | 112 | 14.4% | 1 |
| Tetris continue-menu | 62 | 27.5% | 0 |
| Tetris gameplay | 46 | 55.0% | 8 |
| Dr. Mario title | 96 | **47.8%** | 1 |
| Dr. Mario gameplay | 71 | **21.7%** | 26 |

Dr. Mario's title screen looks, by every one of these measures, more like Tetris's gameplay than
like Tetris's title. Whether a screen is a menu is a fact about the game's design, not a property
recoverable from one frame's statistics, so it stays declared - which is what named states are for.

The scaling problem is therefore not runtime inference. It is the cost of authoring, and that is
attacked by tooling: see `tools/propose-state-anchors.ps1`.

## Next Milestone

1. Grow anchor proposal into full state scaffolding - regions and camera framing suggested from
   captures, not just match rules.
2. Replace the connected-block style vocabulary. Its fields are named for Tetris's beveled square
   blocks - bevel, cap, rim, silhouette - and describe Dr. Mario's viruses and capsules poorly even
   though the mechanism routes them correctly. This is the one place the second game found the
   schema wanting.
3. Capture `line-clear`. Frame-stepped input exists (`tools/drive-tetris.ps1`), but reaching a line
   clear needs rotation-aware placement search - see the header of `tools/fill-bottom-row.ps1`.
