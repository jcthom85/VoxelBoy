# Emulation accuracy gate.
#
# Runs each blargg hardware test ROM in the app, waits for its result screen to
# settle, captures the raw 160x144 framebuffer, and compares it byte-for-byte
# against a committed golden PNG.
#
# This works because a settled blargg screen is deterministic: the same ROM
# produces an identical framebuffer regardless of which emulator it ran on or
# how many frames elapsed before capture.
#
#   .\tools\accuracy-test.ps1                    # run the gate
#   .\tools\accuracy-test.ps1 -UpdateGoldens     # re-record goldens + baseline
#   .\tools\accuracy-test.ps1 -SkipBuild -SkipInstall
#   .\tools\accuracy-test.ps1 -Avd "Medium Phone (2)"
#   .\tools\accuracy-test.ps1 -Tests cpu_instrs,halt_bug

param(
    [string]$Device = "",
    [string]$Avd = "",
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [switch]$UpdateGoldens,
    [string[]]$Tests = @()
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$romRoot = Join-Path $repo "app\src\test\roms"
$goldenRoot = Join-Path $repo "app\src\test\goldens"
$baselinePath = Join-Path $repo "app\src\test\accuracy-baseline.json"
$remoteCaptureDir = "/sdcard/Android/data/com.voxelboy/files/captures"
$pkg = "com.voxelboy"
# Consecutive identical captures required before the screen counts as settled.
$STABLE_REPEATS_REQUIRED = 2

# MinSeconds is the earliest a result could be on screen; after that the
# harness polls until two consecutive captures are identical, so a slow host
# just takes longer rather than capturing the boot logo. MaxSeconds bounds it.
$suite = @(
    # CPU / timing correctness.
    @{ Name = "cpu_instrs";    Rom = "blargg\cpu_instrs.gb";    MinSeconds = 40; MaxSeconds = 240 },
    @{ Name = "instr_timing";  Rom = "blargg\instr_timing.gb";  MinSeconds = 8;  MaxSeconds = 90 },
    @{ Name = "mem_timing";    Rom = "blargg\mem_timing.gb";    MinSeconds = 10; MaxSeconds = 90 },
    @{ Name = "mem_timing_2";  Rom = "blargg\mem_timing_2.gb";  MinSeconds = 10; MaxSeconds = 90 },
    @{ Name = "halt_bug";      Rom = "blargg\halt_bug.gb";      MinSeconds = 8;  MaxSeconds = 90 },

    # PPU rendering: background, window and objects together. These double as
    # the fixtures for scene-extraction work, since they exercise everything
    # nativeFillSceneData has to read.
    @{ Name = "dmg_acid2";     Rom = "acid2\dmg-acid2.gb";      MinSeconds = 8;  MaxSeconds = 90 },
    @{ Name = "cgb_acid2";     Rom = "acid2\cgb-acid2.gbc";     MinSeconds = 8;  MaxSeconds = 90 },

    # Mid-frame register writes - the reason scene extraction needs per-scanline
    # register capture rather than one sample per frame.
    @{ Name = "m3_window_timing";  Rom = "mealybug\m3_window_timing.gb";  MinSeconds = 8;  MaxSeconds = 90 },
    @{ Name = "m3_wx_4_change";    Rom = "mealybug\m3_wx_4_change.gb";    MinSeconds = 8;  MaxSeconds = 90 },
    @{ Name = "m3_scy_change";     Rom = "mealybug\m3_scy_change.gb";     MinSeconds = 8;  MaxSeconds = 90 },
    @{ Name = "m3_bgp_change";     Rom = "mealybug\m3_bgp_change.gb";     MinSeconds = 8;  MaxSeconds = 90 },
    @{ Name = "m3_lcdc_win_en_change_multiple"; Rom = "mealybug\m3_lcdc_win_en_change_multiple.gb"; MinSeconds = 8;  MaxSeconds = 90 }
)

if ($Tests.Count -gt 0) {
    $known = ($suite | ForEach-Object { $_.Name }) -join ", "
    $suite = @($suite | Where-Object { $Tests -contains $_.Name })
    if ($suite.Count -eq 0) { throw "No matching tests. Known: $known" }
}

# adb writes progress to stderr, which PowerShell 5.1 turns into a terminating
# error under ErrorActionPreference=Stop. Run native adb calls with Continue and
# check results explicitly instead.
function Invoke-Adb {
    param([string]$AdbPath, [Parameter(ValueFromRemainingArguments = $true)][string[]]$AdbArgs)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & $AdbPath @AdbArgs 2>&1
        return (($output | ForEach-Object { $_.ToString() }) -join "`n")
    }
    finally {
        $ErrorActionPreference = $prev
    }
}

