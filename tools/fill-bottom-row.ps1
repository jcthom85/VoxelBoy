# Steers falling pieces toward gaps in the bottom row, to reach a line clear
# deterministically. Requires drive-tetris.ps1 to be dot-sourced first.
#
# INCOMPLETE: this does not reliably complete a row, and so has not yet produced
# a line-clear capture. It places each piece by translation only, and S and Z
# pieces cannot lie flat, so every one of them strands an overhang; after a
# handful of pieces no reachable gap remains. Two runs ended that way and a
# third topped the board out.
#
# Finishing it needs placement search over rotations - for each rotation and
# column, score the resulting surface (holes created, bumpiness) and take the
# best. That is a real solver, which is why it is left here as a starting point
# rather than presented as working tooling.

$BLANK = '002f'
$WELL_X0 = 2
$WELL_X1 = 11
$FLOOR_Y = 17

function Get-Board {
    param([string]$Scratch = "captures\phase2\drive")
    $json = Get-DriveFrame $Scratch
    if (-not $json) { return $null }
    $d = Get-Content $json -Raw | ConvertFrom-Json
    $grid = New-Object 'string[,]' 18, 20
    foreach ($t in $d.tiles) { $grid[$t.y, $t.x] = $t.tileKey }
    # The falling piece and the preview are OAM sprites, not background tiles,
    # so the piece cannot be found in the grid at all.
    $sprites = @($d.sprites | Where-Object {
        $_.x -gt -8 -and $_.y -gt -16 -and $_.x -lt 160 -and $_.y -lt 144
    })
    return @{ Grid = $grid; Frame = $d.header.frame; State = $d.activeState; Sprites = $sprites }
}

function Get-FloorGaps {
    param($Board)
    $gaps = @()
    for ($x = $WELL_X0; $x -le $WELL_X1; $x++) {
        if ($Board.Grid[$FLOOR_Y, $x] -eq $BLANK) { $gaps += $x }
    }
    return $gaps
}

# A gap only counts if the column above it is clear. Chasing a gap that sits
# under an overhang piles every piece into one column and tops the board out,
# which is exactly how the first attempt ended.
function Get-ReachableGaps {
    param($Board)
    $reachable = @()
    foreach ($x in (Get-FloorGaps $Board)) {
        $clear = $true
        for ($y = 0; $y -lt $FLOOR_Y; $y++) {
            if ($Board.Grid[$y, $x] -ne $BLANK) { $clear = $false; break }
        }
        if ($clear) { $reachable += $x }
    }
    return $reachable
}

# Height of the highest filled cell per column, for keeping the stack flat.
function Get-ColumnTop {
    param($Board, [int]$X)
    for ($y = 0; $y -le $FLOOR_Y; $y++) {
        if ($Board.Grid[$y, $X] -ne $BLANK) { return $y }
    }
    return ($FLOOR_Y + 1)
}

# The falling piece is the sprite cluster inside the well; the preview sits in
# the HUD to the right of it, so anything at or past the well edge is excluded.
function Get-PieceColumns {
    param($Board)
    $cols = @()
    foreach ($s in $Board.Sprites) {
        $col = [Math]::Floor($s.x / 8)
        if ($col -ge $WELL_X0 -and $col -le $WELL_X1 -and $cols -notcontains $col) {
            $cols += $col
        }
    }
    return ($cols | Sort-Object)
}

function Move-PieceTo {
    param([int]$FromX, [int]$ToX)
    $delta = $ToX - $FromX
    if ($delta -eq 0) { return }
    $button = if ($delta -lt 0) { 'Left' } else { 'Right' }
    for ($i = 0; $i -lt [Math]::Abs($delta); $i++) { Tap $button 3 4 }
}

function Invoke-FillBottomRow {
    param([int]$MaxPieces = 24)
    for ($piece = 0; $piece -lt $MaxPieces; $piece++) {
        $board = Get-Board
        if (-not $board) { Write-Host "no board"; return $false }
        $gaps = Get-FloorGaps $board
        if ($gaps.Count -eq 0) { Write-Host "floor row is full"; return $true }
        $cols = Get-PieceColumns $board
        if ($cols.Count -eq 0) { Step 12; continue }
        # Prefer a reachable gap; among those take the lowest stack so the
        # board stays flat instead of growing a tower.
        $reachable = Get-ReachableGaps $board
        if ($reachable.Count -eq 0) {
            Write-Host "no reachable gap left (overhang); stopping"
            return $false
        }
        $target = ($reachable | Sort-Object { Get-ColumnTop $board $_ } -Descending | Select-Object -First 1)
        Write-Host ("piece $piece at cols {0} -> target {1} (gaps {2}, reachable {3})" -f `
            ($cols -join ','), $target, $gaps.Count, $reachable.Count)
        Move-PieceTo ([int]($cols | Measure-Object -Minimum).Minimum) $target
        # Soft-drop far enough to reach the floor from the spawn row, then allow
        # for lock delay and the next spawn. Capturing before the piece locks
        # made earlier runs re-target a column that was already taken.
        Press Down 70
        Step 24
    }
    return $false
}
