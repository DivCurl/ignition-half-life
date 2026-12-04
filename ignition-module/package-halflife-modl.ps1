# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# package-halflife-modl.ps1
# Packages the Half-Life Perspective Ignition module into deployable .modl files.
#
# Run from PowerShell (ExecutionPolicy Bypass if needed):
#   powershell -ExecutionPolicy Bypass -File ignition-module\package-halflife-modl.ps1 [-Target 8.3|2027|all] [-Demo] [-All] [-NoSign]
#
# Staging is done in %TEMP% to avoid file-lock conflicts with open editors.
# Output: ignition-module\build\halflife-perspective-vX.Y.Z.modl
#         ignition-module\build\halflife-perspective-vX.Y.Z-signed.modl  (if a signing keystore exists)
#
# Signing: if signing\halflife-signing.p12 (or $env:HALFLIFE_SIGNING_KEYSTORE) exists, the module is also
# signed via signing\sign-modl.ps1. Create a keystore once with signing\new-signing-cert.ps1.
# Pass -NoSign to skip signing. When one run makes several modules, the password is asked for
# once (or read from $env:HALFLIFE_SIGNING_PASSWORD, or the keystore's .password file) and signs
# them all.
#
# Target Ignition line (-Target):
#   8.3   (default) requires Ignition 8.3.0+, as declared in module.xml
#   2027  declares Ignition 2027.2.0+ (2027.x gateways refuse 8.3-declared modules). Same compiled
#         code as the 8.3 build (compiled against the 8.3 SDK); passes the smoke test on
#         2027.2.0-beta2 (scripts/test-ignition-versions). Not compiled against the 2027 SDK.
#         Output: halflife-perspective-vX.Y.Z-ign2027.modl (and -ign2027-signed.modl)
#   all   both of the above
#
# -Demo: the showcase modules instead, for the chosen target(s):
#        halflife-perspective-vX.Y.Z-showcase.modl (-ign2027-showcase.modl for 2027), named
#        "Ignition Half-Life Showcase" with the release's module id (installing one replaces the
#        other). Kept locally; showcase modules are not released.
# -All:  everything this port makes: both targets, release and demo.
#
# Release modules come from gateway\target\gateway.jar (mvn clean package), demo modules from
# gateway\target-demo\gateway.jar (mvn -Pdemo clean package). Each jar is checked first: its browser
# client and match server must be exactly the client and server builds, and a release jar must hold
# none of the demo's code (scripts\lib\check-jar-demo.py), a demo jar all of it.

param(
    [switch]$NoSign,
    [ValidateSet('8.3', '2027', 'all')][string]$Target = '8.3',
    [switch]$Demo,
    [switch]$All
)

# Declared minimum Ignition version for the 2027.x build.
$Ign2027MinVersion = '2027.2.0'

# The demo build (gateway\src\demo, Maven profile "demo"): see docs\building.md
$HasDemo = $true

$scriptDir = $PSScriptRoot                              # <repo>/ignition-module/
$src       = Split-Path $scriptDir -Parent              # <repo>/
$out       = Join-Path $scriptDir 'build'               # <repo>/ignition-module/build/
$stage     = Join-Path $env:TEMP 'halflife-modl-stage'      # %TEMP%/halflife-modl-stage/

# --- What to build: a list of (target, demo) pairs ---
if ($All -and ($PSBoundParameters.ContainsKey('Target') -or $Demo)) {
    Write-Host -ForegroundColor Red "ERROR: -All already means every target, release and demo; leave out -Target and -Demo."
    exit 1
}
if ($Demo -and -not $HasDemo) {
    Write-Host -ForegroundColor Red "ERROR: no demo build in this port yet (-Demo). Leave it out to build the release modules."
    exit 1
}
if ($All -or $Target -eq 'all') { $targets = @('8.3', '2027') } else { $targets = @($Target) }
$builds = @()
foreach ($t in $targets) {
    if ($All) {
        $builds += [pscustomobject]@{ Target = $t; Demo = $false }
        if ($HasDemo) { $builds += [pscustomobject]@{ Target = $t; Demo = $true } }
    } else {
        $builds += [pscustomobject]@{ Target = $t; Demo = [bool]$Demo }
    }
}
if ($All -and -not $HasDemo) { Write-Host "-All: no demo build in this port yet, so the release modules for both targets." }