function Get-AdbPath {
    param([string]$RepoPath)
    $candidates = @()
    $localProperties = Join-Path $RepoPath "local.properties"
    if (Test-Path $localProperties) {
        $sdkLine = Get-Content $localProperties | Where-Object { $_ -like "sdk.dir=*" } | Select-Object -First 1
        if ($sdkLine) {
            $sdkDir = $sdkLine.Substring("sdk.dir=".Length).Replace("\:", ":").Replace("\\", "\")
            $candidates += (Join-Path $sdkDir "platform-tools\adb.exe")
        }
    }
    if ($env:ANDROID_HOME)     { $candidates += (Join-Path $env:ANDROID_HOME "platform-tools\adb.exe") }
    if ($env:ANDROID_SDK_ROOT) { $candidates += (Join-Path $env:ANDROID_SDK_ROOT "platform-tools\adb.exe") }
    $candidates += (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe")
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return $c } }
    return "adb"
}

# Stage through /data/local/tmp and copy in via run-as. Pushing straight to
# /sdcard/Android/data/<pkg>/files creates shell-owned directories that the app
# cannot traverse, which surfaces as "No ROM found".
function Set-SingleRom {
    param([string]$AdbPath, [string]$Serial, [string]$LocalRom, [string]$RemoteName)
    Invoke-Adb $AdbPath -s $Serial push $LocalRom "/data/local/tmp/$RemoteName" | Out-Null
    Invoke-Adb $AdbPath -s $Serial shell run-as $pkg mkdir -p files/roms | Out-Null
    Invoke-Adb $AdbPath -s $Serial shell "run-as $pkg sh -c 'rm -f files/roms/*'" | Out-Null
    Invoke-Adb $AdbPath -s $Serial shell "run-as $pkg sh -c 'cat /data/local/tmp/$RemoteName > files/roms/$RemoteName'" | Out-Null
    Invoke-Adb $AdbPath -s $Serial shell rm -f "/data/local/tmp/$RemoteName" | Out-Null
    # The app also scans the external files dir, and prefers anything named
    # "TETRIS" over everything else. A ROM left there by hand shadows the test
    # ROM for the whole run, so every test silently measures that game instead -
    # which is exactly what happened, and it looks like a dozen real failures.
    Invoke-Adb $AdbPath -s $Serial shell "cd /sdcard/Android/data/$pkg/files/roms && rm -f *" | Out-Null
    # Captures from a previous ROM would otherwise satisfy the settle check
    # immediately, since a stale file never changes.
    Invoke-Adb $AdbPath -s $Serial shell "cd $remoteCaptureDir && rm -f *" | Out-Null
}

# Only accepts a capture belonging to the ROM under test. Taking the newest
# capture unconditionally accepted leftovers from an earlier ROM, and because a
# stale file never changes it satisfied the settle check at once - so the gate
# compared one ROM's screen against another ROM's golden.
function Get-LatestCapturePng {
    param([string]$AdbPath, [string]$Serial, [string]$Destination, [string]$BaseName)
    $listing = Invoke-Adb $AdbPath -s $Serial shell "ls -t $remoteCaptureDir/*.png 2>/dev/null"
    if (-not $listing -or $listing -match "No such file") { return $false }
    $latest = ""
    foreach ($line in ($listing -split "`n")) {
        $candidate = $line.Trim()
        if (-not $candidate) { continue }
        if ((Split-Path $candidate -Leaf).StartsWith("$BaseName-frame-")) { $latest = $candidate; break }
    }
    if (-not $latest) { return $false }
    Invoke-Adb $AdbPath -s $Serial pull $latest $Destination | Out-Null
    return (Test-Path $Destination)
}

