# Frame-accurate Tetris driver.
#
# Sending key events relies on wall-clock timing, so it cannot land on a chosen
# frame of a short animation - which is why the line-clear flash could not be
# captured before. This holds a button mask while emulation is paused and steps
# an exact number of frames, so a sequence replays identically every time.
#
#   . .\tools\drive-tetris.ps1
#   Start-TetrisDrive
#   Step 30                  # 30 frames, no buttons
#   Press Down 16            # hold Down for 16 frames
#   Tap Start                # press for 4 frames, release for 4
#   Save-Drive line-clear    # pull a save state into test-states\tetris

$script:VbAdb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$script:VbDevice = "emulator-5556"
$script:VbPkg = "com.voxelboy"

# Bit order matches NativeEmulator / SameBoy's GB_key_mask_t.
$script:VbButtons = @{
    None = 0; Right = 1; Left = 2; Up = 4; Down = 8
    A = 16; B = 32; Select = 64; Start = 128
}

function Send-Vb {
    param([string[]]$Extras)
    $args = @('-s', $script:VbDevice, 'shell', 'am', 'start', '-n', "$($script:VbPkg)/.MainActivity") + $Extras
    & $script:VbAdb @args | Out-Null
}

function Start-TetrisDrive {
    param([string]$Device = "emulator-5556")
    $script:VbDevice = $Device
    Send-Vb @('--ez', 'voxelboy.pauseEmulation', 'true')
    Start-Sleep -Milliseconds 600
    Send-Vb @('--ei', 'voxelboy.setButtons', '0')
    Start-Sleep -Milliseconds 200
}

function Step {
    param([int]$Frames = 1)
    Send-Vb @('--ei', 'voxelboy.stepFrames', "$Frames")
    Start-Sleep -Milliseconds (250 + $Frames * 6)
}

function Press {
    param([string]$Button, [int]$Frames = 8)
    $mask = $script:VbButtons[$Button]
    Send-Vb @('--ei', 'voxelboy.setButtons', "$mask", '--ei', 'voxelboy.stepFrames', "$Frames")
    Start-Sleep -Milliseconds (250 + $Frames * 6)
    Send-Vb @('--ei', 'voxelboy.setButtons', '0')
    Start-Sleep -Milliseconds 150
}

function Tap {
    param([string]$Button, [int]$Hold = 4, [int]$Release = 6)
    Press $Button $Hold
    Step $Release
}

function Save-Drive {
    param([Parameter(Mandatory = $true)][string]$Name)
    $repo = Resolve-Path (Join-Path $PSScriptRoot "..")
    $dir = Join-Path $repo "test-states\tetris"
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    Send-Vb @('--ez', 'voxelboy.saveState', 'true')
    Start-Sleep -Seconds 3
    & $script:VbAdb -s $script:VbDevice pull `
        "/sdcard/Android/data/$($script:VbPkg)/files/states/Tetris_W_V1.1_.state" `
        (Join-Path $dir "$Name.state") | Out-Null
    Write-Host "saved $Name"
}

function Shot-Drive {
    param([Parameter(Mandatory = $true)][string]$Path)
    cmd /c "`"$($script:VbAdb)`" -s $($script:VbDevice) exec-out screencap -p > `"$Path`""
}

function Get-DriveFrame {
    # Pulls the emulator's 160x144 frame via a scene capture, for inspecting
    # exactly which frame of an animation the driver is sitting on.
    param([Parameter(Mandatory = $true)][string]$OutDir)
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    & $script:VbAdb -s $script:VbDevice shell "rm -f /sdcard/Android/data/$($script:VbPkg)/files/captures/*" | Out-Null
    $latest = $null
    for ($try = 0; $try -lt 5 -and -not $latest; $try++) {
        Send-Vb @('--ez', 'voxelboy.captureScene', 'true', '--ei', 'voxelboy.captureDelayMs', '0')
        Start-Sleep -Seconds 2
        $raw = & $script:VbAdb -s $script:VbDevice shell "ls -t /sdcard/Android/data/$($script:VbPkg)/files/captures/*.json 2>/dev/null | grep -v -- '-profile.json' | head -n 1"
        if ($raw) { $latest = ([string]$raw).Trim() }
    }
    if (-not $latest) { Write-Host "no capture produced"; return $null }
    $json = Join-Path $OutDir "frame.json"
    & $script:VbAdb -s $script:VbDevice pull $latest $json | Out-Null
    & $script:VbAdb -s $script:VbDevice pull ($latest -replace '\.json$', '.png') (Join-Path $OutDir "frame.png") | Out-Null
    return $json
}
