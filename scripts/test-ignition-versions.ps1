# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# test-ignition-versions.ps1
# Install the module on one or more Ignition versions in Docker and smoke-test each one: health,
# the start page's admin state, then a new game started in headless Chrome (the client, the game
# data packs from the gateway, c0a0 drawn), and a multiplayer match on crossfire joined from the
# browser. Prints a summary table for the README's compatibility section. Windows PowerShell 5.1 or
# PowerShell 7; same behavior as test-ignition-versions.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\test-ignition-versions.ps1 <version>... [options]
#
#   e.g.  scripts\test-ignition-versions.ps1 8.3.0 8.3.1 2027.2.0-beta2
#
# Options:
#   -Port PORT      host port for the test gateways (default 18100)
#   -Seconds N      how long to give each game to start (default 30)
#   -Keep           keep each gateway running afterwards (default: delete it)
#   -Signed         test the newest -signed.modl (-ign2027-signed.modl for 2027.x)
#   -Chrome PATH    Google Chrome (default: its usual place)
#   -CdpPort PORT   Chrome's DevTools port (default: a free one Chrome chooses)
#
# Each version runs in its own container, halflife-test-<version>, one after another; an existing
# container of that name is deleted. Images not yet on this machine are downloaded (about 1.5 GB
# each). The game data comes from assets\halflife-data (scripts\import-game-data.ps1). Needs Java 17
# or later on the PATH and Google Chrome (spike\browser-client\tools\HlCheck.java).

param(
    [Parameter(Mandatory = $true, Position = 0, ValueFromRemainingArguments = $true)][string[]]$Versions,
    [int]$Port = 18100,
    [int]$Seconds = 30,
    [switch]$Keep,
    [switch]$Signed,
    [string]$Chrome = 'C:\Program Files\Google\Chrome\Application\chrome.exe',
    [int]$CdpPort = 0
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')

Assert-Docker
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { Stop-WithError 'java not found on the PATH (needed for the smoke test)' }
if (-not (Test-Path -LiteralPath $Chrome)) { Stop-WithError "Google Chrome not found at $Chrome (use -Chrome)" }
$root = Split-Path $PSScriptRoot -Parent
$hlCheck = Join-Path $root 'spike\browser-client\tools\HlCheck.java'
$setup = Join-Path $PSScriptRoot 'setup-ignition-container.ps1'

# The module for a version: the 2027.x build for 2027.x gateways (which refuse 8.3-declared modules)
function Get-ModlFor([string]$Version) {
    if ($Version -like '2027*') {
        $pattern = if ($Signed) { 'halflife-perspective-v*-ign2027-signed.modl' } else { 'halflife-perspective-v*-ign2027.modl' }
        $f = Get-ChildItem -Path (Join-Path $root 'ignition-module\build') -Filter $pattern -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $f) { Stop-WithError "no -ign2027 module for $Version (ignition-module\package-halflife-modl.ps1 -Target 2027)" }
        return $f.FullName
    }
    return Find-Modl '' $Signed.IsPresent
}

