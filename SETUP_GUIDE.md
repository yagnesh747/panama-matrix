# Setup Guide

## Prerequisites

- **JDK**: Java 22+ (tested on Eclipse Temurin `25.0.3+9-LTS`)
- **Maven**: 3.8+ (tested with Apache Maven `3.9.9` bundled in IntelliJ IDEA 2025.1.2)
- **C Compiler** (for `native/panama_matrix.c`):
  - Windows: GCC (WinLibs MinGW-w64), Clang (LLVM-MinGW), or MSVC `cl.exe`
  - Linux: `gcc` or `clang`
  - macOS: Apple Clang / Homebrew GCC

## Environment Flags

Java's FFM API is finalized in JDK 22+, while the Vector API remains incubating:

```text
--add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED
```

These flags are preconfigured in `pom.xml` for both `maven-compiler-plugin` and `maven-surefire-plugin`.

## Building the Native C Library

### Windows (PowerShell)

```powershell
.\native\build.ps1
```

Outputs `native\build\panama_matrix.dll` compiled with `-O3 -march=native -shared -std=c11`.

If GCC is not yet installed:

```powershell
winget install --id BrechtSanders.WinLibs.POSIX.UCRT --accept-source-agreements --accept-package-agreements
```

### Linux / macOS

```bash
chmod +x native/build.sh
./native/build.sh
```

Outputs `native/build/libpanama_matrix.so` (Linux) or `native/build/libpanama_matrix.dylib` (macOS).

### Custom Library Path

To load a library from a non-default location:

```text
-Dpanamamatrix.native.lib=/absolute/path/to/panama_matrix.dll
```

## Building & Testing with Maven

```powershell
# If Maven is not on PATH, point to IntelliJ's bundled Maven:
$mvn = "C:\Program Files\JetBrains\IntelliJ IDEA 2025.1.2\plugins\maven\lib\maven3\bin\mvn.cmd"

# Compile & run full JUnit 5 suite
& $mvn test
```

## Running With Generational ZGC

On **JDK 24+ (including JDK 25)**, Generational ZGC is the only ZGC mode (`-XX:+ZGenerational` was removed in JDK 24):

```powershell
# Windows launcher (auto-detects JDK version & builds offline classpath)
.\scripts\run-zgc.ps1 -HeapMb 512 -LogGc gc-stats
.\scripts\run-zgc.ps1 -HeapMb 512 pipeline --ticks 200000 --ring 16384 --policy BLOCK --wait YIELDING
.\scripts\run-zgc.ps1 -HeapMb 512 shell
```

```bash
# Linux / macOS launcher
HEAP_MB=512 LOG_GC=1 ./scripts/run-zgc.sh gc-stats
HEAP_MB=512 ./scripts/run-zgc.sh pipeline --ticks 200000
```

## Running the CLI

Build a classpath (using local `.m2` JARs or `mvn dependency:build-classpath -Dmdep.outputFile=target/cp.txt`):

```powershell
$mvn = "C:\Program Files\JetBrains\IntelliJ IDEA 2025.1.2\plugins\maven\lib\maven3\bin\mvn.cmd"
& $mvn -q compile
$m2 = "$env:USERPROFILE\.m2\repository"
$cp = "target\classes;$m2\com\lmax\disruptor\4.0.0\disruptor-4.0.0.jar;$m2\org\openjdk\jmh\jmh-core\1.37\jmh-core-1.37.jar;$m2\net\sf\jopt-simple\jopt-simple\5.0.4\jopt-simple-5.0.4.jar;$m2\org\apache\commons\commons-math3\3.6.1\commons-math3-3.6.1.jar"

# Environment, GC, SIMD & native library status
java -XX:+UseZGC --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main info

# Engine lifecycle, configuration & interactive shell
java -XX:+UseZGC --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main shell

# Pricing (analytical BS + Monte Carlo, OR batch mode with SCALAR / SIMD / NATIVE_C)
java -XX:+UseZGC --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main price --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL --paths 1000000 --seed 42
java -XX:+UseZGC --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main price --mode SIMD --batch 65536 --type CALL

# Greeks (Analytical vs Finite Differences + optional SIMD batch)
java -XX:+UseZGC --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main greeks --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL --batch 65536

# End-to-end Disruptor market data pipeline (separate queue / compute / E2E latencies + GC delta)
java -XX:+UseZGC -Xms512m -Xmx512m --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main pipeline --ticks 200000 --ring 16384 --store-cap 262144 --policy BLOCK --wait YIELDING

# GC stats & controlled GC workload benchmark
java -XX:+UseZGC -Xms512m -Xmx512m --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main gc-stats
java -XX:+UseZGC -Xms512m -Xmx512m -XX:+AlwaysPreTouch --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main gc-bench --iterations 600 --batch 16384 --churn true

# Generate live performance snapshot markdown report
java -XX:+UseZGC --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main report --batch 65536 --out target\live-report.md

# Off-heap memory diagnostics
java -XX:+UseZGC --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main memory-info --mb 64

# JMH Benchmarks (multi-fork)
java -XX:+UseZGC -Xms512m -Xmx512m --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main bench --warmup 3 --measurement 5 --forks 2 --out target\jmh-final.csv
```
