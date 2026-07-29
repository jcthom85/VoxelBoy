# Accuracy test ROMs

These are **hardware test ROMs**, not games. They are homebrew diagnostics written to verify
emulator correctness, and they are freely redistributable.

## blargg/

Blargg's Game Boy hardware test ROMs, by Shay Green (blargg). Originally hosted at
`http://blargg.parodius.com/gb-tests/`, now at `http://blargg.8bitalley.com/parodius/gb-tests/`.
These have been freely distributed with emulators for two decades and are the de facto standard
Game Boy accuracy suite.

Obtained from the [c-sp/game-boy-test-roms](https://github.com/c-sp/game-boy-test-roms) v7.0
aggregated distribution.

| File | Source path in v7.0 | Covers |
| --- | --- | --- |
| `cpu_instrs.gb` | `blargg/cpu_instrs/cpu_instrs.gb` | All SM83 instructions (11 subtests) |
| `instr_timing.gb` | `blargg/instr_timing/instr_timing.gb` | Instruction cycle timing |
| `mem_timing.gb` | `blargg/mem_timing/mem_timing.gb` | Memory read/write/modify timing |
| `mem_timing_2.gb` | `blargg/mem_timing-2/mem_timing.gb` | Memory timing, second variant |
| `halt_bug.gb` | `blargg/halt_bug.gb` | The HALT instruction hardware bug |

`mem_timing_2.gb` is renamed from `mem_timing-2/mem_timing.gb` to avoid a basename collision.

## What is deliberately not here

- **Game ROMs.** VoxelBoy ships no commercial software. See the repository `LICENSE`.
- **blargg's sound and OAM-bug suites.** SameBoy passes them, but they take longer to settle and
  are not needed to gate the core swap. Worth adding when the harness runs in CI.
- **The mooneye-gb acceptance suite** (~75 ROMs, MIT). Driving those one-at-a-time through the
  Android app is impractically slow; they want a headless host harness built against SameBoy's
  `Core/` directly. Tracked as follow-up work.

## Running them

```powershell
.\tools\accuracy-test.ps1
```

See `tools/accuracy-test.ps1` and `app/src/test/accuracy-baseline.json`.
