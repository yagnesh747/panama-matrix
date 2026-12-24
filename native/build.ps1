$ErrorActionPreference = "Stop"

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$buildDir = Join-Path $scriptDir "build"
New-Item -ItemType Directory -Force -Path $buildDir | Out-Null

$src = Join-Path $scriptDir "panama_matrix.c"
$outDll = Join-Path $buildDir "panama_matrix.dll"

$gcc = Get-Command gcc -ErrorAction SilentlyContinue
$clang = Get-Command clang -ErrorAction SilentlyContinue
$cl = Get-Command cl -ErrorAction SilentlyContinue

if ($gcc) {
    Write-Host "Building with GCC: $($gcc.Source)"
    & $gcc.Source -O3 -march=native -shared -std=c11 -Wall -Wextra -o $outDll $src -lm
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} elseif ($clang) {
    Write-Host "Building with Clang: $($clang.Source)"
    & $clang.Source -O3 -march=native -shared -std=c11 -Wall -Wextra -o $outDll $src
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} elseif ($cl) {
    Write-Host "Building with MSVC cl: $($cl.Source)"
    $outLib = Join-Path $buildDir "panama_matrix.lib"
    & $cl.Source /nologo /O2 /arch:AVX2 /LD /W4 $src /Fe:$outDll /link /IMPLIB:$outLib
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} else {
    Write-Error "No C compiler (gcc, clang, or cl) found on PATH."
    exit 1
}

Write-Host "Built native library: $outDll"
