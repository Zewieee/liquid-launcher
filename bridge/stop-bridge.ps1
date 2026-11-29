param([string]$Tv)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $repoRoot 'scripts\env.ps1')

$tc = Resolve-LiquidToolchain -RepoRoot $repoRoot
if (-not $Tv) { $Tv = $env:TV_ADDR }
if (-not $Tv) { throw 'Pass -Tv <host:port> or set TV_ADDR in .env.' }

$bridgeProcess = ((& $tc.Adb -s $Tv shell pidof liquid_spotify_bridge) -join ' ').Trim()
if (-not $bridgeProcess) {
    Write-Output 'Media bridge is already stopped'
    exit 0
}
$pids = @($bridgeProcess -split '\s+' | Where-Object { $_ -match '^\d+$' })
if ($pids.Count -eq 0) { throw "Unexpected bridge process list: $bridgeProcess" }

$killed = $false
foreach ($pidValue in $pids) {
    $bridgeCommand = (& $tc.Adb -s $Tv shell cat "/proc/$pidValue/cmdline" 2>$null) -join ''
    if (-not $bridgeCommand) { continue }
    if ($bridgeCommand -notlike '*liquid_spotify_bridge*') { throw "Process identity differs for PID $pidValue" }
    & $tc.Adb -s $Tv shell kill $pidValue
    if ($LASTEXITCODE -eq 0) { $killed = $true }
}
if (-not $killed -and ((& $tc.Adb -s $Tv shell pidof liquid_spotify_bridge) -join '').Trim()) {
    throw 'Could not stop media bridge'
}
Write-Output 'Media information bridge stopped; playback unchanged'
