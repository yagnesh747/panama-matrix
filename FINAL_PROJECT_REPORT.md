# PanamaMatrix: Final Project Report

**Project Title:** PanamaMatrix — Off-Heap Quantitative Pricing Engine
**Repository:** https://github.com/yagnesh747/panama-matrix
**Platform:** Windows 11 (`10.0.26300.0`, amd64) | Intel Core i5-12450H (12 logical cores, AVX2, no AVX-512) | 16 GiB RAM
**Toolchain:** Eclipse Temurin JDK `25.0.3+9-LTS` | Apache Maven `3.9.9` | WinLibs GCC `16.2.0` | LMAX Disruptor `4.0.0` | JUnit `5.11.4` | JMH `1.37`

---

## 1. Executive Summary

PanamaMatrix delivers a complete, runnable, benchmarked, off-heap quantitative option pricing engine demonstrating all 10 target capabilities:

1. **Off-Heap Memory Management** (`Arena.ofConfined` / `Arena.ofShared`, 64-byte alignment, `long` offsets up to 2 GiB opt-in, OS free-RAM check, idempotent cleanup).
2. **Analytical Black-Scholes Pricing** (high-precision `erfc` via Taylor series + Laplace continued fraction, put-call parity `< 1e-10`, `T=0` and `σ=0` edge cases).
3. **Monte Carlo Simulation** (GBM, Box-Muller, seeded `SplittableRandom`, `double` accumulation, antithetic variates within `3σ`).
4. **SIMD Vectorization** (`FloatVector.SPECIES_256`, 8 lanes on AVX2, branchless `VectorMask` edge handling, scalar tail & fallback).
5. **Native C Interoperability (Zero JNI)** (Project Panama FFM API: `Linker`, `SymbolLookup`, `FunctionDescriptor`, `MethodHandle`, GCC `-O3 -march=native`).
6. **LMAX Disruptor Market Data Pipeline** (preallocated events, integer `symbolId`, 32-byte off-heap tick ring, explicit `BLOCK` / `DROP_NEW` / `RETRY_THEN_DROP` backpressure + drop counters).
7. **Financial Greeks** (Delta, Gamma, Vega, Theta per year & per day, scalar + vectorized + fused zero-allocation pass, verified against central finite differences).
8. **Generational ZGC** (JDK 25 compatible `-XX:+UseZGC`, JMX pause/cycle monitor, launcher scripts, multi-heap comparison matrix vs G1GC & ParallelGC, real `-Xlog:gc,gc+phases=info` verification).
9. **Professional CLI & Interactive Shell** (`start`, `stop`, `status`, `configure`, `price`, `greeks`, `pipeline`, `memory-info`/`alloc`, `gc-stats`, `gc-bench`, `bench`, `report`, `info`, `shell`, `help`).
10. **Comprehensive Testing & Benchmarking** (**40/40 JUnit 5 tests passing, 0 skipped**; **16 JMH benchmarks across 2 forks / 10 measured iterations**).

---

## 2. Weekly Milestone History

| Week | Commit | Focus | Key Outcome |
| --- | --- | --- | --- |
| Week 1 | `f12f4b5` | Off-Heap Memory & Baseline Pricing | `OffHeapMemoryManager`, `BlackScholesPricer`, `MonteCarloEngine`, 17/17 tests |
| Week 2 | `6a8161d` | SIMD & Native C Integration | `VectorizedPricingEngine`, `VectorOps`, `panama_matrix.dll` via FFM, JMH suite, 30+ tests |
| Week 3 | `cc87cdc` | Market Data Pipeline & Greeks | Disruptor ring, `OffHeapTickStore`, `GreeksCalculator`, 32/32 tests |
| Week 4 | *(this commit)* | Generational ZGC, Optimization & Final CLI | `GcConfig`/`GcMonitor`/`GcWorkloadBenchmark`, fused zero-alloc hot path (**3.10× faster pipeline**), `PricingEngineService`, interactive CLI, **40/40 tests**, 2-fork JMH |

---

## 3. Final Measured Highlights