Push-Location $repo
try {
    $adb = Get-AdbPath $repo
    $Device = Resolve-VoxelBoyDevice $adb $Device $Avd

    if (-not $SkipBuild) {
        & .\gradlew.bat :app:assembleDebug --console=plain
        if ($LASTEXITCODE -ne 0) { throw "assembleDebug failed with exit code $LASTEXITCODE" }
    }
    Invoke-Adb $adb -s $Device wait-for-device | Out-Null
    if (-not $SkipInstall) {
        $installOut = Invoke-Adb $adb -s $Device install -r -t "app/build/outputs/apk/debug/app-debug.apk"
        if ($installOut -notmatch "Success") { throw "install failed: $installOut" }
    }

    New-Item -ItemType Directory -Force -Path $goldenRoot | Out-Null
    $scratch = Join-Path $env:TEMP "voxelboy-accuracy"
    New-Item -ItemType Directory -Force -Path $scratch | Out-Null

    $results = @()
    foreach ($test in $suite) {
        $name = $test.Name
        $localRom = Join-Path $romRoot $test.Rom
        if (-not (Test-Path $localRom)) { throw "Missing test ROM: $localRom" }
        # Suite paths are namespaced by directory; on-device it must be a bare filename.
        $remoteName = Split-Path $test.Rom -Leaf

        Write-Host ""
        Write-Host "=== $name ===" -ForegroundColor Cyan

        Invoke-Adb $adb -s $Device shell am force-stop $pkg | Out-Null
        Set-SingleRom $adb $Device $localRom $remoteName

        Invoke-Adb $adb -s $Device shell am start -n "$pkg/.MainActivity" | Out-Null
        Write-Host "  warming up for $($test.MinSeconds)s..."
        Start-Sleep -Seconds $test.MinSeconds

        $actual = Join-Path $scratch "$name.png"
        $sha = ""
        $previousSha = ""
        $stableRepeats = 0
        $settled = $false
        $waited = $test.MinSeconds
        $pollSeconds = 6
        while ($waited -lt $test.MaxSeconds) {
            Invoke-Adb $adb -s $Device shell am start -n "$pkg/.MainActivity" --ez voxelboy.captureScene true | Out-Null
            Start-Sleep -Seconds $pollSeconds
            $waited += $pollSeconds

            if (Test-Path $actual) { Remove-Item $actual -Force }
            if (-not (Get-LatestCapturePng $adb $Device $actual (Get-CaptureBaseName $remoteName))) {
                Write-Host "  no capture yet at ${waited}s, retrying..."
                continue
            }
            $sha = (Get-FileHash $actual -Algorithm SHA256).Hash.ToLowerInvariant()
            if ($sha -eq $previousSha) {
                $stableRepeats++
                if ($stableRepeats -ge $STABLE_REPEATS_REQUIRED) {
                    $settled = $true
                    break
                }
            }
            else {
                $stableRepeats = 0
                Write-Host "  still changing at ${waited}s, waiting for the screen to settle..."
            }
            $previousSha = $sha
        }

        if (-not $settled) {
            Write-Host "  ERROR: screen never settled within $($test.MaxSeconds)s" -ForegroundColor Red
            $results += @{ Name = $name; Status = "error"; Sha = $sha }
            continue
        }
        $golden = Join-Path $goldenRoot "$name.png"

        if ($UpdateGoldens) {
            Copy-Item $actual $golden -Force
            Write-Host "  recorded golden ($sha)" -ForegroundColor Yellow
            $results += @{ Name = $name; Status = "recorded"; Sha = $sha }
        }
        elseif (-not (Test-Path $golden)) {
            Write-Host "  NO GOLDEN. Run with -UpdateGoldens to record. ($sha)" -ForegroundColor Red
            $results += @{ Name = $name; Status = "missing-golden"; Sha = $sha }
        }
        else {
            $goldenSha = (Get-FileHash $golden -Algorithm SHA256).Hash.ToLowerInvariant()
            if ($sha -eq $goldenSha) {
                Write-Host "  PASS" -ForegroundColor Green
                $results += @{ Name = $name; Status = "pass"; Sha = $sha }
            } else {
                $failCopy = Join-Path $goldenRoot "$name.actual.png"
                Copy-Item $actual $failCopy -Force
                Write-Host "  FAIL - framebuffer differs from golden" -ForegroundColor Red
                Write-Host "    expected $goldenSha"
                Write-Host "    actual   $sha"
                Write-Host "    wrote    $failCopy"
                $results += @{ Name = $name; Status = "fail"; Sha = $sha }
            }
        }
    }

    if ($UpdateGoldens) {
        $baseline = [ordered]@{
            description = "SHA-256 of the settled 160x144 framebuffer for each blargg test ROM."
            core        = "SameBoy v1.0.3"
            recorded    = (Get-Date -Format "yyyy-MM-dd")
            tests       = [ordered]@{}
        }
        foreach ($r in ($results | Sort-Object { $_.Name })) { $baseline.tests[$r.Name] = $r.Sha }
        ($baseline | ConvertTo-Json -Depth 5) | Set-Content -Path $baselinePath -Encoding utf8
        Write-Host ""
        Write-Host "Baseline written to $baselinePath" -ForegroundColor Yellow
    }

    Write-Host ""
    Write-Host "=== SUMMARY ===" -ForegroundColor Cyan
    foreach ($r in $results) { "{0,-16} {1}" -f $r.Name, $r.Status | Write-Host }

    $bad = @($results | Where-Object { $_.Status -in @("fail", "error", "missing-golden") })
    if ($bad.Count -gt 0) {
        Write-Host ""
        Write-Host "$($bad.Count) of $($results.Count) failed." -ForegroundColor Red
        exit 1
    }
    Write-Host ""
    Write-Host "All $($results.Count) passed." -ForegroundColor Green
}
finally {
    Pop-Location
}
