# Proposes a match rule that identifies one captured screen against the others.
#
# Authoring a state means finding tiles that are present on this screen and on
# no other, which was done by printing tile grids and reading them by eye. That
# is the actual cost of adding a game, and it is mechanical: a tile position
# whose key differs from every other captured screen is exactly an anchor.
#
# Anchors are ranked by how far they sit from any tile that differs between
# repeat captures of the same screen, because blinking cursors and animated
# logos make otherwise-perfect anchors flap between runs.
#
# The proposed rule is verified before it is printed: it must match the target
# capture and none of the others. A rule that fails verification is reported
# rather than emitted.
#
# It proposes; it does not decide. The tool cannot tell a difference that
# characterises the state from one that merely happens to be true of this
# capture, so on screens whose content varies - a playfield mid-game - it tends
# to anchor on whichever cells were empty at capture time, and a hand-written
# rule against stable furniture like HUD labels will be better. Pass several
# captures of the same state via -TargetRepeats to have the varying cells
# excluded. On text and menu screens, where the distinguishing tiles are the
# lettering itself, its proposals are what a human would pick anyway.
#
#   .\tools\propose-state-anchors.ps1 -Target captures\regression\dm1-pause.json `
#       -Others captures\regression\dm1-*.json
#
#   # with repeats of the target, so animated tiles are avoided:
#   .\tools\propose-state-anchors.ps1 -Target captures\regression\h1-continue-menu.json `
#       -Others captures\regression\dm1-*.json `
#       -TargetRepeats captures\regression\h2-continue-menu.json,captures\regression\h3-continue-menu.json

param(
    [Parameter(Mandatory = $true)][string]$Target,
    [Parameter(Mandatory = $true)][string[]]$Others,
    [string[]]$TargetRepeats = @(),
    [int]$AnchorCount = 4
)

$ErrorActionPreference = "Stop"

function Read-Grid {
    param([string]$Path)
    $j = Get-Content $Path -Raw | ConvertFrom-Json
    $grid = @{}
    foreach ($t in $j.tiles) { $grid["$($t.x),$($t.y)"] = $t.tileKey }
    return $grid
}

$targetPath = (Resolve-Path $Target).Path
$targetGrid = Read-Grid $targetPath

# Everything that is not the target itself counts as a screen to be told apart.
$otherPaths = @()
foreach ($pattern in $Others) {
    foreach ($f in (Get-ChildItem $pattern -File -ErrorAction SilentlyContinue)) {
        if ($f.FullName -ne $targetPath -and $f.Name -notmatch '-profile\.json$') {
            $otherPaths += $f.FullName
        }
    }
}
if ($otherPaths.Count -eq 0) { throw "No other captures to distinguish against." }
$otherGrids = @($otherPaths | ForEach-Object { Read-Grid $_ })

# A capture of the same screen under a different file name is indistinguishable
# from the target by construction, and silently guarantees an empty result.
for ($i = 0; $i -lt $otherPaths.Count; $i++) {
    $identical = $true
    foreach ($cell in $targetGrid.Keys) {
        if ($otherGrids[$i][$cell] -ne $targetGrid[$cell]) { $identical = $false; break }
    }
    if ($identical) {
        Write-Host ("WARNING: {0} is the same screen as the target; it belongs in -TargetRepeats, not -Others." -f
            (Split-Path $otherPaths[$i] -Leaf)) -ForegroundColor Yellow
    }
}

# Positions that move between repeat captures of the same screen are animated,
# and anchoring on them produces a state that matches only sometimes.
$unstable = @{}
foreach ($repeat in $TargetRepeats) {
    $g = Read-Grid (Resolve-Path $repeat).Path
    foreach ($cell in $targetGrid.Keys) {
        if ($g[$cell] -ne $targetGrid[$cell]) { $unstable[$cell] = $true }
    }
}

$candidates = @()
foreach ($cell in $targetGrid.Keys) {
    if ($unstable.ContainsKey($cell)) { continue }
    $key = $targetGrid[$cell]
    $distinguishes = $true
    foreach ($g in $otherGrids) {
        if ($g[$cell] -eq $key) { $distinguishes = $false; break }
    }
    if (-not $distinguishes) { continue }
    $parts = $cell.Split(',')
    $candidates += [pscustomobject]@{
        X = [int]$parts[0]; Y = [int]$parts[1]; Key = $key
        # Prefer cells away from the screen edge, which tend to be frame
        # furniture shared with other screens rather than content.
        Score = [Math]::Min([Math]::Min([int]$parts[0], 19 - [int]$parts[0]),
                            [Math]::Min([int]$parts[1], 17 - [int]$parts[1]))
    }
}

Write-Host ""
Write-Host "target : $(Split-Path $targetPath -Leaf)" -ForegroundColor Cyan
Write-Host "against: $($otherPaths.Count) other captures"
if ($TargetRepeats.Count -gt 0) {
    Write-Host "unstable cells excluded: $($unstable.Count)"
}
Write-Host "distinguishing cells found: $($candidates.Count)"

if ($candidates.Count -eq 0) {
    Write-Host ""
    Write-Host "No single tile tells this screen apart. It needs a count rule or a" -ForegroundColor Yellow
    Write-Host "combination the other screens cannot satisfy together." -ForegroundColor Yellow
    exit 2
}

$chosen = @($candidates | Sort-Object Score -Descending | Select-Object -First $AnchorCount)

# Verify before printing: the conjunction must hold on the target and fail on
# every other screen. An unverified proposal is worse than none.
$matchesTarget = $true
foreach ($a in $chosen) { if ($targetGrid["$($a.X),$($a.Y)"] -ne $a.Key) { $matchesTarget = $false } }
$falsePositives = 0
foreach ($g in $otherGrids) {
    $all = $true
    foreach ($a in $chosen) { if ($g["$($a.X),$($a.Y)"] -ne $a.Key) { $all = $false; break } }
    if ($all) { $falsePositives++ }
}

Write-Host ""
if (-not $matchesTarget -or $falsePositives -gt 0) {
    Write-Host "PROPOSAL FAILED VERIFICATION (matchesTarget=$matchesTarget, falsePositives=$falsePositives)" -ForegroundColor Red
    exit 3
}
Write-Host "verified: matches the target, and none of the $($otherPaths.Count) others" -ForegroundColor Green
Write-Host ""

$lines = @()
foreach ($a in $chosen) {
    $lines += '        { "tileAt": { "x": ' + $a.X + ', "y": ' + $a.Y + ', "key": "' + $a.Key + '" } }'
}
Write-Host '"match": {'
Write-Host '  "all": ['
Write-Host (($lines) -join ",`n")
Write-Host '  ]'
Write-Host '}'
