# Benchmark Results

All numbers in this document were measured directly on this machine with real runs—no synthetic or estimated values.

## Environment & Command

- **OS**: Windows 11 (`10.0.26300.0`, amd64)
- **CPU**: 12th Gen Intel Core i5-12450H (12 logical processors; SSE3, AVX, AVX2; no AVX-512F; hybrid P/E cores)
- **RAM**: 16,076.9 MiB total
- **JDK**: Eclipse Temurin `25.0.3+9-LTS` (`jdk.incubator.vector@25.0.3`, 256-bit / 8 float lanes)
- **C Compiler**: GCC `16.2.0` (WinLibs MinGW-w64 UCRT), flags `-O3 -march=native -shared -std=c11`
- **JMH**: `1.37`, mode `avgt` (`us/op`, lower is better), **2 forks, 3 warmup iterations (1 s), 5 measurement iterations (1 s)** (`Cnt=10`), 1 thread, **Generational ZGC** (`-XX:+UseZGC -Xms512m -Xmx512m`)

Command:

```powershell
java -XX:+UseZGC -Xms512m -Xmx512m --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp `
  com.panamamatrix.Main bench --warmup 3 --measurement 5 --forks 2 --out target\jmh-final.csv
```

Parameters: `vectorSize=65536`, `matrixSize=256`, `batchSize=65536`.

## Final Multi-Fork JMH Results (Generational ZGC, `Cnt=10`)

| Benchmark | Score (us/op) | Error (±99.9%) | Speedup vs Scalar | Throughput |
| --- | ---: | ---: | ---: | ---: |
| `bsCallBatchScalar` *(double, exact `erfc`)* | `16,858.207` | `± 923.495` | `1.00×` | `3.89M opts/s` |
| `bsCallBatchNativeC` *(double, `libm erfc`)* | `5,525.721` | `± 497.674` | `3.05×` | `11.86M opts/s` |
| `bsCallBatchSimdSegment` *(float32, A&S, off-heap)* | `679.516` | `± 46.450` | `24.81×` | `96.45M opts/s` |
| **`bsCallBatchSimdArray`** *(float32, A&S, array)* | **`665.721`** | `± 39.203` | **`25.32×`** | **`98.44M opts/s`** |
| `matMulScalar` *(i-p-j)* | `10,979.437` | `± 1,006.986` | `1.00×` | `3.06 GFLOP/s` |
| `matMulSimdArray` *(AVX2 FMA)* | `2,889.524` | `± 305.889` | `3.80×` | `11.61 GFLOP/s` |
| `matMulSimdSegment` *(AVX2 FMA, off-heap)* | `2,620.315` | `± 292.384` | `4.19×` | `12.81 GFLOP/s` |
| **`matMulNativeC`** *(GCC `-O3 -march=native`)* | **`1,344.638`** | `± 96.102` | **`8.17×`** | **`24.96 GFLOP/s`** |
| `vecAddScalar` | `11.601` | `± 0.706` | `1.00×` | `5.65G elem/s` |
| `vecAddSimdSegment` *(off-heap, 64B aligned)* | `11.608` | `± 0.694` | `1.00×` | `5.65G elem/s` |
| `vecAddNativeC` *(FFM zero-copy)* | `11.691` | `± 0.588` | `0.99×` | `5.61G elem/s` |
| `vecAddSimdArray` | `13.779` | `± 1.257` | `0.84×` | `4.76G elem/s` |
| `vecMulScalar` | `11.273` | `± 0.634` | `1.00×` | `5.81G elem/s` |
| `vecMulNativeC` *(FFM zero-copy)* | `11.468` | `± 0.635` | `0.98×` | `5.71G elem/s` |
| `vecMulSimdSegment` *(off-heap, 64B aligned)* | `11.514` | `± 0.614` | `0.98×` | `5.69G elem/s` |
| `vecMulSimdArray` | `13.665` | `± 0.816` | `0.82×` | `4.80G elem/s` |

*(Throughput for `matMul` uses $2 \times 256^3 = 33,554,432$ FLOPs.)*

## Engineering Analysis

1. **Vector Add & Multiply (`~1.0×` — memory-bandwidth bound)**:
   - Working set = `3 × 65,536 × 4 bytes = 768 KiB` with arithmetic intensity `0.083 FLOP/byte` (`12 bytes/FLOP`).
   - HotSpot C2 auto-vectorizes the simple scalar `float[]` loop, so explicit Vector API cannot exceed cache/RAM bandwidth.
   - Off-heap 64-byte-aligned `MemorySegment` (`11.51–11.61 us`) and Native C (`11.47–11.69 us`) both outperform `SimdArray` (`13.67–13.78 us`) by ~16% due to consistent cache-line alignment and zero GC barrier interference.
2. **Matrix Multiply 256×256 (`3.80×–4.19×` Java SIMD, `8.17×` Native C)**:
   - Compute-bound (`33.5M` FLOPs over `768 KiB`, fits in L3 cache).
   - Once warmed across 2 forks, **off-heap `matMulSimdSegment` (`2.62 ms`, `4.19×`) beats heap `matMulSimdArray` (`2.89 ms`, `3.80×`)**.
   - **Native C (`1.34 ms`, `8.17×`)** dominates thanks to GCC 16.2 `-O3 -march=native` loop unrolling, `restrict` alias guarantees, register scheduling, and absence of JVM bounds checks.
3. **Black-Scholes Batch 65,536 (`24.81×–25.32×` SIMD, `3.05×` Native C)**:
   - **Important precision caveat**: `bsCallBatchSimdArray` / `SimdSegment` evaluate **float32** using the branchless **Abramowitz & Stegun 7.1.26** polynomial (`max |diff| <= 2e-3` tolerance; measured `3.53e-5` on `n=1024`), whereas `bsCallBatchScalar` and `bsCallBatchNativeC` compute **double-precision** `erfc` (`~1e-15` accuracy).
   - Properly warmed off-heap `MemorySegment` (`679.5 us`) is within **2.1%** of heap arrays (`665.7 us`).

## End-to-End Disruptor Pipeline Latency (`200,000` ticks, 6 instruments)

Clearly distinguishing **queue wait**, **pure compute**, and **end-to-end** latencies:

| Config | Throughput | Queue Wait p50 / p95 / p99 | Compute-Only p50 / p95 / p99 | End-to-End p50 / p95 / p99 | Dropped | GC Pauses |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Week 3 (`BLOCK`, `ring=16384`) | `536,811 ticks/s` | *(not split)* | *(not split)* | `8,512.8 / — / 125,436.9 us` | `0` | *(n/a)* |
| **Week 4 ZGC** (`BLOCK`, `ring=16384`) | **`1,663,968 ticks/s`** | `2,257.2 / 34,274.7 / 35,967.9 us` | **`0.20 / 1.10 / 3.00 us`** | `2,257.5 / 34,275.5 / 35,969.1 us` | **`0`** | **`0`** |
| **Week 4 G1GC** (`BLOCK`, `ring=16384`) | **`1,683,173 ticks/s`** | `1,659.7 / 32,007.1 / 35,929.5 us` | **`0.20 / 1.20 / 3.20 us`** | `1,659.9 / 32,008.5 / 35,929.9 us` | **`0`** | **`0`** |
| **Week 4 ZGC** (`DROP_NEW`, `ring=64`) | `182,014 ticks/s` | `84.0 / 436.0 / 1,858.8 us` | `1.60 / 8.00 / 18.00 us` | `85.7 / 444.3 / 1,881.7 us` | `182,122` | **`0`** |

*Note:* Unthrottled producer bursts saturate the ring buffer, so **99%+ of end-to-end latency in `BLOCK` mode is queueing delay**. Pure per-tick off-heap store + fused Black-Scholes + 4 Greeks takes **`0.20 us` median (`1.10 us` p95)**.

## Numerical Accuracy Summary

| Check | Measured Result | Tolerance |
| --- | --- | --- |
| Textbook BS (`S=100, K=100, r=0.05, σ=0.2, T=1`) | Call `10.45058357`, Put `5.57352602` | `1e-10` |
| Put-call parity across 5×3×4×4×4 grid | Residual `< 1e-10` | `1e-10` |
| Monte Carlo (1M paths, antithetic, seed 42) | Call `0.019σ`, Put `0.166σ` from BS | `<= 3.0σ` |
| Analytical Greeks vs Central Finite Diff | Delta `8.6e-9`, Gamma `4.1e-10`, Vega `3.0e-7`, Theta/day `4.4e-13` | `1e-4` / `1e-3` |
| SIMD BS (`float32`, A&S) vs Scalar (`double`) | `3.53e-5` max diff (`n=1024`) | `max(2e-3, 5e-4·|V|)` |
| Native C BS (`double` internal) vs Java Scalar | `0.000e+00` max diff (`n=1024`) | `1e-4` |

## Generational ZGC vs G1GC vs ParallelGC

See [WEEK4_REPORT.md](WEEK4_REPORT.md) for the full 256/512/1024 MiB heap matrix and actual `-Xlog:gc,gc+phases=info` pause lines (`0.006 ms – 0.035 ms` observed for ZGC vs `2.0–4.0 ms` max STW pauses for G1GC/ParallelGC under artificial heap churn).
