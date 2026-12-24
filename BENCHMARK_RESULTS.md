# Benchmark Results (JMH)

## Hardware, Software & Command

- **OS**: Windows 11 (`10.0.26300.0`, amd64)
- **CPU**: 12th Gen Intel Core i5-12450H (12 logical processors; SSE3, AVX, AVX2; no AVX-512F; hybrid P/E cores)
- **RAM**: 16,076.9 MiB total (`4,270.9 MiB` free at run time)
- **JDK**: Eclipse Temurin `25.0.3+9-LTS` (`jdk.incubator.vector@25.0.3`, 256-bit / 8 float lanes)
- **C Compiler**: GCC `16.2.0` (WinLibs MinGW-w64 UCRT), flags `-O3 -march=native -shared -std=c11`
- **JMH**: `1.37`, mode `avgt` (`us/op`, lower is better), 1 fork, 2 warmup iterations (1 s), 4 measurement iterations (1 s), 1 thread

Command:

```powershell
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp `
  com.panamamatrix.Main bench --warmup 2 --measurement 4 --forks 1 --out target\jmh-results.csv
```

Parameters: `vectorSize=65536`, `matrixSize=256`, `batchSize=65536`.

## Raw JMH Summary Table

| Benchmark | Score (us/op) | Error (±99.9%) | Speedup vs Scalar |
| --- | ---: | ---: | ---: |
| `bsCallBatchScalar` | `32504.159` | `± 61759.232` | `1.00×` |
| `bsCallBatchNativeC` | `7500.689` | `± 10584.212` | `4.33×` |
| `bsCallBatchSimdSegment` | `1512.026` | `± 238.118` | `21.50×` |
| **`bsCallBatchSimdArray`** | **`771.436`** | `± 2795.397` | **`42.13×`** |
| `matMulScalar` | `13807.795` | `± 1909.660` | `1.00×` |
| `matMulSimdSegment` | `4952.849` | `± 1492.605` | `2.79×` |
| `matMulSimdArray` | `3688.796` | `± 416.974` | `3.74×` |
| **`matMulNativeC`** | **`2729.214`** | `± 1643.335` | **`5.06×`** |
| `vecAddScalar` | `23.405` | `± 5.469` | `1.00×` |
| `vecAddSimdSegment` | `20.044` | `± 15.723` | `1.17×` |
| `vecAddSimdArray` | `19.716` | `± 1.245` | `1.19×` |
| **`vecAddNativeC`** | **`19.389`** | `± 2.185` | **`1.21×`** |
| `vecMulScalar` | `11.442` | `± 4.973` | `1.00×` |
| `vecMulSimdArray` | `11.549` | `± 1.850` | `0.99×` |
| `vecMulNativeC` | `10.656` | `± 3.084` | `1.07×` |
| **`vecMulSimdSegment`** | **`8.935`** | `± 1.576` | **`1.28×`** |

## Engineering Analysis: Where 4×–8× SIMD Happened (and Where It Did Not)

### 1. Vector Add & Multiply (~1.0×–1.28× — below 4×–8× goal)
- **Why**: Both kernels are **memory-bandwidth bound**, not compute bound.
  - Each float32 element performs 1 FLOP across 3 memory accesses (read `a[i]`, read `b[i]`, write `out[i]`) = 12 bytes/FLOP (`0.083 FLOP/byte`).
  - Working set for `65536` floats × 3 arrays = **768 KiB**, which spills out of L1d (48 KiB) and approaches/exceeds per-core L2 capacity, hitting cache/RAM bandwidth limits.
  - Additionally, HotSpot C2 auto-vectorizes simple contiguous `float[]` loops, so the "scalar" baseline already benefits from SIMD instructions on this CPU.
- **Takeaway**: Adding more explicit ALU lanes cannot accelerate a bandwidth-saturated loop.

### 2. Matrix Multiply 256×256 (`3.74×` Java SIMD, `5.06×` Native C)
- **Why**: Compute-bound! `2 × 256³ ≈ 33.5M` FLOPs over only `768 KiB` of data (fits comfortably in L3 cache).
- Cache-friendly `i-p-j` loop order + AVX2 8-lane `FloatVector.fma` lets both Java SIMD and C stay inside CPU execution units.
- **Why C beats Java SIMD (`2.73 ms` vs `3.69 ms`)**: GCC `-O3 -march=native` aggressively unrolls inner loops, schedules YMM registers, and emits raw pointer loads without per-access JVM bounds checks.
- **Why `matMulSimdArray` (`3.69 ms`) beats `matMulSimdSegment` (`4.95 ms`)**: Array accesses allow HotSpot's bounds-check elimination/range-check hoisting slightly more effectively than `MemorySegment` vector loads in this inner loop.

### 3. Black-Scholes Batch 65,536 Options (`42.13×` Java SIMD Array, `4.33×` Native C)
- **Important apples-to-oranges caveat**:
  - `bsCallBatchSimdArray` / `bsCallBatchSimdSegment` compute **float32** Black-Scholes using an **8-lane branchless Abramowitz & Stegun 7.1.26 polynomial** `erf` approximation (`~1.5e-7` CDF error).
  - `bsCallBatchScalar` and `bsCallBatchNativeC` compute **double-precision** Black-Scholes using iterative Lentz continued fraction / Taylor series (`bsCallBatchScalar`) or `libm erfc()` (`bsCallBatchNativeC`) for `~1e-15` accuracy.
- The `42×` speedup therefore combines **8-lane AVX2 SIMD** + **branchless polynomial math** + **float32 precision** (not pure SIMD alone). Comparing scalar A&S float32 vs SIMD A&S float32 would isolate pure SIMD speedup (typically 4×–6× for transcendentals).

## Measurement Noise Notes

- High ±99.9% confidence intervals on several benchmarks (e.g., `bsCallBatchScalar`, `bsCallBatchNativeC`, `bsCallBatchSimdArray`) are expected when running **1 fork / 4 iterations** on a Windows laptop with hybrid P/E cores (i5-12450H), thermal boost scaling, and background OS activity. For publication-grade numbers, re-run with `--forks 3 --warmup 5 --measurement 10` on AC power with CPU affinity pinned to P-cores.
