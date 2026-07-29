param(
    [string]$Device = "",
    [string]$Avd = "",
    [string]$Prefix = "visual_orbit",
    [int]$WaitSeconds = 36,
    [switch]$SkipBuild,
    [switch]$SkipInstall
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$romDir = Join-Path $repo "roms"
$remoteRomDir = "/sdcard/Android/data/com.voxelboy/files/roms"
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

    $tetris = Get-ChildItem -Path $romDir -Recurse -File |
        Where-Object { $_.Name -like "Tetris*" -and $_.Extension -in ".gb", ".gbc" } |
        Select-Object -First 1
    if ($tetris) {
        & $adb -s $Device push $tetris.FullName "$remoteRomDir/"
        Write-Host "Pushed ROM $($tetris.Name)"
    }

    & $adb -s $Device shell logcat -c
    & $adb -s $Device shell am force-stop com.voxelboy
    & $adb -s $Device shell am start -n com.voxelboy/.MainActivity
    Start-Sleep -Seconds $WaitSeconds

    $size = Get-ScreenSize $adb $Device
    $baseline = Join-Path $repo "$Prefix-baseline.png"
    $moderate = Join-Path $repo "$Prefix-moderate.png"
    $strong = Join-Path $repo "$Prefix-strong.png"

    Save-Screenshot $adb $Device $baseline

    $from = Get-Point $size 0.42 0.31
    $to = Get-Point $size 0.70 0.22
    & $adb -s $Device shell input swipe $from[0] $from[1] $to[0] $to[1] 900
    Start-Sleep -Seconds 2
    Save-Screenshot $adb $Device $moderate

    $reset = Get-Point $size 0.50 0.30
    & $adb -s $Device shell input tap $reset[0] $reset[1]
    Start-Sleep -Seconds 1

    $from = Get-Point $size 0.28 0.38
    $to = Get-Point $size 0.86 0.11
    & $adb -s $Device shell input swipe $from[0] $from[1] $to[0] $to[1] 1400
    Start-Sleep -Seconds 2
    Save-Screenshot $adb $Device $strong

    $appErrors = (& $adb -s $Device shell logcat -d -t 700 |
        Select-String -Pattern "AndroidRuntime|FATAL EXCEPTION|com.voxelboy.*Exception|VoxelBoyRenderer.*shader")
    if ($appErrors) {
        $appErrors | Select-Object -First 30
        throw "App errors were found in logcat."
    }

    Write-Host "Visual orbit capture complete for $Device"
} finally {
    Pop-Location
}
