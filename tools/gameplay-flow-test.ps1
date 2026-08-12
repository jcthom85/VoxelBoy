param(
    [string]$Device = "",
    [string]$Avd = "",
    [switch]$SkipBuild,
    [switch]$SkipInstall
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$pkg = "com.voxelboy"
$remoteRoot = "/sdcard/Android/data/$pkg/files"
$remoteCaptureDir = "$remoteRoot/captures"
$remoteStateDir = "$remoteRoot/states"
$remoteState = "$remoteStateDir/Tetris.state"
$outputRoot = Join-Path $repo "captures\gameplay-flow"

function Get-AdbPath {
    $candidates = @()
    $localProperties = Join-Path $repo "local.properties"
    if (Test-Path $localProperties) {
        $sdkLine = Get-Content $localProperties |
            Where-Object { $_ -like "sdk.dir=*" } | Select-Object -First 1
        if ($sdkLine) {
            $sdkDir = $sdkLine.Substring("sdk.dir=".Length).Replace("\:", ":").Replace("\\", "\")
            $candidates += (Join-Path $sdkDir "platform-tools\adb.exe")
        }
    }
    if ($env:ANDROID_HOME) { $candidates += (Join-Path $env:ANDROID_HOME "platform-tools\adb.exe") }
    if ($env:ANDROID_SDK_ROOT) { $candidates += (Join-Path $env:ANDROID_SDK_ROOT "platform-tools\adb.exe") }
    $candidates += (Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe")
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path $candidate)) { return $candidate }
    }
    return "adb"
}

function Send-Command {
    param([string[]]$Extras)
    & $adb -s $Device shell am start -n "$pkg/.MainActivity" @Extras | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Activity command failed: $($Extras -join ' ')" }
}

function Stage-Rom {
    param([System.IO.FileInfo]$Rom)
    $temporary = "/data/local/tmp/Tetris.gb"
    & $adb -s $Device push $Rom.FullName $temporary | Out-Null
    & $adb -s $Device shell run-as $pkg mkdir -p files/roms | Out-Null
    & $adb -s $Device shell "run-as $pkg sh -c 'rm -f files/roms/*'" | Out-Null
    & $adb -s $Device shell "run-as $pkg sh -c 'cat $temporary > files/roms/Tetris.gb'" | Out-Null
    & $adb -s $Device shell rm -f $temporary | Out-Null
}

function Capture-Frame {
    param([string]$Name)
    & $adb -s $Device shell "rm -f $remoteCaptureDir/*" | Out-Null
    Send-Command @("--ez", "voxelboy.captureScene", "true", "--ei", "voxelboy.captureDelayMs", "0")
    Start-Sleep -Milliseconds 900
    $captureOutput = & $adb -s $Device shell `
        "ls -t $remoteCaptureDir/*.json 2>/dev/null | grep -v -- '-profile.json' | head -n 1"
    $latest = if ($null -eq $captureOutput) { "" } else { $captureOutput.ToString().Trim() }
    if (-not $latest) { throw "No scene capture was produced for '$Name'." }

    $json = Join-Path $outputRoot "$Name.json"
    $png = Join-Path $outputRoot "$Name-raw.png"
    & $adb -s $Device pull $latest $json | Out-Null
    & $adb -s $Device pull ($latest -replace '\.json$', '.png') $png | Out-Null
    if (-not (Test-Path $json) -or -not (Test-Path $png)) {
        throw "Capture '$Name' was not pulled completely."
    }
    return @{ Json = $json; Png = $png }
}

function Assert-GameplayCapture {
    param([hashtable]$Capture)
    $scene = Get-Content $Capture.Json -Raw | ConvertFrom-Json
    if ($scene.rom.title -ne "TETRIS") { throw "Expected TETRIS, captured '$($scene.rom.title)'." }
    if ($scene.activeState -ne "gameplay") {
        throw "Expected authored gameplay state, captured '$($scene.activeState)'."
    }
    if (-not $scene.sceneProfile.authored) { throw "Tetris gameplay did not use an authored profile." }
}

function Assert-TouchMask {
    param([string]$Name, [int]$X, [int]$Y, [int]$ExpectedMask)
    & $adb -s $Device shell logcat -c
    & $adb -s $Device shell input tap $X $Y | Out-Null
    Start-Sleep -Milliseconds 250
    $touchLog = (& $adb -s $Device shell logcat -d -s VoxelBoyActivity:I '*:S') -join "`n"
    if ($touchLog -notmatch "Touch buttons mask=$ExpectedMask(?:\D|$)") {
        throw "Touch target '$Name' did not emit button mask $ExpectedMask at ($X,$Y)."
    }
}

