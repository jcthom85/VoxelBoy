param(
    [string]$Device = "",
    [string]$Avd = "",
    [string]$Prefix = "tetris-regression",
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [string[]]$States = @()
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$stateRoot = Join-Path $repo "test-states\tetris"
$captureRoot = Join-Path $repo "captures\regression"
$remoteRoot = "/sdcard/Android/data/com.voxelboy/files"
$remoteRomDir = "$remoteRoot/roms"
$remoteStateDir = "$remoteRoot/states"
$remoteState = "$remoteRoot/states/Tetris.state"
$remoteCaptureDir = "$remoteRoot/captures"

function Get-AdbPath {
    $localProperties = Join-Path $repo "local.properties"
    if (Test-Path $localProperties) {
        $sdkLine = Get-Content $localProperties | Where-Object { $_ -like "sdk.dir=*" } | Select-Object -First 1
        if ($sdkLine) {
            $sdkDir = $sdkLine.Substring("sdk.dir=".Length).Replace("\:", ":").Replace("\\", "\")
            $candidate = Join-Path $sdkDir "platform-tools\adb.exe"
            if (Test-Path $candidate) { return $candidate }
        }
    }
    return "adb"
}

# Captures once the picture has settled. Several Tetris screens carry blinking
# cursor sprites, so a shot taken at a fixed offset lands on a different blink
# phase run to run and the same state compares unequal to itself.
function Save-Screenshot {
    param([string]$Path)
    if (-not (Get-StableScreenshot -AdbPath $adb -Serial $Device -Destination $Path)) {
        Write-Host "  WARNING: $Path never stopped changing" -ForegroundColor Yellow
    }
}

function Pull-LatestCapture {
    param([string]$Name)
    $captureOutput = & $adb -s $Device shell `
        "ls -t $remoteCaptureDir/*.json 2>/dev/null | grep -v -- '-profile.json' | head -n 1"
    $latest = if ($null -eq $captureOutput) { "" } else { $captureOutput.ToString().Trim() }
    if (-not $latest) { throw "No scene capture was produced for $Name" }
    & $adb -s $Device pull $latest (Join-Path $captureRoot "$Prefix-$Name.json") | Out-Null
    $png = $latest -replace '\.json$', '.png'
    & $adb -s $Device pull $png (Join-Path $captureRoot "$Prefix-$Name-raw.png") | Out-Null
}

function Set-TetrisRom {
    param([System.IO.FileInfo]$Rom)
    $temporary = "/data/local/tmp/Tetris.gb"
    & $adb -s $Device push $Rom.FullName $temporary | Out-Null
    & $adb -s $Device shell run-as com.voxelboy mkdir -p files/roms | Out-Null
    & $adb -s $Device shell "run-as com.voxelboy sh -c 'rm -f files/roms/*'" | Out-Null
    & $adb -s $Device shell "run-as com.voxelboy sh -c 'cat $temporary > files/roms/Tetris.gb'" | Out-Null
    & $adb -s $Device shell rm -f $temporary | Out-Null
    # Remove stale external ROMs that would otherwise win the app's preferred
    # Tetris match and make the loaded state target the wrong file.
    & $adb -s $Device shell "rm -f $remoteRomDir/* 2>/dev/null" | Out-Null
}

Push-Location $repo
try {
    $adb = Get-AdbPath
    $Device = Resolve-VoxelBoyDevice $adb $Device $Avd
    if (-not $SkipBuild) {
        & .\gradlew.bat assembleDebug --console=plain
    }
    & $adb -s $Device wait-for-device
    if (-not $SkipInstall) {
        & $adb -s $Device install -r "app/build/outputs/apk/debug/app-debug.apk"
    }

    New-Item -ItemType Directory -Force -Path $captureRoot | Out-Null
    & $adb -s $Device shell mkdir -p $remoteStateDir $remoteCaptureDir
    $rom = Get-ChildItem (Join-Path $repo "roms") -Recurse -File |
        Where-Object { $_.Name -like "Tetris*" -and $_.Extension -in ".gb", ".gbc" } |
        Select-Object -First 1
    if (-not $rom) { throw "No Tetris ROM found under $repo\roms" }
    Set-TetrisRom $rom

    $stateFiles = Get-ChildItem $stateRoot -Filter *.state -File
    if ($States.Count -gt 0) {
        $stateFiles = $stateFiles | Where-Object { $_.BaseName -in $States }
    }
    if (-not $stateFiles) { throw "No matching states found under $stateRoot" }

    & $adb -s $Device shell logcat -c
    & $adb -s $Device shell am force-stop com.voxelboy
    & $adb -s $Device shell am start -n com.voxelboy/.MainActivity --ez voxelboy.pauseEmulation true | Out-Null
    Start-Sleep -Seconds 5

    foreach ($state in $stateFiles) {
        $name = $state.BaseName
        & $adb -s $Device push $state.FullName $remoteState | Out-Null
        & $adb -s $Device shell am start -n com.voxelboy/.MainActivity `
            --ez voxelboy.pauseEmulation true `
            --ez voxelboy.loadState true `
            --ez voxelboy.stepFrame true `
            --ez voxelboy.resetView true | Out-Null
        Start-Sleep -Seconds 1
        & $adb -s $Device shell am start -n com.voxelboy/.MainActivity `
            --ez voxelboy.captureScene true `
            --ei voxelboy.captureDelayMs 0 | Out-Null
        Start-Sleep -Seconds 3
        Save-Screenshot (Join-Path $captureRoot "$Prefix-$name-3d.png")
        Pull-LatestCapture $name
        Write-Host "Captured deterministic Tetris state: $name"
    }

    & $adb -s $Device shell am start -n com.voxelboy/.MainActivity --ez voxelboy.resumeEmulation true | Out-Null
    $errors = (& $adb -s $Device shell logcat -d -t 1200 |
        Select-String -Pattern "FATAL EXCEPTION|AndroidRuntime|VoxelBoyRenderer.*shader|EmulationRuntime.*failed")
    if ($errors) {
        $errors | Select-Object -First 30
        throw "App errors were found in logcat"
    }
    Write-Host "Regression captures written to $captureRoot"
} finally {
    Pop-Location
}
