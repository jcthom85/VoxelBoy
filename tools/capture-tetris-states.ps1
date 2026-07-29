param(
    [string]$Device = "",
    [string]$Avd = "",
    [string]$Prefix = "tetris_state",
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [switch]$KeepSave,
    [switch]$CaptureStressStates,
    [switch]$CaptureSceneData,
    [int]$StressCycles = 80
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$romDir = Join-Path $repo "roms"
$remoteRomDir = "/sdcard/Android/data/com.voxelboy/files/roms"
$remoteCaptureDir = "/sdcard/Android/data/com.voxelboy/files/captures"
$remoteProfileOverride = "/sdcard/Android/data/com.voxelboy/files/profiles/Tetris_W_V1.1_.json"

function Get-AdbPath {
    param([string]$RepoPath)

    $adb = "adb"
    $localProperties = Join-Path $RepoPath "local.properties"
    if (Test-Path $localProperties) {
        $sdkLine = Get-Content $localProperties | Where-Object { $_ -like "sdk.dir=*" } | Select-Object -First 1
        if ($sdkLine) {
            $sdkDir = $sdkLine.Substring("sdk.dir=".Length).Replace("\:", ":").Replace("\\", "\")
            $sdkAdb = Join-Path $sdkDir "platform-tools\adb.exe"
            if (Test-Path $sdkAdb) {
                return $sdkAdb
            }
        }
    }
    if ($env:ANDROID_HOME) {
        $homeAdb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
        if (Test-Path $homeAdb) {
            return $homeAdb
        }
    }
    if ($env:ANDROID_SDK_ROOT) {
        $rootAdb = Join-Path $env:ANDROID_SDK_ROOT "platform-tools\adb.exe"
        if (Test-Path $rootAdb) {
            return $rootAdb
        }
    }
    return $adb
}

function Get-ScreenSize {
    param(
        [string]$AdbPath,
        [string]$Serial
    )

    $sizeLine = (& $AdbPath -s $Serial shell wm size | Select-Object -First 1)
    if ($sizeLine -match "(\d+)x(\d+)") {
        return @{ Width = [int]$Matches[1]; Height = [int]$Matches[2] }
    }
    return @{ Width = 1080; Height = 2400 }
}

function Get-Point {
    param(
        [hashtable]$Size,
        [double]$X,
        [double]$Y
    )

    return @([int]($Size.Width * $X), [int]($Size.Height * $Y))
}

function Save-Screenshot {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [string]$Path
    )

    cmd /c "`"$AdbPath`" -s $Serial exec-out screencap -p > `"$Path`""
    Write-Host "Captured $Path"
}

function Pull-LatestSceneCapture {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [string]$LocalDir
    )

    New-Item -ItemType Directory -Force -Path $LocalDir | Out-Null
    $latestCapture = (& $AdbPath -s $Serial shell "ls -t $remoteCaptureDir/*.json 2>/dev/null | grep -v -- '-profile.json' | head -n 1").Trim()
    if (-not $latestCapture) {
        Write-Host "No scene capture found at $remoteCaptureDir"
        return
    }
    & $AdbPath -s $Serial pull $latestCapture $LocalDir
    $latestPng = $latestCapture -replace '\.json$', '.png'
    & $AdbPath -s $Serial pull $latestPng $LocalDir
    Write-Host "Pulled latest scene capture $latestCapture"
}

function Capture-SceneData {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [hashtable]$Size,
        [string]$LocalDir
    )

    $dev = Get-Point $Size 0.50 0.28
    & $AdbPath -s $Serial shell input swipe $dev[0] $dev[1] $dev[0] $dev[1] 900
    Start-Sleep -Seconds 1
    $cap = Get-Point $Size 0.27 0.025
    & $AdbPath -s $Serial shell input tap $cap[0] $cap[1]
    Start-Sleep -Seconds 2
    Pull-LatestSceneCapture $AdbPath $Serial $LocalDir
}

function Invoke-Key {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [string]$KeyCode,
        [int]$DelayMs = 180
    )

    & $AdbPath -s $Serial shell input keyevent $KeyCode
    Start-Sleep -Milliseconds $DelayMs
}

function Invoke-Keys {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [string[]]$Keys,
        [int]$DelayMs = 180
    )

    foreach ($key in $Keys) {
        Invoke-Key $AdbPath $Serial $key $DelayMs
    }
}

