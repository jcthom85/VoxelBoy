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
$remoteStateDir = "/sdcard/Android/data/com.voxelboy/files/states"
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

function Set-AppPrivateRoms {
    param(
        [string]$AdbPath,
        [string]$Serial,
        [System.IO.FileInfo[]]$Files
    )

    # Files created by `adb shell` under /sdcard/Android/data are owned by the
    # shell user and are not reliably readable by the app on current Android.
    # Stage through /data/local/tmp, then copy as the debuggable app user.
    & $AdbPath -s $Serial shell run-as com.voxelboy mkdir -p files/roms | Out-Null
    & $AdbPath -s $Serial shell "run-as com.voxelboy sh -c 'rm -f files/roms/*'" | Out-Null
    foreach ($file in $Files) {
        # Give the ROM and its companions one shell-safe stem so .srm/.state
        # discovery still matches even when the source filename has spaces.
        $remoteName = "voxelboy-smoke$($file.Extension.ToLowerInvariant())"
        $temporary = "/data/local/tmp/$remoteName"
        & $AdbPath -s $Serial push $file.FullName $temporary | Out-Null
        & $AdbPath -s $Serial shell "run-as com.voxelboy sh -c 'cat $temporary > files/roms/$remoteName'" | Out-Null
        & $AdbPath -s $Serial shell rm -f $temporary | Out-Null
    }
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
    $romFiles = Get-ChildItem -Path (Join-Path $repo "roms") -Recurse -File |
        Where-Object {
            $_.Name -like $RomPattern -and
            ($_.Extension -in ".gb", ".gbc", ".srm", ".state")
        }

    if (-not ($romFiles | Where-Object { $_.Extension -in ".gb", ".gbc" })) {
        throw "No ROM matched '$RomPattern' under $(Join-Path $repo 'roms')."
    }
    if ($CleanRemoteRoms) {
        & $adb -s $Device shell "rm -rf $remoteRomDir" | Out-Null
    }
    Set-AppPrivateRoms $adb $Device $romFiles
    & $adb -s $Device shell "rm -rf $remoteCaptureDir" | Out-Null

    & $adb -s $Device shell am force-stop com.voxelboy
    & $adb -s $Device shell logcat -c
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
        # The developer toolbar is intentionally hidden during normal play, so
        # drive capture through the activity's automation command instead of a
        # coordinate that only happens to hit CAP in developer mode.
        & $adb -s $Device shell am start -n com.voxelboy/.MainActivity `
            --ez voxelboy.captureScene true --ei voxelboy.captureDelayMs 250 | Out-Null
        Start-Sleep -Seconds 2
    }

    if ($SaveState) {
        & $adb -s $Device shell "rm -f $remoteStateDir/voxelboy-smoke.state" | Out-Null
        & $adb -s $Device shell am start -n com.voxelboy/.MainActivity `
            --ez voxelboy.saveState true | Out-Null
        Start-Sleep -Seconds 2
        $savedState = & $adb -s $Device shell `
            "test -s $remoteStateDir/voxelboy-smoke.state && echo saved"
        if ($null -eq $savedState -or $savedState.ToString().Trim() -ne "saved") {
            throw "The app did not create a non-empty save state in $remoteStateDir."
        }
    }

    cmd /c "`"$adb`" -s $Device exec-out screencap -p > `"$localShot`""

    if ($CaptureScene) {
        New-Item -ItemType Directory -Force -Path $localCaptureDir | Out-Null
        $captureOutput = & $adb -s $Device shell `
            "ls -t $remoteCaptureDir/*.json 2>/dev/null | grep -v -- '-profile.json' | head -n 1"
        $latestCapture = if ($null -eq $captureOutput) { "" } else { $captureOutput.ToString().Trim() }
        if ($latestCapture) {
            & $adb -s $Device pull $latestCapture $localCaptureDir
            $latestPng = $latestCapture -replace '\.json$', '.png'
            & $adb -s $Device pull $latestPng $localCaptureDir
            Write-Host "Pulled latest scene capture $latestCapture"
        }
        else {
            throw "The app did not produce a scene capture. Screenshot: $localShot"
        }
    }

    $appErrors = & $adb -s $Device shell logcat -d -t 1200 |
        Select-String -Pattern "AndroidRuntime|FATAL EXCEPTION|com.voxelboy.*Exception|VoxelBoyRenderer.*shader|AudioTrack (play|write|pause) failed"
    if ($appErrors) {
        $appErrors | Select-Object -First 30
        throw "App errors were found in logcat."
    }

    Write-Host "Installed and captured $localShot on $Device"
}
finally {
    Pop-Location
}
