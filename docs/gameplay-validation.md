# Gameplay validation

VoxelBoy's playable milestone is verified by `tools/gameplay-flow-test.ps1`. The runner builds and
installs the debug APK, stages the test ROM in app-private storage, restores the committed Tetris
gameplay state, and exercises emulation, input, saves, audio generation, and the 3D renderer as one
flow.

## Passing emulator baseline

Recorded on 2026-08-12 using `emulator-5554`:

| Requirement | Evidence |
| --- | --- |
| Correct emulation | All 12 hardware accuracy ROMs pass byte-for-byte: CPU instructions/timing, memory timing, HALT bug, DMG/CGB acid2, and five mid-scanline PPU timing cases |
| Correct gameplay state | Capture reports ROM title `TETRIS`, authored profile, active state `gameplay` |
| Controls reach the core | Real touchscreen taps produce the expected Right, Left, Up, Down, A, B, Select, and Start masks; Down+A for 90 frames changes the raw-frame SHA-256 from `44E4BBE172F7...` to `954574A82D08...` |
| Save/load correctness | Loading the saved state and stepping the same frame restores `44E4BBE172F7...` exactly |
| Real-time emulation | Two clean runs reported 58.2 and 58.0 fps |
| Audio generation | The same runs reported 42,949 and 42,803 stereo PCM frames/second against a 44.1 kHz target |
| Stable 3D rendering | Stable screenshot captured; DMG and CGB render regression fixtures also pass |
| Runtime reliability | No fatal app, shader, emulation-runtime, or AudioTrack errors in logcat |

Each run writes machine-readable results plus raw and 3D evidence to `captures/gameplay-flow/`.

## Optional physical-device acceptance

The automated milestone can run on an Android emulator or a physical Android target. For additional
hardware confidence, connect a USB-debugging phone or tablet and run:

```powershell
.\tools\gameplay-flow-test.ps1 -Device <adb-serial>
```

The generated `result.json` records the model, Android release, ABI, serial, and whether the target
is an emulator. Preserve the passing result and optionally confirm these hands-on checks:

- D-pad moves the active piece and A rotates it.
- Start pauses and resumes gameplay; Select behaves as the game defines.
- Music and effects are audible without sustained underruns, distortion, or runaway latency.
- Saving, changing the board, and loading visibly restores the earlier board.
- The 3D scene remains present and stable during several minutes of play and device rotation does
  not bypass the portrait-only contract.
