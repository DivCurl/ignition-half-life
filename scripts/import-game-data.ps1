# import-game-data.ps1
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Copy Half-Life game data from an install into the standard layout the module reads.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as import-game-data.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 <your Half-Life folder> [destination]
#
# <your Half-Life folder> holds valve\ (e.g. Steam's steamapps\common\Half-Life). The destination
# (default assets\halflife-data, gitignored) gets what belongs in a gateway's user-lib\halflife\:
#
#   valve\      the game's data: maps, models, sounds, sprites, WADs, media (music), configs
#   valve_hd\   the High Definition models, when the install has them (a default Steam install
#               does): the Player bar's Models: HD. Without it, players get the original models
#
# Names are lower-cased (the gateway may run on Linux, where names are case-sensitive). Left out:
# the game's own Windows, Linux and macOS libraries and programs (the browser runs its own
# builds) and overviews\ (multiplayer overview images). The 25th anniversary release
# (valve\steam.inf PatchVersion 1.1.2.2) is the one tested.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Source,
    [Parameter(Position = 1)][string]$Destination
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Source -PathType Container)) {
    Write-Host -ForegroundColor Red "ERROR: not a folder: $Source"
    exit 1
}
$Source = (Resolve-Path -LiteralPath $Source).Path
if (-not $Destination) { $Destination = Join-Path (Split-Path $PSScriptRoot -Parent) 'assets\halflife-data' }

$valve = Get-ChildItem -LiteralPath $Source -Directory | Where-Object { $_.Name.ToLowerInvariant() -eq 'valve' } | Select-Object -First 1
if (-not $valve) { Write-Host -ForegroundColor Red "ERROR: no valve folder under $Source"; exit 1 }
if (-not (Test-Path -LiteralPath (Join-Path $valve.FullName 'liblist.gam'))) {
    Write-Host -ForegroundColor Red "ERROR: $($valve.FullName) has no liblist.gam (not Half-Life's game folder?)"
    exit 1
}

$dest = Join-Path $Destination 'valve'
if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Recurse -Force }
$destHd = Join-Path $Destination 'valve_hd'
if (Test-Path -LiteralPath $destHd) { Remove-Item -LiteralPath $destHd -Recurse -Force }
New-Item -ItemType Directory -Force -Path $dest | Out-Null
$skipExt = @('.dll', '.so', '.dylib', '.exe', '.icns')
$n = 0
foreach ($f in Get-ChildItem -LiteralPath $valve.FullName -Recurse -File) {
    $rel = $f.FullName.Substring($valve.FullName.Length + 1).ToLowerInvariant()
    if ($rel -like 'overviews\*' -or $skipExt -contains $f.Extension.ToLowerInvariant()) { continue }
    $target = Join-Path $dest $rel
    New-Item -ItemType Directory -Force -Path (Split-Path $target -Parent) | Out-Null
    Copy-Item -LiteralPath $f.FullName -Destination $target -Force
    $n++
}

$maps = @(Get-ChildItem -LiteralPath (Join-Path $dest 'maps') -Filter '*.bsp' -File -ErrorAction SilentlyContinue).Count
$size = [math]::Round(((Get-ChildItem -LiteralPath $dest -Recurse -File | Measure-Object Length -Sum).Sum) / 1MB)
$ver = ''
$inf = Join-Path $dest 'steam.inf'
if (Test-Path -LiteralPath $inf) { $m = Select-String -LiteralPath $inf -Pattern '^PatchVersion=(.*)$'; if ($m) { $ver = ", version $($m.Matches[0].Groups[1].Value.Trim())" } }
Write-Host "valve: $n files, $maps maps, $size MB$ver -> $Destination"
if (-not (Test-Path -LiteralPath (Join-Path $dest 'halflife.wad'))) { Write-Host -ForegroundColor Yellow 'WARNING: no halflife.wad (incomplete install?)' }

# The High Definition pack (Gearbox's, from Blue Shift), beside valve\, lower-cased the same way
$hd = Get-ChildItem -LiteralPath $Source -Directory | Where-Object { $_.Name.ToLowerInvariant() -eq 'valve_hd' } | Select-Object -First 1
if ($hd) {
    New-Item -ItemType Directory -Force -Path $destHd | Out-Null
    $h = 0
    foreach ($f in Get-ChildItem -LiteralPath $hd.FullName -Recurse -File) {
        $target = Join-Path $destHd $f.FullName.Substring($hd.FullName.Length + 1).ToLowerInvariant()
        New-Item -ItemType Directory -Force -Path (Split-Path $target -Parent) | Out-Null
        Copy-Item -LiteralPath $f.FullName -Destination $target -Force
        $h++
    }
    $hdSize = [math]::Round(((Get-ChildItem -LiteralPath $destHd -Recurse -File | Measure-Object Length -Sum).Sum) / 1MB)
    Write-Host "valve_hd: $h files, $hdSize MB (HD models)"
} else {
    Write-Host "valve_hd: not in this install (the HD models are optional; players get the original ones)"
}
