param(
    [string]$Tv,
    [switch]$HostOnly,
    [switch]$LiveLyrics
)
$ErrorActionPreference = 'Stop'
$release = Split-Path -Parent $PSScriptRoot
. (Join-Path $release 'scripts\env.ps1')

$tc = Resolve-LiquidToolchain -RepoRoot $release
if (-not $HostOnly) {
    if (-not $Tv) { $Tv = $env:TV_ADDR }
    if (-not $Tv) { throw 'Pass -Tv <host:port>, set TV_ADDR in .env, or pass -HostOnly for pure-JVM tests.' }
}

$classes = Join-Path $PSScriptRoot 'classes'
$dex = Join-Path $PSScriptRoot 'dex'
if (Test-Path -LiteralPath $classes) { Remove-Item -LiteralPath $classes -Recurse -Force }
New-Item -ItemType Directory -Force $classes, $dex | Out-Null

$loader = Join-Path $release 'build\loader.jar'
$stubsJar = Join-Path $release 'build\stubs.jar'
$stubsDir = Join-Path $release 'build\stubs'
if (-not (Test-Path -LiteralPath $loader)) { throw 'Missing build\loader.jar — run build.ps1 -CompileOnly first.' }
if (-not (Test-Path -LiteralPath $stubsJar)) {
    if (-not (Test-Path -LiteralPath $stubsDir)) { throw 'Missing build\stubs — run build.ps1 -CompileOnly first.' }
    & $tc.Jar cf $stubsJar -C $stubsDir .
    if ($LASTEXITCODE -ne 0) { throw 'Stubs jar packaging failed' }
}

$readingLibraries = @(Get-ChildItem (Join-Path $release 'libs') -Filter '*.jar' | ForEach-Object FullName)
$readingClasspath = $readingLibraries -join ';'

$sources = @(Get-ChildItem $PSScriptRoot -Filter '*.java' | Sort-Object Name | ForEach-Object FullName)
& $tc.Javac -encoding UTF-8 -source 8 -target 8 -classpath "$($tc.AndroidJar);$stubsJar;$loader;$readingClasspath" -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw 'Check compilation failed' }

$hostTests = @(Get-ChildItem $PSScriptRoot -Filter '*HostTest.java' | Sort-Object Name | ForEach-Object { "local.launcherfix.$($_.BaseName)" })
$hostCp = "$loader;$stubsJar;$classes;$($tc.AndroidJar);$readingClasspath"
foreach ($hostTest in $hostTests) {
    & $tc.Java -classpath $hostCp $hostTest
    if ($LASTEXITCODE -ne 0) { throw "$hostTest failed" }
}
if ($HostOnly) {
    Write-Output "HOST_TESTS_OK ($($hostTests.Count) suites)"
    exit 0
}

$testJar = Join-Path $PSScriptRoot 'checks.jar'
& $tc.Jar cf $testJar -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'Check jar packaging failed' }

$checkArchive = Join-Path $dex 'checks-bundle.jar'
if (Test-Path -LiteralPath $checkArchive) { Remove-Item -LiteralPath $checkArchive -Force }
& "$($tc.BuildTools)\d8.bat" --release --min-api 26 --lib $tc.AndroidJar --output $checkArchive $testJar $stubsJar $loader @readingLibraries
if ($LASTEXITCODE -ne 0) { throw 'Check dex packaging failed' }

$remoteCheckJar = '/data/local/tmp/liquid-check-bundle.jar'
$remoteNativeLib = '/data/local/tmp/libliquid_blur.so'

& $tc.Adb connect $Tv | Out-Null
$tvAbi = (& $tc.Adb -s $Tv shell getprop ro.product.cpu.abi).Trim()
if (-not $tvAbi) { $tvAbi = 'armeabi-v7a' }
$nativeCandidates = @(
    (Join-Path $release "build\jni-out\$tvAbi\libliquid_blur.so"),
    (Join-Path $release "work\lib\$tvAbi\libliquid_blur.so")
)
$nativeLib = $nativeCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1