$rows = @()
$failed = 0
foreach ($v in $Versions) {
    $name = 'halflife-test-' + ($v -replace '[^A-Za-z0-9]', '-')
    $modlFile = Get-ModlFor $v
    Write-Host ''
    Write-Host "=== Ignition $v ($name, port $Port, $(Split-Path $modlFile -Leaf)) ==="
    $ErrorActionPreference = 'Continue'
    $busy = @(& docker ps --filter "publish=$Port" --format '{{.Names}}' 2>$null | Where-Object { $_ -and $_ -ne $name })
    $ErrorActionPreference = 'Stop'
    if ($busy.Count -gt 0) { Stop-WithError "port $Port is in use by container '$($busy[0])' (docker rm -f $($busy[0]), or use -Port)" }
    $t0 = Get-Date
    & $setup $name -Image $v -Port $Port -Modl $modlFile -Signed:$Signed -Yes
    if ($LASTEXITCODE -ne 0) {
        $rows += "| Ignition $v | Fail | Module did not start (docker logs $name) |"
        $failed++
        if (-not $Keep) { Invoke-DockerQuiet rm -f $name | Out-Null }
        continue
    }

    $ErrorActionPreference = 'Continue'
    $jreLine = & docker exec $name sh -c "$script:Ign/lib/runtime/jre-nix/bin/java -version 2>&1" | Select-Object -First 1
    $jre = if ("$jreLine" -match 'version "([^"]+)"') { $Matches[1] } else { '?' }
    $runs = Join-Path $root "spike\browser-client\runs\versions-$v"
    if ($CdpPort) { $env:HL_CDP_PORT = "$CdpPort" } else { Remove-Item Env:HL_CDP_PORT -ErrorAction SilentlyContinue }
    $out = & java $hlCheck $Chrome "http://127.0.0.1:$Port/system/halflife/" $runs `
        "eval:fetch('/system/halflife/health').then(r=>r.text())" `
        "eval:fetch('/system/halflife/admin/state').then(r=>r.text())" `
        "go:/system/halflife/play?map=c0a0&skill=2" "wait:$Seconds" `
        "eval:JSON.stringify({map:hl.map,first:hl.firstFrameMs,fps:Math.round(hl.fps||0),mb:Math.round(hl.dataBytes/1e6)})" `
        'shot:c0a0' 'go:/system/halflife/' 'wait:1' `
        'eval:(async()=>{localStorage.setItem("hl.matchName","Tester");for(let i=0;i<60;i++){const r=await fetch("/system/halflife/mp/create",{method:"POST",body:new URLSearchParams({map:"crossfire",timeLimit:"2"})});const j=await r.json();if(j.id){localStorage.setItem("mt",j.id);return "match "+j.id}await new Promise(s=>setTimeout(s,1000))}return "no match"})()' `
        'eval:location.href="/system/halflife/play?match="+localStorage.getItem("mt")+"&named=1","joining"' "wait:$Seconds" `
        'eval:JSON.stringify({joined:hl.map,cs:Module._Host_EmscriptenClientState?Module._Host_EmscriptenClientState():-1,down:match.down,joinMs:Math.round(match.joinMs)})' 'shot:crossfire' 2>&1 | ForEach-Object { "$_" }
    $errLines = @(& docker logs $name 2>&1 | ForEach-Object { "$_" } |
        Where-Object { $_ -match 'HalfLife|Half-Life|H\.(Module|Servlet|Access|Packs)' -and $_ -match '\| E \[|Exception' })
    $errors = $errLines.Count
    $ErrorActionPreference = 'Stop'

    $out | Where-Object { $_ -match 'eval|TIMEOUT' } | ForEach-Object { Write-Host $_ }
    Write-Host "  module errors in the gateway log: $errors"
    $errLines | Select-Object -First 5 | ForEach-Object { Write-Host ("    " + $(if ($_.Length -gt 300) { $_.Substring(0, 300) } else { $_ })) }
    $line = $out | Where-Object { $_ -match 'eval JSON\.stringify\(\{map' } | Select-Object -Last 1
    $result = if ($line) { ($line -replace '^.* = ', '') | ConvertFrom-Json } else { $null }
    $mline = $out | Where-Object { $_ -match 'eval JSON\.stringify\(\{joined' } | Select-Object -Last 1
    $mresult = if ($mline) { ($mline -replace '^.* = ', '') | ConvertFrom-Json } else { $null }
    $gw = "Ignition $v gateway (Docker, Linux, Java $jre)"
    if ($result -and $result.map -eq 'c0a0' -and $mresult -and $mresult.joined -eq 'crossfire' -and $mresult.cs -eq 2 -and $mresult.down -gt 0 -and $errors -eq 0) {
        $rows += "| $gw | Tested | Smoke test passed: c0a0 drawn in Chrome after $([math]::Floor($result.first / 1000)) s, $($result.fps) fps (SwiftShader), $($result.mb) MB of game data; a crossfire match on the gateway joined in $([math]::Floor($mresult.joinMs / 1000)) s |"
    } else {
        $rows += "| $gw | Fail | See the output above; $errors module errors logged |"
        $failed++
    }
    Write-Host ("  took {0:N0}s" -f ((Get-Date) - $t0).TotalSeconds)
    if ($Keep) {
        Write-Host "  kept: http://127.0.0.1:$Port/system/halflife (docker rm -f $name to remove)"
        $Port++
    } else {
        Invoke-DockerQuiet rm -f $name | Out-Null
    }
}

Write-Host ''
Write-Host '| Gateway | Status | Notes |'
Write-Host '|---|---|---|'
$rows | ForEach-Object { Write-Host $_ }
if ($failed -gt 0) {
    Write-Host ''
    Write-Host -ForegroundColor Red "$failed version(s) failed."
    exit 1
}
