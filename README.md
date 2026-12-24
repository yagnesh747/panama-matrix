# PanamaMatrix: Off-Heap Quantitative Pricing Engine

A low-latency, off-heap quantitative pricing engine built with **Java 25**, the **Foreign Function & Memory (FFM) API** (no JNI), the **Java Vector API (SIMD / AVX2)**, **native C**, **LMAX Disruptor**, **Generational ZGC**, **JUnit 5**, and **JMH**.

**GitHub Repository:** https://github.com/yagnesh747/panama-matrix

## Project Status — Complete (Weeks 1–4)

- [x] **Week 1** — Off-heap memory manager (`Arena` / `MemorySegment`), analytical Black-Scholes, scalar Monte Carlo, JUnit 5 tests. ([WEEK1_REPORT.md](WEEK1_REPORT.md))
- [x] **Week 2** — AVX2 SIMD vectorization (`FloatVector.SPECIES_256`), native C library via FFM API (no JNI), vector/matrix kernels, JMH benchmarks. ([WEEK2_REPORT.md](WEEK2_REPORT.md))
- [x] **Week 3** — LMAX Disruptor market data pipeline, off-heap 32-byte tick store, backpressure drop counting, analytical & vectorized Greeks. ([WEEK3_REPORT.md](WEEK3_REPORT.md))
- [x] **Week 4** — Generational ZGC (`-XX:+UseZGC` on JDK 25), fused zero-allocation hot-path optimization (**3.10× faster pipeline**), separated queue/compute/E2E latency, unified `PricingEngineService`, interactive CLI & shell, multi-fork JMH benchmarks. ([WEEK4_REPORT.md](WEEK4_REPORT.md), [FINAL_PROJECT_REPORT.md](FINAL_PROJECT_REPORT.md))

## Documentation

- [FINAL_PROJECT_REPORT.md](FINAL_PROJECT_REPORT.md) — Executive summary, weekly history, final metrics, challenges, limitations.
- [TECHNICAL_EXPLANATION.md](TECHNICAL_EXPLANATION.md) — Plain-language review & defense guide covering FFM, math formulas, SIMD, Disruptor, and ZGC.
- [ARCHITECTURE.md](ARCHITECTURE.md) — System diagrams, memory confinement model, 32-byte off-heap record layout.
- [SETUP_GUIDE.md](SETUP_GUIDE.md) — Build instructions, native C scripts, Generational ZGC launcher scripts, CLI commands.
- [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) — Final 2-fork JMH scores, latency breakdown, accuracy table.
- [WEEK1_REPORT.md](WEEK1_REPORT.md) | [WEEK2_REPORT.md](WEEK2_REPORT.md) | [WEEK3_REPORT.md](WEEK3_REPORT.md) | [WEEK4_REPORT.md](WEEK4_REPORT.md)

## Quick Start

```powershell
# 1. Build native C library (Windows; Linux/macOS use ./native/build.sh)
.\native\build.ps1

# 2. Run all 40 JUnit 5 tests (0 skipped)
mvn clean test

# 3. Run with Generational ZGC via launcher script
.\scripts\run-zgc.ps1 -HeapMb 512 info
.\scripts\run-zgc.ps1 -HeapMb 512 -LogGc gc-stats
.\scripts\run-zgc.ps1 -HeapMb 512 price --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL --paths 1000000
.\scripts\run-zgc.ps1 -HeapMb 512 price --mode SIMD --batch 65536 --type CALL
.\scripts\run-zgc.ps1 -HeapMb 512 greeks --spot 100 --strike 100 --batch 65536
.\scripts\run-zgc.ps1 -HeapMb 512 pipeline --ticks 200000 --ring 16384 --policy BLOCK --wait YIELDING
.\scripts\run-zgc.ps1 -HeapMb 512 report --batch 65536 --out target\live-report.md
.\scripts\run-zgc.ps1 -HeapMb 512 shell
```

*(Linux/macOS: `HEAP_MB=512 ./scripts/run-zgc.sh <command> [flags]`)*

## Final Measured Highlights (i5-12450H, AVX2, Temurin 25.0.3, GCC 16.2.0, ZGC)

### JMH Compute Suite (2 forks × 3 warmup × 5 meas)

| Workload | Java Scalar | Java SIMD (Array) | Java SIMD (Off-Heap) | Native C (FFM) |
| --- | ---: | ---: | ---: | ---: |
| Black-Scholes Batch (65,536) | `16,858 us` | **`666 us` (25.3×)** | `680 us` (24.8×) | `5,526 us` (3.1×) |
| MatMul 256×256 | `10,979 us` | `2,890 us` (3.8×) | `2,620 us` (4.2×) | **`1,345 us` (8.2×)** |
| Vector Add (65,536) | **`11.6 us`** | `13.8 us` | `11.6 us` | `11.7 us` |
| Vector Mul (65,536) | **`11.3 us`** | `13.7 us` | `11.5 us` | `11.5 us` |

### End-to-End Disruptor Pipeline (`200,000` ticks, 6 instruments)

- **`BLOCK` (`ring=16384`, `YIELDING`, ZGC)**: **`1,663,968 ticks/s`** (3.10× Week 3), `0` drops, `0` GC pauses, compute-only **`p50=0.20 us` / `p95=1.10 us` / `p99=3.00 us`**.
- **`DROP_NEW` (`ring=64`, `BLOCKING`, ZGC)**: `17,878` published, `182,122` dropped (counted), queue `p50=84.00 us`, `0` GC pauses.

### Generational ZGC vs G1GC (`512 MiB` heap, on-heap churn)

- **Generational ZGC**: `0.006–0.035 ms` STW pauses observed via `-Xlog:gc,gc+phases=info`.
- **G1GC**: `4.0 ms` max STW pause (`14 ms` total across `5` pauses).
- **ParallelGC**: `2.0 ms` max STW pause (`17 ms` total across `11` pauses).

## Packages

- `com.panamamatrix.memory` — Off-heap `Arena` / `MemorySegment` allocator (up to 2 GiB opt-in + RAM guard)
- `com.panamamatrix.model` — Immutable records, `SymbolRegistry`, `ExecutionMode`
- `com.panamamatrix.pricing` — Analytical BS, SIMD `VectorizedPricingEngine`, `GreeksCalculator` (scalar/SIMD/FD/fused), `PricingEngineService`
- `com.panamamatrix.simulation` — Seeded GBM `MonteCarloEngine` (`double` accumulation, antithetic)
- `com.panamamatrix.nativeinterop` — Pure FFM API native C loader & downcall bindings
- `com.panamamatrix.marketdata` — Disruptor pipeline, `OffHeapTickStore`, `BackpressurePolicy`, `LatencyHistogram`
- `com.panamamatrix.gc` — `GcConfig`, `GcMonitor`, `GcWorkloadBenchmark`
- `com.panamamatrix.benchmark` — `VectorOps` & JMH suite (`PanamaMatrixBenchmarks`)
- `com.panamamatrix.Main` — Professional CLI & interactive shell
