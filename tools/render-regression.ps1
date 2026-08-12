# 3D render regression.
#
# The accuracy gate only checks the emulator's 160x144 framebuffer, so it would
# pass even if the voxel renderer drew nothing. This drives the rendered scene
# instead.
#
# Determinism comes from removing every source of drift rather than waiting and
# hoping: emulation is paused, a known save state is restored, a fixed number of
# frames is stepped, and the camera is reset before the screen is captured.
#
#   .\tools\render-regression.ps1 -RecordStates   # capture save states first
#   .\tools\render-regression.ps1 -UpdateGoldens  # record render goldens
#   .\tools\render-regression.ps1                 # run the comparison
#   .\tools\render-regression.ps1 -Repeat 2       # prove it is deterministic

param(
    [string]$Device = "",
    [string]$Avd = "",
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [switch]$RecordStates,
    [switch]$UpdateGoldens,
    [int]$Repeat = 1,
    # GLES rasterizers can disagree on ownership of a handful of pixels that
    # lie exactly on shared triangle edges. Keep this microscopic and count
    # pixels, not channel distance, so any shifted surface still fails loudly.
    [int]$MaxDifferentPixels = 32,
    [string[]]$Scenes = @()
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$romRoot = Join-Path $repo "app\src\test\roms"
$stateRoot = Join-Path $repo "app\src\test\states"
$goldenRoot = Join-Path $repo "app\src\test\goldens\render"
$pkg = "com.voxelboy"
$remoteStateDir = "/sdcard/Android/data/$pkg/files/states"

# StateBase is the name the app derives from the ROM file (RomInfo.stableBaseName).
# StepFrames advances a fixed number of frames after restoring, so temporal state
# in the renderer (settled tile heights, sprite slots) lands identically each run.
$sceneList = @(
    @{ Name = "dmg_acid2"; Rom = "acid2\dmg-acid2.gb";  StateBase = "dmg-acid2";  SettleSeconds = 14; StepFrames = 4 },
    @{ Name = "cgb_acid2"; Rom = "acid2\cgb-acid2.gbc"; StateBase = "cgb-acid2";  SettleSeconds = 14; StepFrames = 4 }
)

if ($Scenes.Count -gt 0) {
    $known = ($sceneList | ForEach-Object { $_.Name }) -join ", "
    $sceneList = @($sceneList | Where-Object { $Scenes -contains $_.Name })
    if ($sceneList.Count -eq 0) { throw "No matching scenes. Known: $known" }
}

# Args are passed as one explicit array. With ValueFromRemainingArguments,
# PowerShell binds tokens like -p as parameter names and drops them, which
# silently turned "screencap -p file" into "screencap".
function Invoke-Adb {
    param([string]$AdbPath, [string[]]$AdbArgs)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & $AdbPath @AdbArgs 2>&1
        return (($output | ForEach-Object { $_.ToString() }) -join "`n")
    }
    finally { $ErrorActionPreference = $prev }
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

# The app cannot traverse a directory adb created, so ROMs go in through run-as.
function Set-SingleRom {
    param([string]$AdbPath, [string]$Serial, [string]$LocalRom, [string]$RemoteName)
    Invoke-Adb $AdbPath @('-s', $Serial, 'push', $LocalRom, "/data/local/tmp/$RemoteName") | Out-Null
    Invoke-Adb $AdbPath @('-s', $Serial, 'shell', 'run-as', $pkg, 'mkdir', '-p', 'files/roms') | Out-Null
    Invoke-Adb $AdbPath @('-s', $Serial, 'shell', "run-as $pkg sh -c 'rm -f files/roms/*'") | Out-Null
    Invoke-Adb $AdbPath @('-s', $Serial, 'shell', "run-as $pkg sh -c 'cat /data/local/tmp/$RemoteName > files/roms/$RemoteName'") | Out-Null
    # The app also scans the external files dir and prefers anything named
    # "TETRIS", so a ROM left there - tetris-regression.ps1 puts one there -
    # shadows the scene under test and every golden compares the wrong game.
    Invoke-Adb $AdbPath @('-s', $Serial, 'shell', "cd /sdcard/Android/data/$pkg/files/roms && rm -f *") | Out-Null
}

function Send-Command {
    param([string]$AdbPath, [string]$Serial, [string[]]$Extras)
    $cmdArgs = @("-s", $Serial, "shell", "am", "start", "-n", "$pkg/.MainActivity") + $Extras
    Invoke-Adb $AdbPath $cmdArgs | Out-Null
}

# Waits until the app has actually loaded the ROM under test.
#
# Screenshot stability alone is not enough: when a load fails the app sits on a
# blank screen, which is perfectly stable, and the gate then compares that blank
# against the golden and reports a render regression. The app only writes a
# scene capture when a ROM is loaded, and names it after that ROM, so a capture
# with the expected name is proof the right ROM is running.
function Wait-RomLoaded {
    param([string]$AdbPath, [string]$Serial, [string]$BaseName, [int]$Attempts = 12)
    $captureDir = "/sdcard/Android/data/$pkg/files/captures"
    for ($i = 0; $i -lt $Attempts; $i++) {
        Invoke-Adb $AdbPath @('-s', $Serial, 'shell', "rm -f $captureDir/*") | Out-Null
        Send-Command $AdbPath $Serial @("--ez", "voxelboy.captureScene", "true",
            "--ei", "voxelboy.captureDelayMs", "0")
        Start-Sleep -Milliseconds 900
        $listing = Invoke-Adb $AdbPath @('-s', $Serial, 'shell',
            "ls $captureDir/$BaseName-frame-*.json 2>/dev/null")
        if ($listing -and $listing -notmatch "No such file") { return $true }
    }
    return $false
}

# Waits for the picture to stop changing rather than screenshotting after a
# fixed sleep. A shot taken while the ROM is still loading is a blank surface,
# and comparing that to a golden reports a render regression that is not real.
function Get-Screenshot {
    param([string]$AdbPath, [string]$Serial, [string]$Destination)
    if (-not (Get-StableScreenshot -AdbPath $AdbPath -Serial $Serial -Destination $Destination)) {
        Write-Host "  WARNING: screen never stopped changing; comparing last shot" -ForegroundColor Yellow
    }
    return (Test-Path $Destination)
}

function Compare-RenderImages {
    param([string]$Expected, [string]$Actual, [int]$AllowedDifferentPixels)

    Add-Type -AssemblyName System.Drawing
    $expectedBitmap = [Drawing.Bitmap]::FromFile($Expected)
    $actualBitmap = [Drawing.Bitmap]::FromFile($Actual)
    try {
        if ($expectedBitmap.Width -ne $actualBitmap.Width -or
                $expectedBitmap.Height -ne $actualBitmap.Height) {
            return @{ Matches = $false; DifferentPixels = [int]::MaxValue; DimensionsMatch = $false }
        }
        $different = 0
        for ($y = 0; $y -lt $expectedBitmap.Height; $y++) {
            for ($x = 0; $x -lt $expectedBitmap.Width; $x++) {
                if ($expectedBitmap.GetPixel($x, $y).ToArgb() -ne
                        $actualBitmap.GetPixel($x, $y).ToArgb()) {
                    $different++
                    if ($different -gt $AllowedDifferentPixels) {
                        return @{ Matches = $false; DifferentPixels = $different; DimensionsMatch = $true }
                    }
                }
            }
        }
        return @{ Matches = $true; DifferentPixels = $different; DimensionsMatch = $true }
    }
    finally {
        $expectedBitmap.Dispose()
        $actualBitmap.Dispose()
    }
}

Push-Location $repo
try {
    $adb = Get-AdbPath $repo
    $Device = Resolve-VoxelBoyDevice $adb $Device $Avd

    if (-not $SkipBuild) {
        & .\gradlew.bat :app:assembleDebug --console=plain
        if ($LASTEXITCODE -ne 0) { throw "assembleDebug failed with exit code $LASTEXITCODE" }
    }
    Invoke-Adb $adb @('-s', $Device, 'wait-for-device') | Out-Null
    if (-not $SkipInstall) {
        $installOut = Invoke-Adb $adb @('-s', $Device, 'install', '-r', '-t', "app/build/outputs/apk/debug/app-debug.apk")
        if ($installOut -notmatch "Success") { throw "install failed: $installOut" }
    }

    New-Item -ItemType Directory -Force -Path $stateRoot | Out-Null
    New-Item -ItemType Directory -Force -Path $goldenRoot | Out-Null
    $scratch = Join-Path $env:TEMP "voxelboy-render"
    New-Item -ItemType Directory -Force -Path $scratch | Out-Null

    $results = @()
    foreach ($scene in $sceneList) {
        $name = $scene.Name
        $localRom = Join-Path $romRoot $scene.Rom
        if (-not (Test-Path $localRom)) { throw "Missing ROM: $localRom" }
        $localState = Join-Path $stateRoot "$($scene.StateBase).state"
        $remoteState = "$remoteStateDir/$($scene.StateBase).state"

        Write-Host ""
        Write-Host "=== $name ===" -ForegroundColor Cyan

        Invoke-Adb $adb @('-s', $Device, 'shell', 'am', 'force-stop', $pkg) | Out-Null
        Set-SingleRom $adb $Device $localRom (Split-Path $scene.Rom -Leaf)

        if ($RecordStates) {
            Send-Command $adb $Device @()
            Write-Host "  settling for $($scene.SettleSeconds)s before saving a state..."
            Start-Sleep -Seconds $scene.SettleSeconds
            Send-Command $adb $Device @("--ez", "voxelboy.saveState", "true")
            Start-Sleep -Seconds 3
            Invoke-Adb $adb @('-s', $Device, 'pull', $remoteState, $localState) | Out-Null
            if (Test-Path $localState) {
                Write-Host "  saved $localState" -ForegroundColor Yellow
                $results += @{ Name = $name; Status = "state-recorded" }
            } else {
                Write-Host "  ERROR: no state produced at $remoteState" -ForegroundColor Red
                $results += @{ Name = $name; Status = "error" }
            }
            continue
        }

        if (-not (Test-Path $localState)) {
            Write-Host "  ERROR: missing state. Run with -RecordStates first." -ForegroundColor Red
            $results += @{ Name = $name; Status = "no-state" }
            continue
        }

        $shots = @()
        for ($run = 1; $run -le $Repeat; $run++) {
            Invoke-Adb $adb @('-s', $Device, 'shell', 'am', 'force-stop', $pkg) | Out-Null
            Invoke-Adb $adb @('-s', $Device, 'shell', 'mkdir', '-p', $remoteStateDir) | Out-Null
            Invoke-Adb $adb @('-s', $Device, 'push', $localState, $remoteState) | Out-Null

            # Launch, then wait for the ROM rather than assuming six seconds is
            # enough - a slow load otherwise leaves a blank screen to compare.
            Send-Command $adb $Device @()
            Start-Sleep -Seconds 3
            if (-not (Wait-RomLoaded $adb $Device (Get-CaptureBaseName (Split-Path $scene.Rom -Leaf)))) {
                Write-Host "  ERROR: ROM never loaded" -ForegroundColor Red
                continue
            }
            Send-Command $adb $Device @("--ez", "voxelboy.pauseEmulation", "true")
            Start-Sleep -Seconds 1
            Send-Command $adb $Device @("--ez", "voxelboy.loadState", "true")
            Start-Sleep -Seconds 2
            for ($i = 0; $i -lt $scene.StepFrames; $i++) {
                Send-Command $adb $Device @("--ez", "voxelboy.stepFrame", "true")
                Start-Sleep -Milliseconds 400
            }
            Send-Command $adb $Device @("--ez", "voxelboy.resetView", "true")
            Start-Sleep -Seconds 2

            $shot = Join-Path $scratch "$name-run$run.png"
            if (-not (Get-Screenshot $adb $Device $shot)) {
                Write-Host "  ERROR: screenshot failed" -ForegroundColor Red
                continue
            }
            $shots += $shot
        }

        if ($shots.Count -eq 0) {
            $results += @{ Name = $name; Status = "error" }
            continue
        }

        if ($Repeat -gt 1) {
            $identical = $true
            $largestDifference = 0
            foreach ($s in ($shots | Select-Object -Skip 1)) {
                $comparison = Compare-RenderImages $shots[0] $s $MaxDifferentPixels
                $largestDifference = [Math]::Max($largestDifference, $comparison.DifferentPixels)
                if (-not $comparison.Matches) { $identical = $false }
            }
            Write-Host ("  determinism over $Repeat runs: " + $(if ($identical) { "STABLE" } else { "DIFFERS" }) +
                " (max $largestDifference edge pixels)") `
                -ForegroundColor $(if ($identical) { "Green" } else { "Red" })
            $results += @{ Name = $name; Status = $(if ($identical) { "deterministic" } else { "nondeterministic" }) }
            continue
        }

        $golden = Join-Path $goldenRoot "$name.png"
        if ($UpdateGoldens) {
            Copy-Item $shots[0] $golden -Force
            Write-Host "  recorded render golden" -ForegroundColor Yellow
            $results += @{ Name = $name; Status = "recorded" }
        }
        elseif (-not (Test-Path $golden)) {
            Write-Host "  NO GOLDEN. Run with -UpdateGoldens." -ForegroundColor Red
            $results += @{ Name = $name; Status = "missing-golden" }
        }
        else {
            $comparison = Compare-RenderImages $golden $shots[0] $MaxDifferentPixels
            if ($comparison.Matches) {
                Write-Host "  PASS ($($comparison.DifferentPixels) edge pixels differ)" -ForegroundColor Green
                $results += @{ Name = $name; Status = "pass" }
            } else {
                Copy-Item $shots[0] (Join-Path $goldenRoot "$name.actual.png") -Force
                $detail = if ($comparison.DimensionsMatch) {
                    "more than $MaxDifferentPixels pixels differ"
                } else { "image dimensions differ" }
                Write-Host "  FAIL - $detail" -ForegroundColor Red
                $results += @{ Name = $name; Status = "fail" }
            }
        }
    }

    Write-Host ""
    Write-Host "=== SUMMARY ===" -ForegroundColor Cyan
    foreach ($r in $results) { "{0,-14} {1}" -f $r.Name, $r.Status | Write-Host }
    $bad = @($results | Where-Object { $_.Status -in @("fail", "error", "missing-golden", "no-state", "nondeterministic") })
    if ($bad.Count -gt 0) { exit 1 }
}
finally { Pop-Location }