Push-Location $repo
try {
    $adb = Get-AdbPath $repo
    $Device = Resolve-VoxelBoyDevice $adb $Device $Avd
    if (-not $SkipBuild) {
        & .\gradlew.bat assembleDebug --console=plain
    }

    & $adb -s $Device wait-for-device
    if (-not $SkipInstall) {
        & $adb -s $Device install -r "app/build/outputs/apk/debug/app-debug.apk"
    }

    & $adb -s $Device shell rm -f $remoteProfileOverride
    & $adb -s $Device shell mkdir -p $remoteRomDir
    if (-not $KeepSave) {
        & $adb -s $Device shell "rm -f $remoteRomDir/*.sav $remoteRomDir/*.srm $remoteRomDir/*.state 2>/dev/null"
    }

    $tetris = Get-ChildItem -Path $romDir -Recurse -File |
        Where-Object { $_.Name -like "Tetris*" -and $_.Extension -in ".gb", ".gbc" } |
        Select-Object -First 1
    if (-not $tetris) {
        throw "No Tetris ROM found under $romDir"
    }
    & $adb -s $Device push $tetris.FullName "$remoteRomDir/"
    Write-Host "Pushed ROM $($tetris.Name)"

    & $adb -s $Device shell logcat -c
    & $adb -s $Device shell am force-stop com.voxelboy
    & $adb -s $Device shell am start -n com.voxelboy/.MainActivity
    Start-Sleep -Seconds 2

    $size = Get-ScreenSize $adb $Device

    Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-01-startup-loading.png")

    Start-Sleep -Seconds 6
    Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-02-attract-gameplay.png")

    Invoke-Key $adb $Device "KEYCODE_BUTTON_START" 900
    Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-03-started.png")

    Invoke-Key $adb $Device "KEYCODE_BUTTON_START" 900
    Start-Sleep -Seconds 3
    Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-04-opening-gameplay.png")

    $setupKeys = @(
        "KEYCODE_DPAD_RIGHT", "KEYCODE_DPAD_RIGHT", "KEYCODE_BUTTON_A",
        "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN",
        "KEYCODE_DPAD_LEFT", "KEYCODE_DPAD_LEFT", "KEYCODE_BUTTON_A",
        "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN",
        "KEYCODE_DPAD_RIGHT", "KEYCODE_BUTTON_A",
        "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN"
    )
    Invoke-Keys $adb $Device $setupKeys 220
    Start-Sleep -Seconds 6
    Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-05-driven-gameplay.png")

    $from = Get-Point $size 0.42 0.31
    $to = Get-Point $size 0.70 0.22
    & $adb -s $Device shell input swipe $from[0] $from[1] $to[0] $to[1] 900
    Start-Sleep -Seconds 2
    Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-06-driven-moderate-rotate.png")

    $reset = Get-Point $size 0.50 0.30
    & $adb -s $Device shell input tap $reset[0] $reset[1]
    Start-Sleep -Seconds 1

    $from = Get-Point $size 0.28 0.38
    $to = Get-Point $size 0.86 0.11
    & $adb -s $Device shell input swipe $from[0] $from[1] $to[0] $to[1] 1400
    Start-Sleep -Seconds 2
    Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-07-driven-strong-rotate.png")

    if ($CaptureStressStates) {
        $stressKeys = @(
            "KEYCODE_DPAD_RIGHT", "KEYCODE_DPAD_RIGHT", "KEYCODE_BUTTON_A",
            "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN",
            "KEYCODE_DPAD_LEFT", "KEYCODE_BUTTON_A",
            "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_DOWN"
        )
        for ($i = 0; $i -lt $StressCycles; $i++) {
            Invoke-Keys $adb $Device $stressKeys 90
        }
        Start-Sleep -Seconds 2
        Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-08-stress-stack.png")
        if ($CaptureSceneData) {
            Capture-SceneData $adb $Device $size (Join-Path $repo "captures")
        }

        $reset = Get-Point $size 0.50 0.30
        & $adb -s $Device shell input tap $reset[0] $reset[1]
        Start-Sleep -Seconds 1

        $from = Get-Point $size 0.28 0.38
        $to = Get-Point $size 0.86 0.11
        & $adb -s $Device shell input swipe $from[0] $from[1] $to[0] $to[1] 1400
        Start-Sleep -Seconds 2
        Save-Screenshot $adb $Device (Join-Path $repo "$Prefix-09-stress-strong-rotate.png")
    }

    $appErrors = (& $adb -s $Device shell logcat -d -t 900 |
        Select-String -Pattern "AndroidRuntime|FATAL EXCEPTION|com.voxelboy.*Exception|VoxelBoyRenderer.*shader")
    if ($appErrors) {
        $appErrors | Select-Object -First 30
        throw "App errors were found in logcat."
    }

    Write-Host "Tetris state capture complete for $Device"
} finally {
    Pop-Location
}