### JMH Compute Suite (2 forks × 3 warmup × 5 meas, Generational ZGC)
- **Black-Scholes Batch (65,536)**: Scalar `16,858 us` | Native C `5,526 us` (`3.05×`) | SIMD Off-Heap `680 us` (`24.81×`) | **SIMD Array `666 us` (`25.32×`, `98.4M opts/s`)**.
- **MatMul 256×256**: Scalar `10,979 us` | SIMD Array `2,890 us` (`3.80×`) | SIMD Off-Heap `2,620 us` (`4.19×`) | **Native C `1,345 us` (`8.17×`, `25.0 GFLOP/s`)**.
- **Vector Add / Mul (65,536)**: `11.27–13.78 us` (memory-bandwidth bound; 64B-aligned off-heap & C match/beat heap SIMD arrays).

### Disruptor Pipeline (`200,000` ticks, 6 instruments, `BLOCK`, `ring=16384`)
- Throughput improved **3.10×** from Week 3 (`536,811 ticks/s`) to Week 4 (**`1,663,968 ticks/s`** on ZGC; `1,683,173 ticks/s` on G1GC).
- **Compute-only latency**: `p50 = 0.20 us`, `p95 = 1.10 us`, `p99 = 3.00 us` (with `0` drops and `0` GC pauses).

### GC Comparison (`600` iters × `16,384` options, `512 MiB` heap)
- **With heap churn**: Generational ZGC observed `0.006–0.035 ms` STW pauses (`-Xlog:gc,gc+phases=info`), vs `4.0 ms` max pause on G1GC and `2.0 ms` on ParallelGC.
- **Pure off-heap**: `0` GC stalls on the Disruptor hot path; on batch pricing without churn, G1GC (`26.4M opts/s`) slightly outpaced ZGC (`25.4M opts/s`) due to ZGC barrier overhead.

---

## 4. Technical Challenges & Honest Resolutions

1. **Missing C compiler on Windows** → Resolved by installing WinLibs MinGW-w64 GCC `16.2.0` via `winget` and providing cross-platform `native/build.ps1` and `native/build.sh`.
2. **Removed `-XX:+ZGenerational` flag on JDK 25** → Verified directly against Temurin `25.0.3`; built JDK-version-aware flag selection (`GcConfig`, `scripts/run-zgc.*`).
3. **JMX pause filtering bug caught during Week 4 testing** → Initial `"pause"` substring filter missed G1GC/ParallelGC `"end of minor GC"` notifications. Fixed in `GcMonitor` and re-ran the full GC matrix.
4. **Offline Maven dependency plugin & IDE background compilation** → `scripts/run-zgc.ps1`/`.sh` resolve cached `.m2` JARs directly; `mvn -o clean test` guarantees clean bytecode before benchmarking.
5. **Memory-bandwidth & precision honesty** → Documented why `vecAdd`/`vecMul` do not hit 4×–8× SIMD speedup and why `bsCallBatchSimd` combines 8-lane SIMD with float32 A&S polynomial math vs double exact `erfc`.

---

## 5. Remaining Limitations & Future Work

- **CPU/Hardware**: Hybrid P/E-core laptop (i5-12450H) without AVX-512; core pinning (`taskset`/affinity) and AC-power testing would reduce residual variance further.
- **Simulation**: Monte Carlo is currently scalar CPU; extending it to SIMD AVX2 / multi-threaded split RNG or exotic path-dependent payoffs (Asian, Barrier) is a natural next step.
- **Market Data**: Uses deterministic mock ticks rather than a live FIX/SBE/ITCH socket feed.
- **Off-Heap Vector Ops**: Adding blocked/tiled cache-aware matrix multiplication (`i-k-j` tiling) and multi-threaded parallelism could push throughput further.

---

## 6. Verification Checklist

- [x] `mvn -o clean test`: **40 tests run, 0 failures, 0 errors, 0 skipped**
- [x] Native C DLL built cleanly (`native/build/panama_matrix.dll`, zero JNI)
- [x] Multi-fork JMH suite completed (`target/jmh-final.csv`)
- [x] Real `-Xlog:gc,gc+phases=info` pause verification completed
- [x] All 7 documentation files created/updated
- [x] Clean `.gitignore` (excludes `target/`, `*.dll`, GC logs, temp files)