# Read version from module.xml (used for .modl filename and display)
[xml]$xml = Get-Content (Join-Path $scriptDir 'module.xml')
$ver = $xml.modules.module.version

# A build's inputs: module.xml, gateway.jar (with the browser client inside) and any further jars
# module.xml lists, which the gateway build copies to its lib\ as <groupId>.<artifactId>.jar. The
# release's come from gateway\target\, the demo's from gateway\target-demo\.
function Get-Inputs([bool]$Demo) {
    $jarDir = if ($Demo) { Join-Path $scriptDir 'gateway\target-demo' } else { Join-Path $scriptDir 'gateway\target' }
    $in = [ordered]@{ 'module.xml' = Join-Path $scriptDir 'module.xml' }
    foreach ($jar in $xml.modules.module.jar) {
        $name = $jar.'#text'
        if ($name -eq 'gateway.jar') { $in[$name] = Join-Path $jarDir 'gateway.jar' }
        else                         { $in[$name] = Join-Path $jarDir "lib\$name" }
    }
    return $in
}

# Verify every input before touching anything (a missing or wrong jar must not leave half the set built)
foreach ($kind in @($builds | ForEach-Object { $_.Demo } | Sort-Object -Unique)) {
    $inputs = Get-Inputs $kind
    $missing = @($inputs.Values | Where-Object { -not (Test-Path $_) })
    if ($missing) {
        $how = if ($kind) { 'mvn -Pdemo clean package' } else { 'mvn clean package' }
        Write-Host -ForegroundColor Red "ERROR: Missing build output(s) - build the module first ($how in ignition-module\; see docs\building.md):"
        $missing | ForEach-Object { Write-Host -ForegroundColor Red "  $_" }
        exit 1
    }
    # The jar's browser client and multiplayer server must be exactly the client and server builds (a
    # jar built without "clean" can keep a file a build no longer makes; one built before the server
    # has no server)
    $check = Join-Path $scriptDir '..\scripts\lib\check-jar-client.py'
    & python -I $check $inputs['gateway.jar'] (Join-Path $scriptDir '..\client\build\web') (Join-Path $scriptDir '..\server\build') (Join-Path $scriptDir '..\build\gamecode')
    if ($LASTEXITCODE -ne 0) { exit 1 }
    # A release jar holds none of the demo build's code, a demo jar all of it
    & python -I (Join-Path $scriptDir '..\scripts\lib\check-jar-demo.py') $inputs['gateway.jar'] $(if ($kind) { 'demo' } else { 'release' })
    if ($LASTEXITCODE -ne 0) { exit 1 }
}

# Signing: decided once for the whole run
$keystore = if ($env:HALFLIFE_SIGNING_KEYSTORE) { $env:HALFLIFE_SIGNING_KEYSTORE } else { Join-Path $scriptDir 'signing\halflife-signing.p12' }
$sign = (-not $NoSign) -and (Test-Path $keystore)

