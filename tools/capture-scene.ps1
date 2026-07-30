# Pulls one scene capture (JSON + raw framebuffer PNG) for whatever the app is
# currently showing, into a named file. Game-agnostic, unlike the per-game
# regression scripts, so it can be used while exploring a ROM that has no
# profile and no save states yet.
#
#   .\tools\capture-scene.ps1 -Name title -OutDir captures\drmario

param(
    [Parameter(Mandatory = $true)][string]$Name,
    [string]$OutDir = "captures\scene",
    [string]$Device = "emulator-5556"
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$pkg = "com.voxelboy"
$captures = "/sdcard/Android/data/$pkg/files/captures"

function Invoke-AdbQuiet {
    param([string[]]$AdbArgs)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try { $out = & $adb @AdbArgs 2>&1; return (($out | ForEach-Object { $_.ToString() }) -join "`n") }
    finally { $ErrorActionPreference = $prev }
}

# Cleared so the newest capture is certainly this one, not a leftover from an
# earlier ROM - the mistake that made the accuracy gate measure the wrong game.
Invoke-AdbQuiet @('-s', $Device, 'shell', "cd $captures && rm -f *") | Out-Null
Invoke-AdbQuiet @('-s', $Device, 'shell', 'am', 'start', '-n', "$pkg/.MainActivity",
    '--ez', 'voxelboy.captureScene', 'true', '--ei', 'voxelboy.captureDelayMs', '0') | Out-Null
Start-Sleep -Seconds 3

$latest = (Invoke-AdbQuiet @('-s', $Device, 'shell',
    "ls -t $captures/*.json 2>/dev/null | grep -v -- '-profile.json' | head -n 1")).Trim()
if (-not $latest -or $latest -match "No such file") {
    Write-Host "no capture produced - is a ROM loaded?" -ForegroundColor Yellow
    exit 1
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Invoke-AdbQuiet @('-s', $Device, 'pull', $latest, (Join-Path $OutDir "$Name.json")) | Out-Null
Invoke-AdbQuiet @('-s', $Device, 'pull', ($latest -replace '\.json$', '.png'),
    (Join-Path $OutDir "$Name-raw.png")) | Out-Null
if (-not (Get-StableScreenshot -AdbPath $adb -Serial $Device -Destination (Join-Path $OutDir "$Name-3d.png"))) {
    Write-Host "  (3d screenshot never settled)" -ForegroundColor Yellow
}
Write-Host "captured $Name"
