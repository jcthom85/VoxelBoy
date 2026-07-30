# Shared emulator resolution for the VoxelBoy tooling.
#
# Emulator serials (emulator-5554, emulator-5556, ...) are handed out by start
# order, not by AVD, so hardcoding one breaks as soon as emulators are launched
# in a different order or a second project's emulator is running. Resolve by AVD
# name instead.
#
# Dot-source from a script:  . (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$VoxelBoyDefaultAvd = "Medium_Phone_2"

<#
.SYNOPSIS
Screenshots the device once the picture has stopped changing.

.DESCRIPTION
Taking one screenshot after a fixed sleep captures whatever happens to be on
screen at that instant, which is not necessarily the frame under test: a slow
ROM load yields a blank surface, and a golden comparison against that reports a
render regression that does not exist. Capturing until two consecutive shots are
byte-identical waits for the real thing instead of guessing how long it takes.

Returns $true when a stable pair was captured, $false on timeout.
#>
# The app names its captures "<base>-frame-<n>", where base is the ROM file name
# without its extension, run through RomInfo.stableBaseName: everything outside
# [A-Za-z0-9._-] collapses to an underscore, so hyphens and dots are preserved.
function Get-CaptureBaseName {
    param([Parameter(Mandatory = $true)][string]$RomFileName)
    $base = [IO.Path]::GetFileNameWithoutExtension($RomFileName)
    return ($base -replace '[^A-Za-z0-9._-]+', '_')
}

function Get-StableScreenshot {
    param(
        [Parameter(Mandatory = $true)][string]$AdbPath,
        [Parameter(Mandatory = $true)][string]$Serial,
        [Parameter(Mandatory = $true)][string]$Destination,
        # Long enough to cover a cold ROM load; each attempt is one screencap.
        [int]$Attempts = 24,
        [int]$DelayMs = 400,
        # Two matching shots proved too few: a Tetris menu transition passed
        # through an intermediate frame that survived two samples 400ms apart and
        # was accepted as settled, which is the one run in four that disagreed
        # with the other three.
        [int]$RequiredRepeats = 3
    )

    $remote = "/sdcard/vb-stable-shot.png"
    $previousHash = ""
    $repeats = 1
    # adb writes progress to stderr, which Windows PowerShell turns into a
    # terminating NativeCommandError under the callers' ErrorActionPreference.
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        for ($i = 0; $i -lt $Attempts; $i++) {
            # Left unredirected on purpose: adb reports transfer progress on
            # stderr, and both swallowing it (2>&1) and suppressing it (2>$null)
            # made captures come back stale or empty here.
            & $AdbPath -s $Serial shell screencap -p $remote | Out-Null
            if (Test-Path $Destination) { Remove-Item $Destination -Force }
            & $AdbPath -s $Serial pull $remote $Destination | Out-Null
            if (-not (Test-Path $Destination)) {
                Start-Sleep -Milliseconds $DelayMs
                continue
            }
            $hash = (Get-FileHash $Destination -Algorithm SHA256).Hash
            if ($hash -eq $previousHash) {
                $repeats++
                if ($repeats -ge $RequiredRepeats) {
                    return $true
                }
            }
            else {
                $repeats = 1
            }
            $previousHash = $hash
            Start-Sleep -Milliseconds $DelayMs
        }
        return $false
    }
    finally {
        $ErrorActionPreference = $previousPreference
    }
}

function Resolve-VoxelBoyDevice {
    param(
        [string]$AdbPath,
        # Explicit serial (e.g. "emulator-5556") wins when supplied.
        [string]$Device = "",
        # AVD name to look for. Spaces and hyphens are normalised to underscores,
        # so "Medium Phone (2)" and "Medium_Phone_2" both work.
        [string]$Avd = ""
    )

    if ($Device) {
        return $Device
    }

    if (-not $Avd) {
        $Avd = if ($env:VOXELBOY_AVD) { $env:VOXELBOY_AVD } else { $VoxelBoyDefaultAvd }
    }
    $wanted = ($Avd -replace '[\s\(\)\-]+', '_').Trim('_').ToLowerInvariant()

    $found = @()
    foreach ($line in (& $AdbPath devices)) {
        if ($line -match '^(emulator-\d+)\s+device') {
            $serial = $Matches[1]
            $name = (& $AdbPath -s $serial emu avd name 2>$null | Select-Object -First 1)
            if ($null -eq $name) { continue }
            $normalised = ($name.ToString().Trim() -replace '[\s\(\)\-]+', '_').Trim('_').ToLowerInvariant()
            $found += "$name ($serial)"
            if ($normalised -eq $wanted) {
                Write-Host "Using AVD '$($name.ToString().Trim())' on $serial"
                return $serial
            }
        }
    }

    if ($found.Count -eq 0) {
        throw "No running emulators found. Start the '$Avd' AVD, or pass -Device <serial>."
    }
    throw ("AVD '$Avd' is not running. Available: " + ($found -join ", ") +
           ". Pass -Avd <name> or -Device <serial>.")
}
