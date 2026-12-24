# PanamaMatrix: Off-Heap Quantitative Pricing Engine

A low-latency, off-heap quantitative pricing engine built with **Java 25**, the **Foreign Function & Memory (FFM) API** (no JNI), the **Java Vector API (SIMD / AVX2)**, **native C**, **LMAX Disruptor**, **JUnit 5**, and **JMH**.

**GitHub Repository:** https://github.com/yagnesh747/panama-matrix

## Project Progress

- [x] **Week 1** — Off-heap memory manager (`Arena` / `MemorySegment`), analytical Black-Scholes, scalar Monte Carlo, CLI, JUnit 5 tests. ([WEEK1_REPORT.md](WEEK1_REPORT.md))
- [x] **Week 2** — AVX2 SIMD vectorization (`FloatVector.SPECIES_256`), native C library via FFM API (no JNI), vector/matrix kernels, JMH benchmarks. ([WEEK2_REPORT.md](WEEK2_REPORT.md), [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md))
- [x] **Week 3** — LMAX Disruptor market data pipeline, off-heap 32-byte tick store, backpressure drop counting, analytical & vectorized Greeks, end-to-end latency profiling. ([WEEK3_REPORT.md](WEEK3_REPORT.md))

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — System diagrams, memory confinement model, 32-byte off-heap tick layout, design decisions.
- [SETUP_GUIDE.md](SETUP_GUIDE.md) — Prerequisites, JVM flags, native C build scripts (Windows/Linux/macOS), Maven & CLI commands.
- [WEEK1_REPORT.md](WEEK1_REPORT.md) — Off-heap memory, Black-Scholes, Monte Carlo results.
- [WEEK2_REPORT.md](WEEK2_REPORT.md) — SIMD, FFM native C bridge, tolerances.
- [WEEK3_REPORT.md](WEEK3_REPORT.md) — Disruptor market data pipeline, Greeks units & finite-difference checks, p50/p99/p99.9 latency.
- [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) — JMH raw scores and bandwidth vs compute analysis.

## Quick Start

```powershell
# 1. Build the native C library (Windows; Linux/macOS use ./native/build.sh)
.\native\build.ps1

# 2. Run all 32 JUnit 5 tests (scalar, SIMD, native C FFM, Greeks, Disruptor E2E)
mvn test

# 3. Build runtime classpath
mvn -q compile dependency:build-classpath "-Dmdep.outputFile=target\cp.txt"
$cp = "target\classes;" + (Get-Content target\cp.txt)

# 4. Run CLI commands
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main info
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main price --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL --paths 1000000 --seed 42
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main greeks --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main pipeline --ticks 200000 --ring 16384 --store-cap 262144 --policy BLOCK --wait YIELDING
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp com.panamamatrix.Main bench --warmup 2 --measurement 4 --forks 1 --out target\jmh-results.csv
```

## Key Benchmark Highlights (i5-12450H, AVX2, JDK 25, GCC 16.2.0)

| Workload | Java Scalar | Java SIMD (Array) | Java SIMD (Off-Heap) | Native C (FFM) |
| --- | ---: | ---: | ---: | ---: |
| Black-Scholes Batch (65,536) | `32,504 us` | **`771 us` (42.1×)** | `1,512 us` (21.5×) | `7,501 us` (4.3×) |
| MatMul 256×256 | `13,808 us` | `3,689 us` (3.7×) | `4,953 us` (2.8×) | **`2,729 us` (5.1×)** |
| Vector Add (65,536) | `23.4 us` | `19.7 us` (1.2×) | `20.0 us` (1.2×) | **`19.4 us` (1.2×)** |
| Vector Mul (65,536) | `11.4 us` | `11.5 us` (1.0×) | **`8.9 us` (1.3×)** | `10.7 us` (1.1×) |

See [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) for full error bars, precision notes (`float32` A&S polynomial vs `double` exact `erfc`), and memory-bandwidth vs compute-bound explanations.

## End-to-End Market Data Highlights (`200,000` ticks, 6 instruments)

- **`BLOCK` (`ring=16384`, `YIELDING`)**: `200,000` published, `0` dropped, `536,811 ticks/s` (includes queueing wait during burst flood).
- **`DROP_NEW` (`ring=64`, `BLOCKING`)**: `6,360` published, `193,640` dropped (counted), `3.60 us` min / `150.20 us` p50 latency.

## Packages

- `com.panamamatrix.memory` — Off-heap `Arena` & `MemorySegment` allocator (up to 2 GiB opt-in + RAM guard)
- `com.panamamatrix.model` — Immutable domain records & `SymbolRegistry`
- `com.panamamatrix.pricing` — Analytical BS, SIMD `VectorizedPricingEngine`, scalar/SIMD/FD `GreeksCalculator`
- `com.panamamatrix.simulation` — Double-accumulated seeded GBM `MonteCarloEngine`
- `com.panamamatrix.nativeinterop` — Pure FFM API native C loader and downcall handles
- `com.panamamatrix.marketdata` — Disruptor event/producer/consumer/pipeline, `OffHeapTickStore`, `LatencyHistogram`
- `com.panamamatrix.benchmark` — Scalar/SIMD `VectorOps` and JMH suite
- `com.panamamatrix.Main` — CLI entry point
