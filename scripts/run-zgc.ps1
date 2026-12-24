param(
    [int]$HeapMb = 512,
    [switch]$LogGc,
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$AppArgs
)

$ErrorActionPreference = "Stop"

# Build runtime classpath (use target\cp.txt if present; otherwise resolve cached Maven jars)
$cpFile = "target\cp.txt"
if (Test-Path $cpFile) {
    $cp = "target\classes;" + (Get-Content $cpFile)
} else {
    $m2 = "$env:USERPROFILE\.m2\repository"
    $jars = @(
        "$m2\com\lmax\disruptor\4.0.0\disruptor-4.0.0.jar",
        "$m2\org\openjdk\jmh\jmh-core\1.37\jmh-core-1.37.jar",
        "$m2\net\sf\jopt-simple\jopt-simple\5.0.4\jopt-simple-5.0.4.jar",
        "$m2\org\apache\commons\commons-math3\3.6.1\commons-math3-3.6.1.jar"
    )
    $missing = $jars | Where-Object { -not (Test-Path $_) }
    if ($missing) {
        $mvn = Get-Command mvn -ErrorAction SilentlyContinue
        $mvnExe = if ($mvn) { $mvn.Source } else { "C:\Program Files\JetBrains\IntelliJ IDEA 2025.1.2\plugins\maven\lib\maven3\bin\mvn.cmd" }
        & $mvnExe -q compile dependency:build-classpath "-Dmdep.outputFile=$cpFile"
        $cp = "target\classes;" + (Get-Content $cpFile)
    } else {
        $cp = "target\classes;" + ($jars -join ";")
    }
}

# Detect JDK major version for ZGC flag compatibility (avoid PowerShell 5.1 stderr NativeCommandError)
$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$verOut = (& cmd /c "java -version 2>&1" | Select-Object -First 1) -join ""
$ErrorActionPreference = $prevEap
$major = 25
if ($verOut -match 'version "(\d+)') { $major = [int]$matches[1] }

$jvmArgs = @(
    "-XX:+UseZGC",
    "-Xms${HeapMb}m",
    "-Xmx${HeapMb}m",
    "-XX:+AlwaysPreTouch",
    "--add-modules", "jdk.incubator.vector",
    "--enable-native-access=ALL-UNNAMED"
)

# JDK 21-23 requires -XX:+ZGenerational; removed in JDK 24+ (Generational ZGC is default/only mode).
if ($major -ge 21 -and $major -lt 24) {
    $jvmArgs = @("-XX:+ZGenerational") + $jvmArgs
}

if ($LogGc) {
    New-Item -ItemType Directory -Force -Path "target\gc-logs" | Out-Null
    $jvmArgs += "-Xlog:gc*,gc+phases=info:file=target\gc-logs\panama-zgc.log:time,uptime,level,tags"
}

if (-not $AppArgs -or $AppArgs.Count -eq 0) {
    $AppArgs = @("info")
}

& java @jvmArgs -cp $cp com.panamamatrix.Main @AppArgs