function Assert-TouchControls {
    # Read the actual ControlsView bounds from Android, then reproduce its
    # relative layout. This exercises MotionEvent hit testing across densities.
    & $adb -s $Device shell uiautomator dump /sdcard/voxelboy-window.xml | Out-Null
    $xml = (& $adb -s $Device shell cat /sdcard/voxelboy-window.xml) -join ""
    $viewMatches = [regex]::Matches($xml,
        'class="android\.view\.View"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if ($viewMatches.Count -eq 0) { throw "ControlsView bounds were not exposed by uiautomator." }
    $bounds = $viewMatches[$viewMatches.Count - 1].Groups
    $left = [double]$bounds[1].Value
    $top = [double]$bounds[2].Value
    $width = [double]$bounds[3].Value - $left
    $height = [double]$bounds[4].Value - $top
    if ($width -le 0 -or $height -le 0) { throw "ControlsView has invalid bounds." }

    $pad = [Math]::Min($width, $height) * 0.08
    $dpadSize = [Math]::Min($width * 0.38, $height * 0.58)
    $dpadCx = $left + $pad + $dpadSize / 2
    $dpadCy = $top + $height * 0.15 + $dpadSize / 2
    $directionOffset = $dpadSize * 0.35
    $buttonSize = [Math]::Min($width * 0.17, $height * 0.30)
    $aX = $left + $width - $pad - $buttonSize / 2
    $aY = $top + $height * 0.18 + $buttonSize / 2
    $bX = $left + $width - $pad - $buttonSize * 1.75
    $bY = $top + $height * 0.32 + $buttonSize / 2
    $pillY = $top + $height * (0.76 + 0.13 / 2)

    Assert-TouchMask "Right" ([int]($dpadCx + $directionOffset)) ([int]$dpadCy) 1
    Assert-TouchMask "Left" ([int]($dpadCx - $directionOffset)) ([int]$dpadCy) 2
    Assert-TouchMask "Up" ([int]$dpadCx) ([int]($dpadCy - $directionOffset)) 4
    Assert-TouchMask "Down" ([int]$dpadCx) ([int]($dpadCy + $directionOffset)) 8
    Assert-TouchMask "A" ([int]$aX) ([int]$aY) 16
    Assert-TouchMask "B" ([int]$bX) ([int]$bY) 32
    Assert-TouchMask "Select" ([int]($left + $width * (0.25 + 0.23 / 2))) ([int]$pillY) 64
    Assert-TouchMask "Start" ([int]($left + $width * (0.53 + 0.23 / 2))) ([int]$pillY) 128
}

Push-Location $repo
try {
    $adb = Get-AdbPath
    $Device = Resolve-VoxelBoyDevice $adb $Device $Avd
    if (-not $SkipBuild) {
        & .\gradlew.bat :app:assembleDebug --console=plain
        if ($LASTEXITCODE -ne 0) { throw "assembleDebug failed." }
    }
    & $adb -s $Device wait-for-device
    if (-not $SkipInstall) {
        $install = & $adb -s $Device install -r -t "app/build/outputs/apk/debug/app-debug.apk"
        if ($LASTEXITCODE -ne 0 -or $install -notcontains "Success") { throw "APK install failed: $install" }
    }

    $rom = Get-ChildItem (Join-Path $repo "roms") -Recurse -File |
        Where-Object { $_.Name -like "Tetris (W) (V1.1)*" -and $_.Extension -eq ".gb" } |
        Select-Object -First 1
    $initialState = Join-Path $repo "test-states\tetris\gameplay.state"
    if (-not $rom) { throw "Tetris (W) (V1.1) ROM is missing under roms/." }
    if (-not (Test-Path $initialState)) { throw "Committed gameplay state is missing: $initialState" }

    New-Item -ItemType Directory -Force $outputRoot | Out-Null
    Stage-Rom $rom
    & $adb -s $Device shell logcat -c
    & $adb -s $Device shell am force-stop $pkg
    Send-Command @("--ez", "voxelboy.pauseEmulation", "true")
    Start-Sleep -Seconds 3
    Assert-TouchControls

    # MainActivity creates this app-owned external directory during launch.
    & $adb -s $Device shell mkdir -p $remoteStateDir | Out-Null
    & $adb -s $Device push $initialState $remoteState | Out-Null
    Send-Command @("--ez", "voxelboy.pauseEmulation", "true", "--ez", "voxelboy.loadState", "true")
    Start-Sleep -Seconds 1
    Send-Command @("--ez", "voxelboy.saveState", "true")
    Start-Sleep -Seconds 1
    $savedSize = & $adb -s $Device shell "stat -c %s $remoteState 2>/dev/null"
    if ($null -eq $savedSize -or [long]$savedSize.ToString().Trim() -le 0) {
        throw "Save command did not create a non-empty Tetris.state."
    }

    # A loaded state has no published frame until emulation advances. Saving
    # before this reference step lets the restore path perform the same single
    # step and produce a byte-identical snapshot.
    Send-Command @("--ez", "voxelboy.stepFrame", "true")
    Start-Sleep -Milliseconds 500
    $baseline = Capture-Frame "baseline"
    Assert-GameplayCapture $baseline

    # Hold Down+A for deterministic emulated frames, then release. This drives
    # the same button mask consumed by both touch and hardware-key controls.
    Send-Command @("--ei", "voxelboy.setButtons", "24", "--ei", "voxelboy.stepFrames", "90")
    Send-Command @("--ei", "voxelboy.setButtons", "0", "--ez", "voxelboy.stepFrame", "true")
    Start-Sleep -Milliseconds 500
    $mutated = Capture-Frame "after-input"
    Assert-GameplayCapture $mutated

    $baselineHash = (Get-FileHash $baseline.Png -Algorithm SHA256).Hash
    $mutatedHash = (Get-FileHash $mutated.Png -Algorithm SHA256).Hash
    if ($baselineHash -eq $mutatedHash) { throw "Down+A input did not change the gameplay frame." }

    Send-Command @("--ez", "voxelboy.loadState", "true")
    Send-Command @("--ez", "voxelboy.stepFrame", "true")
    Start-Sleep -Milliseconds 700
    $restored = Capture-Frame "restored"
    Assert-GameplayCapture $restored
    $restoredHash = (Get-FileHash $restored.Png -Algorithm SHA256).Hash
    if ($baselineHash -ne $restoredHash) {
        throw "Loading the saved state did not restore the exact raw frame."
    }

    Send-Command @("--ez", "voxelboy.resetView", "true")
    Start-Sleep -Seconds 1
    $screen = Join-Path $outputRoot "restored-3d.png"
    if (-not (Get-StableScreenshot -AdbPath $adb -Serial $Device -Destination $screen)) {
        throw "The restored 3D scene never reached a stable screenshot."
    }

    # Resume real-time emulation long enough for the runtime's one-second
    # diagnostic ticker to report both frame and generated PCM rates.
    & $adb -s $Device shell logcat -c
    Send-Command @("--ez", "voxelboy.resumeEmulation", "true")
    Start-Sleep -Seconds 3
    $timingLines = & $adb -s $Device shell logcat -d -s VoxelBoyActivity:I '*:S' |
        Select-String -Pattern "TETRIS.*emu ([0-9.]+) fps, audio ([0-9]+) Hz"
    if (-not $timingLines) { throw "No Tetris runtime timing diagnostic was logged." }
    $timing = $timingLines[-1].Matches[0]
    $fps = [double]$timing.Groups[1].Value
    $audioHz = [int]$timing.Groups[2].Value
    if ($fps -lt 55 -or $fps -gt 65) { throw "Emulation timing is out of range: $fps fps." }
    if ($audioHz -lt 42000 -or $audioHz -gt 46000) { throw "Audio generation is out of range: $audioHz Hz." }

    $errors = & $adb -s $Device shell logcat -d -t 1200 |
        Select-String -Pattern "AndroidRuntime|FATAL EXCEPTION|VoxelBoyRenderer.*shader|EmulationRuntime.*failed|AudioTrack.*failed"
    if ($errors) {
        $errors | Select-Object -First 30
        throw "App errors were found in logcat."
    }

    $model = (& $adb -s $Device shell getprop ro.product.model).ToString().Trim()
    $android = (& $adb -s $Device shell getprop ro.build.version.release).ToString().Trim()
    $abi = (& $adb -s $Device shell getprop ro.product.cpu.abi).ToString().Trim()
    $qemu = (& $adb -s $Device shell getprop ro.kernel.qemu).ToString().Trim()
    $result = [ordered]@{
        format = "voxelboy-gameplay-flow-v1"
        capturedAt = (Get-Date).ToString("o")
        device = [ordered]@{
            serial = $Device
            model = $model
            android = $android
            abi = $abi
            emulator = ($qemu -eq "1" -or $Device -like "emulator-*")
        }
        game = "TETRIS"
        activeState = "gameplay"
        input = [ordered]@{
            mask = 24
            frames = 90
            baselineSha256 = $baselineHash
            afterInputSha256 = $mutatedHash
            changed = ($baselineHash -ne $mutatedHash)
            touchMasksVerified = @(1, 2, 4, 8, 16, 32, 64, 128)
        }
        saveLoad = [ordered]@{
            stateBytes = [long]$savedSize.ToString().Trim()
            restoredSha256 = $restoredHash
            exactFrameRestored = ($baselineHash -eq $restoredHash)
        }
        runtime = [ordered]@{ fps = $fps; audioHz = $audioHz }
        renderer = [ordered]@{ stableScreenshot = "restored-3d.png" }
        logcatErrors = 0
        status = "pass"
    }
    $result | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $outputRoot "result.json") -Encoding UTF8

    Write-Host "Gameplay flow PASS on $Device" -ForegroundColor Green
    Write-Host "  input changed raw frame: $($baselineHash.Substring(0, 12)) -> $($mutatedHash.Substring(0, 12))"
    Write-Host "  save/load restored frame: $($restoredHash.Substring(0, 12))"
    Write-Host "  runtime: $fps fps, audio $audioHz Hz"
    Write-Host "  evidence: $outputRoot"
}
finally {
    Pop-Location
}