# Packages one module; returns the files it wrote
function Build-Module([string]$Target, [bool]$Demo) {
    if ($Target -eq '2027') { $minIgn = $Ign2027MinVersion; $suffix = '-ign2027' }
    else                    { $minIgn = $xml.modules.module.requiredIgnitionVersion; $suffix = '' }
    if ($Demo) { $suffix += '-showcase' }
    $inputs = Get-Inputs $Demo

    Write-Host ""
    Write-Host "============================================================"
    Write-Host "  Half-Life Perspective Module Packager  v$ver"
    Write-Host "============================================================"
    Write-Host "  Target:  Ignition $Target (requires $minIgn+)$(if ($Demo) { ', demo build' })"
    Write-Host "  Source:  $src"
    Write-Host "  Stage:   $stage"
    Write-Host "  Output:  $out"
    Write-Host "============================================================"
    if ($Target -eq '2027') {
        Write-Host -ForegroundColor Yellow "  2027.x build: the 8.3 build's code with the declared version changed;"
        Write-Host -ForegroundColor Yellow "  smoke-tested on 2027.2.0-beta2, not compiled against the 2027 SDK."
    }
    Write-Host ""

    # Clean and create staging dir
    if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
    New-Item -ItemType Directory -Path $stage | Out-Null

    # Ensure output dir exists
    if (-not (Test-Path $out)) { New-Item -ItemType Directory -Path $out | Out-Null }

    # Copy module files into staging dir
    foreach ($name in $inputs.Keys) { Copy-Item $inputs[$name] (Join-Path $stage $name) -ErrorAction Stop }

    # Target line (and the demo's name): set in the STAGED module.xml only
    $stagedXml = Join-Path $stage 'module.xml'
    $text = [IO.File]::ReadAllText($stagedXml)
    $text = $text -replace '<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>', "<requiredIgnitionVersion>$minIgn</requiredIgnitionVersion>"
    if ($Demo) { $text = $text -replace '<name>[^<]*</name>', '<name>Ignition Half-Life Showcase</name>' }
    [IO.File]::WriteAllText($stagedXml, $text, [Text.UTF8Encoding]::new($false))

    Write-Host "Staged files:"
    Get-ChildItem $stage | Format-Table Name, Length | Out-Host

    # Zip staged files and copy as .modl
    $zip  = Join-Path $env:TEMP "halflife-perspective-v$ver$suffix.zip"
    $modl = Join-Path $out      "halflife-perspective-v$ver$suffix.modl"

    if (Test-Path $zip)  { Remove-Item $zip  -Force }
    if (Test-Path $modl) { Remove-Item $modl -Force }
    $signedModl = $modl -replace '\.modl$', '-signed.modl'   # never leave a stale signed build behind
    if (Test-Path $signedModl) { Remove-Item $signedModl -Force }

    Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $zip -Force
    Copy-Item $zip $modl

    Write-Host ""
    Write-Host "Done! Modl file:"
    Get-Item $modl | Format-Table Name, Length | Out-Host

    # Sign (optional)
    if ($NoSign) {
        Write-Host "Skipping signing (-NoSign)."
    } elseif ($sign) {
        & (Join-Path $scriptDir 'signing\sign-modl.ps1') -ModlIn $modl | Out-Host
        if ($LASTEXITCODE -ne 0) { Write-Host -ForegroundColor Red "Signing failed; the unsigned module above is still available."; exit 1 }
        return @($modl, $signedModl)
    } else {
        Write-Host "Module is UNSIGNED (no keystore at $keystore)."
        Write-Host "To produce a signed module, run once:  signing\new-signing-cert.ps1"
    }
    return @($modl)
}

# Several modules: ask for the password once, for every module's signing (kept in this process's
# environment for the run only), unless sign-modl.ps1 finds it in the keystore's .password file
$pwVar = 'HALFLIFE_SIGNING_PASSWORD'
$hadPw = [bool][Environment]::GetEnvironmentVariable($pwVar)
$pwFile = [IO.Path]::ChangeExtension($keystore, '.password')
if ($sign -and $builds.Count -gt 1 -and -not $hadPw -and -not (Test-Path $pwFile)) {
    $pw = [Net.NetworkCredential]::new('', (Read-Host "Password for $(Split-Path $keystore -Leaf)" -AsSecureString)).Password
    [Environment]::SetEnvironmentVariable($pwVar, $pw)
}

$built = @()
try {
    foreach ($b in $builds) { $built += Build-Module $b.Target $b.Demo }
} finally {
    if (-not $hadPw) { [Environment]::SetEnvironmentVariable($pwVar, $null) }
}

Write-Host ""
Write-Host "============================================================"
Write-Host "  Built $($builds.Count) module(s) in $out"
Write-Host "============================================================"
foreach ($f in $built) { Write-Host ("  {0,-58} {1,12:N0} bytes" -f (Split-Path $f -Leaf), (Get-Item $f).Length) }