try {
    & $tc.Adb -s $Tv push $checkArchive $remoteCheckJar
    if ($LASTEXITCODE -ne 0) { throw 'Check archive push failed' }
    if ($nativeLib) {
        & $tc.Adb -s $Tv push $nativeLib $remoteNativeLib | Out-Null
        & $tc.Adb -s $Tv shell "chmod 755 $remoteNativeLib" | Out-Null
    }

    $checks = @(
        'local.launcherfix.Fix191Check',
        'local.launcherfix.Fix190Check',
        'local.launcherfix.Fix189Check',
        'local.launcherfix.Fix188Check',
        'local.launcherfix.Fix187Check',
        'local.launcherfix.Fix186Check',
        'local.launcherfix.Fix185Check',
        'local.launcherfix.Fix184Check',
        'local.launcherfix.Fix183Check',
        'local.launcherfix.Fix182Check',
        'local.launcherfix.Fix181Check',
        'local.launcherfix.Fix180Check',
        'local.launcherfix.Fix179Check',
        'local.launcherfix.Fix178Check',
        'local.launcherfix.Fix177Check',
        'local.launcherfix.Fix176Check',
        'local.launcherfix.Fix175Check',
        'local.launcherfix.Fix174Check',
        'local.launcherfix.Fix173Check',
        'local.launcherfix.Fix172Check',
        'local.launcherfix.Fix171Check',
        'local.launcherfix.Fix161Check',
        'local.launcherfix.Fix160Check',
        'local.launcherfix.Fix159Check',
        'local.launcherfix.Fix158Check',
        'local.launcherfix.Fix157Check',
        'local.launcherfix.Fix156Check',
        'local.launcherfix.Fix155Check',
        'local.launcherfix.Fix152Check',
        'local.launcherfix.Fix151Check',
        'local.launcherfix.Fix150Check',
        'local.launcherfix.Fix149AuditCheck',
        'local.launcherfix.Fix148MediaDiscoveryCheck',
        'local.launcherfix.Fix147PlayClipCheck',
        'local.launcherfix.Fix146ImproveCheck',
        'local.launcherfix.Fix145OptimizeCheck',
        'local.launcherfix.Fix144AccuracyCheck',
        'local.launcherfix.Fix143VisualizerCheck',
        'local.launcherfix.Fix142Check',
        'local.launcherfix.Fix141Check',
        'local.launcherfix.Fix140LyricsCheck',
        'local.launcherfix.BitChordLyricsCheck',
        'local.launcherfix.GenericMediaCheck',
        'local.launcherfix.DirectMediaCheck',
        'local.launcherfix.GalleryCheck',
        'local.launcherfix.SourceChainCheck',
        'local.launcherfix.ExtraSourcesCheck',
        'local.launcherfix.RecordingCheck',
        'local.launcherfix.AggregateCheck',
        'local.launcherfix.LatencyCheck',
        'local.launcherfix.ProgressStateCheck',
        'local.launcherfix.ProviderFormatCheck',
        'local.launcherfix.CandidateCheck',
        'local.launcherfix.ManualLyricsCheck',
        'local.launcherfix.RomajiCheck',
        'local.launcherfix.KaraokeCheck',
        'local.launcherfix.RubyLayoutCheck',
        'local.launcherfix.PersistenceAndRecentCheck',
        'local.launcherfix.PerfAndPopupCheck'
    )
    if ($LiveLyrics) { $checks += 'local.launcherfix.LiveParallelLyricsCheck' }

    foreach ($check in $checks) {
        $output = & $tc.Adb -s $Tv shell "LD_LIBRARY_PATH=/data/local/tmp CLASSPATH=${remoteCheckJar} app_process -Djava.library.path=/data/local/tmp /system/bin local.launcherfix.CheckRunner $check" 2>&1
        $output | Set-Content -Encoding utf8 (Join-Path $PSScriptRoot (($check.Split('.')[-1]) + '-result.txt'))
        $output
        if ($LASTEXITCODE -ne 0) { throw "$check failed" }
    }
} finally {
    & $tc.Adb -s $Tv shell "rm -f $remoteCheckJar $remoteNativeLib" | Out-Null
}
