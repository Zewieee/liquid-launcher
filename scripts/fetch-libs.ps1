$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$libsDir = Join-Path $root 'libs'
$checksumPath = Join-Path $libsDir 'checksums.json'
if (-not (Test-Path -LiteralPath $checksumPath)) {
    throw "Missing checksums file: $checksumPath"
}

$checksums = Get-Content -LiteralPath $checksumPath -Raw | ConvertFrom-Json
$bases = @(
    'https://repo1.maven.org/maven2/',
    'https://maven-central.storage-download.googleapis.com/maven2/'
)
$paths = @{
    'kuromoji-core-0.9.0.jar'   = 'com/atilika/kuromoji/kuromoji-core/0.9.0/kuromoji-core-0.9.0.jar'
    'kuromoji-ipadic-0.9.0.jar' = 'com/atilika/kuromoji/kuromoji-ipadic/0.9.0/kuromoji-ipadic-0.9.0.jar'
    'snakeyaml-2.7.jar'         = 'org/yaml/snakeyaml/2.7/snakeyaml-2.7.jar'
}

foreach ($name in $paths.Keys) {
    $expected = $checksums.$name
    if (-not $expected) { throw "No pinned SHA-256 found for $name" }
    $dest = Join-Path $libsDir $name
    if (-not (Test-Path -LiteralPath $dest)) {
        $downloaded = $false
        $lastErr = $null
        foreach ($base in $bases) {
            try {
                Write-Output "Downloading $name from $base ..."
                Invoke-WebRequest -UseBasicParsing -Uri ($base + $paths[$name]) -OutFile $dest
                $downloaded = $true
                break
            } catch {
                $lastErr = $_
                Write-Warning "Mirror $base failed for ${name}: $($_.Exception.Message)"
                Remove-Item -LiteralPath $dest -Force -ErrorAction SilentlyContinue
            }
        }
        if (-not $downloaded) { throw "Failed to download ${name}: $lastErr" }
    }
    $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath $dest).Hash.ToLowerInvariant()
    if ($actual -ne $expected.ToLowerInvariant()) {
        Remove-Item -LiteralPath $dest -Force -ErrorAction SilentlyContinue
        throw "SHA-256 mismatch for ${name}: expected $expected, got $actual"
    }
    Write-Output "Verified $name ($actual)"
}
Write-Output 'ALL_PINNED_LIBS_READY'
