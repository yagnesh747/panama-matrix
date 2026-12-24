# PanamaMatrix: Off-Heap Quantitative Pricing Engine

An off-heap quantitative option pricing engine built with Java 25, Foreign Function & Memory (FFM) API, Java Vector API (SIMD), native C, and LMAX Disruptor.

**Repository:** https://github.com/yagnesh747/panama-matrix

## Project Progress

- [x] **Week 1** — Off-heap memory manager (`Arena` / `MemorySegment`), analytical Black-Scholes pricer, scalar Monte Carlo engine, CLI, and JUnit 5 tests. See [WEEK1_REPORT.md](WEEK1_REPORT.md).
- [x] **Week 2** — AVX2 SIMD vectorization (`FloatVector.SPECIES_256` with scalar tail & fallback), native C library via FFM API (zero JNI), vector/matrix ops, and JMH benchmarks. See [WEEK2_REPORT.md](WEEK2_REPORT.md) and [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md).
- [ ] **Week 3** — LMAX Disruptor market data pipeline with off-heap tick storage, analytical/vectorized Greeks, and end-to-end latency profiling.

## Quick Start

Requires Java 22+ (tested on Temurin `25.0.3+9-LTS`), Maven 3.8+, and a C compiler (tested on WinLibs GCC `16.2.0`). See [SETUP_GUIDE.md](SETUP_GUIDE.md).

```powershell
# 1. Build the native C library (Windows)
.\native\build.ps1

# 2. Run unit & integration tests (incl. FFM native C tests)
mvn test

# 3. Inspect environment, SIMD lanes & native library status
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED `
  -cp $cp com.panamamatrix.Main info

# 4. Run JMH benchmarks (Java Scalar vs Java SIMD vs Native C)
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED `
  -cp $cp com.panamamatrix.Main bench --warmup 2 --measurement 4 --forks 1 --out target\jmh-results.csv
```

## Key Benchmark Highlights (i5-12450H, AVX2, JDK 25, GCC 16.2.0)

| Workload | Scalar | Java SIMD (Array) | Java SIMD (Off-Heap) | Native C (FFM) |
| --- | ---: | ---: | ---: | ---: |
| Black-Scholes Batch (65,536) | `32,504 us` | **`771 us` (42.1×)** | `1,512 us` (21.5×) | `7,501 us` (4.3×) |
| MatMul 256×256 | `13,808 us` | `3,689 us` (3.7×) | `4,953 us` (2.8×) | **`2,729 us` (5.1×)** |
| Vector Add (65,536) | `23.4 us` | `19.7 us` (1.2×) | `20.0 us` (1.2×) | **`19.4 us` (1.2×)** |
| Vector Mul (65,536) | `11.4 us` | `11.5 us` (1.0×) | **`8.9 us` (1.3×)** | `10.7 us` (1.1×) |

See [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) for methodology, precision notes, and bandwidth/compute analysis.
