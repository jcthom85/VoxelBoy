param(
    [string]$Device = "",
    [string]$Avd = "",
    [string]$RomPattern = "Legend of Zelda, The - Link's Awakening DX*",
    [bool]$CleanRemoteRoms = $true,
    [bool]$RunGameplayMacro = $true,
    [bool]$CaptureScene = $true,
    [bool]$SaveState = $false
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$remoteRomDir = "/sdcard/Android/data/com.voxelboy/files/roms"
$remoteCaptureDir = "/sdcard/Android/data/com.voxelboy/files/captures"
$localShot = Join-Path $repo "voxelboy-emulator-smoke.png"
$localCaptureDir = Join-Path $repo "captures"

function Invoke-AdbKey {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [string]$KeyCode,
        [int]$DelayMs = 650
    )
    & $AdbPath -s $Serial shell input keyevent $KeyCode
    Start-Sleep -Milliseconds $DelayMs
}

function Get-ScreenTap {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [double]$X,
        [double]$Y
    )
    $sizeLine = (& $AdbPath -s $Serial shell wm size | Select-Object -First 1)
    if ($sizeLine -match "(\d+)x(\d+)") {
        $width = [int]$Matches[1]
        $height = [int]$Matches[2]
        return @([int]($width * $X), [int]($height * $Y))
    }
    return @(540, 120)
}

Push-Location $repo
try {
    $adb = "adb"
    $localProperties = Join-Path $repo "local.properties"
    if (Test-Path $localProperties) {
        $sdkLine = Get-Content $localProperties | Where-Object { $_ -like "sdk.dir=*" } | Select-Object -First 1
        if ($sdkLine) {
            $sdkDir = $sdkLine.Substring("sdk.dir=".Length).Replace("\:", ":").Replace("\\", "\")
            $sdkAdb = Join-Path $sdkDir "platform-tools\adb.exe"
            if (Test-Path $sdkAdb) {
                $adb = $sdkAdb
            }
        }
    }
    if ($adb -eq "adb" -and $env:ANDROID_HOME) {
        $homeAdb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
        if (Test-Path $homeAdb) {
            $adb = $homeAdb
        }
    }
    if ($adb -eq "adb" -and $env:ANDROID_SDK_ROOT) {
        $rootAdb = Join-Path $env:ANDROID_SDK_ROOT "platform-tools\adb.exe"
        if (Test-Path $rootAdb) {
            $adb = $rootAdb
        }
    }

    $Device = Resolve-VoxelBoyDevice $adb $Device $Avd

    & .\gradlew.bat assembleDebug
    & $adb -s $Device wait-for-device
    & $adb -s $Device install -r "app/build/outputs/apk/debug/app-debug.apk"
    if ($CleanRemoteRoms) {
        & $adb -s $Device shell rm -rf $remoteRomDir
    }
    & $adb -s $Device shell mkdir -p $remoteRomDir

    $romFiles = Get-ChildItem -Path (Join-Path $repo "roms") -Recurse -File |
        Where-Object {
            $_.Name -like $RomPattern -and
            ($_.Extension -in ".gb", ".gbc", ".srm", ".state")
        }

    foreach ($file in $romFiles) {
        & $adb -s $Device push $file.FullName "$remoteRomDir/"
    }

    & $adb -s $Device shell am force-stop com.voxelboy
    & $adb -s $Device shell monkey -p com.voxelboy -c android.intent.category.LAUNCHER 1
    Start-Sleep -Seconds 8

    if ($RunGameplayMacro) {
        Invoke-AdbKey $adb $Device "KEYCODE_BUTTON_START" 900
        Invoke-AdbKey $adb $Device "KEYCODE_BUTTON_A" 900
        Invoke-AdbKey $adb $Device "KEYCODE_BUTTON_A" 900
        Invoke-AdbKey $adb $Device "KEYCODE_BUTTON_START" 900
        Invoke-AdbKey $adb $Device "KEYCODE_BUTTON_A" 900
        Invoke-AdbKey $adb $Device "KEYCODE_DPAD_DOWN" 500
        Invoke-AdbKey $adb $Device "KEYCODE_BUTTON_A" 1200
        Start-Sleep -Seconds 5
    }

    if ($CaptureScene) {
        $cap = Get-ScreenTap $adb $Device 0.50 0.05
        & $adb -s $Device shell input tap $cap[0] $cap[1]
        Start-Sleep -Seconds 2
    }

    if ($SaveState) {
        $save = Get-ScreenTap $adb $Device 0.50 0.085
        & $adb -s $Device shell input tap $save[0] $save[1]
        Start-Sleep -Seconds 2
    }

    cmd /c "`"$adb`" -s $Device exec-out screencap -p > `"$localShot`""

    if ($CaptureScene) {
        New-Item -ItemType Directory -Force -Path $localCaptureDir | Out-Null
        $latestCapture = (& $adb -s $Device shell "ls -t $remoteCaptureDir/*.json 2>/dev/null | head -n 1").Trim()
        if ($latestCapture) {
            & $adb -s $Device pull $latestCapture $localCaptureDir
            $latestPng = $latestCapture -replace '\.json$', '.png'
            & $adb -s $Device pull $latestPng $localCaptureDir
            Write-Host "Pulled latest scene capture $latestCapture"
        }
    }

    Write-Host "Installed and captured $localShot on $Device"
}
finally {
    Pop-Location
}
