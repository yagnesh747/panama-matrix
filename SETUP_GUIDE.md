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

## Running the CLI

Build a classpath (or use `mvn dependency:build-classpath -Dmdep.outputFile=cp.txt`):

```powershell
$mvn = "C:\Program Files\JetBrains\IntelliJ IDEA 2025.1.2\plugins\maven\lib\maven3\bin\mvn.cmd"
& $mvn -q compile dependency:build-classpath "-Dmdep.outputFile=target\cp.txt"
$cp = "target\classes;" + (Get-Content target\cp.txt)

# Environment & native library status
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main info

# Pricing (Black-Scholes + Monte Carlo)
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main price --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL --paths 1000000 --seed 42

# Greeks (Analytical vs Finite Differences)
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main greeks --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL

# End-to-end Disruptor market data pipeline
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main pipeline --ticks 200000 --ring 16384 --store-cap 262144 --policy BLOCK --wait YIELDING

# Off-heap memory diagnostics
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main memory-info --mb 64

# JMH Benchmarks
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main bench --warmup 3 --measurement 5 --forks 1 --out target\jmh.csv
```
