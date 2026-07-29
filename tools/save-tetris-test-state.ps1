param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[a-z0-9][a-z0-9-]*$')]
    [string]$Name,
    [string]$Device = "",
    [string]$Avd = "",
    [switch]$Capture
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")
$repo = Resolve-Path (Join-Path $PSScriptRoot "..")
$adb = "adb"
$localProperties = Join-Path $repo "local.properties"
if (Test-Path $localProperties) {
    $sdkLine = Get-Content $localProperties | Where-Object { $_ -like "sdk.dir=*" } | Select-Object -First 1
    if ($sdkLine) {
        $sdkDir = $sdkLine.Substring("sdk.dir=".Length).Replace("\:", ":").Replace("\\", "\")
        $candidate = Join-Path $sdkDir "platform-tools\adb.exe"
        if (Test-Path $candidate) { $adb = $candidate }
    }
}

$Device = Resolve-VoxelBoyDevice $adb $Device $Avd

$remoteRoot = "/sdcard/Android/data/com.voxelboy/files"
$remoteState = "$remoteRoot/states/Tetris_W_V1.1_.state"
$stateRoot = Join-Path $repo "test-states\tetris"
New-Item -ItemType Directory -Force -Path $stateRoot | Out-Null

$captureArg = @()
if ($Capture) {
    $captureArg = @("--ez", "voxelboy.captureScene", "true", "--ei", "voxelboy.captureDelayMs", "150")
}
& $adb -s $Device shell am start -n com.voxelboy/.MainActivity `
    --ez voxelboy.pauseEmulation true `
    --ez voxelboy.saveState true @captureArg | Out-Null
Start-Sleep -Seconds 1
& $adb -s $Device pull $remoteState (Join-Path $stateRoot "$Name.state") | Out-Null
& $adb -s $Device shell am start -n com.voxelboy/.MainActivity --ez voxelboy.resumeEmulation true | Out-Null
Write-Host "Saved deterministic Tetris state: $Name"
