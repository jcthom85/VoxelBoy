# Shared emulator resolution for the VoxelBoy tooling.
#
# Emulator serials (emulator-5554, emulator-5556, ...) are handed out by start
# order, not by AVD, so hardcoding one breaks as soon as emulators are launched
# in a different order or a second project's emulator is running. Resolve by AVD
# name instead.
#
# Dot-source from a script:  . (Join-Path $PSScriptRoot "VoxelBoyDevice.ps1")

$VoxelBoyDefaultAvd = "Medium_Phone_2"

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
