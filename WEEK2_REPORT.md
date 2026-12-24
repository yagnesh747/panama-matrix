# Week 2 Report: SIMD Optimization and Native C Integration

**Milestone:** Week 2 (`Complete Week 2 - SIMD Optimization and Native C Integration`)

## Hardware & Toolchain

- **OS**: Windows 11 (`10.0.26300.0`, amd64)
- **CPU**: 12th Gen Intel Core i5-12450H (12 logical processors; SSE3, AVX, AVX2; no AVX-512F)
- **RAM**: 16,076.9 MiB total (4,270.9 MiB free at info check)
- **JDK**: Eclipse Temurin `25.0.3+9-LTS` (`jdk.incubator.vector@25.0.3`, 256-bit / 8 float lanes)
- **Maven**: Apache Maven `3.9.9`
- **C Compiler**: GCC `16.2.0` (WinLibs MinGW-w64 UCRT x86_64)

## Deliverables

1. **`VectorizedPricingEngine`** (`com.panamamatrix.pricing`):
   - Uses `FloatVector.SPECIES_256` (8 float lanes) when `FloatVector.SPECIES_PREFERRED.vectorBitSize() >= 256`.
   - Automatic fallback to `BlackScholesPricer.priceBatchScalar` on unsupported CPUs (also testable via `forceScalarFallback`).
   - Scalar tail loop handles batch sizes not divisible by 8 (tested with `n=1003` and `n=131`).
   - Branchless `VectorMask` blending handles `T == 0` and `sigma == 0` lanes without NaN/Inf.
   - Vectorized A&S 7.1.26 polynomial CDF (`normCdfVec`) and zero-copy `MemorySegment` overload (`priceBatchOffHeap`).
2. **`VectorOps`** (`com.panamamatrix.benchmark`):
   - Scalar, SIMD array, and SIMD off-heap `MemorySegment` implementations of:
     - `vecAdd` (`out[i] = a[i] + b[i]`)
     - `vecMul` (`out[i] = a[i] * b[i]`)
     - `matMul` (cache-friendly `i-p-j` loop order with AVX2 `FloatVector.fma` across columns)
3. **Native C Library (`native/panama_matrix.h`, `native/panama_matrix.c`, `native/build.ps1`, `native/build.sh`)**:
   - Compiled to `native/build/panama_matrix.dll` (`50,968` bytes) with:
     ```powershell
     gcc -O3 -march=native -shared -std=c11 -Wall -Wextra -o native/build/panama_matrix.dll native/panama_matrix.c -lm
     ```
   - Exported symbols: `vec_add_f32`, `vec_mul_f32`, `matmul_f32`, `bs_call_batch_f32`, `bs_put_batch_f32`.
4. **FFM API Interop (`NativeLibraryLoader`, `NativeMathOps`)** (`com.panamamatrix.nativeinterop`):
   - Pure Project Panama FFM API (`Arena`, `MemorySegment`, `Linker`, `SymbolLookup`, `FunctionDescriptor`, `MethodHandle`) — **zero JNI**.
   - Zero-copy `MemorySegment` downcalls plus convenience `float[]` wrappers.
5. **JMH Suite (`PanamaMatrixBenchmarks`)**:
   - Compares Java scalar, Java SIMD (array & off-heap `MemorySegment`), and Native C (FFM zero-copy) across all 4 workloads. See [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) for measured results and analysis.

## Explicit Numerical Tolerances

| Comparison | Absolute Tolerance | Relative Tolerance | Notes |
| --- | ---: | ---: | --- |
| SIMD BS (`float32`, A&S 7.1.26) vs Scalar BS (`double`, exact `erfc`) | `2e-3` | `5e-4` | Precision gap comes from float32 + polynomial CDF vs double exact `erfc`. |
| Off-heap SIMD BS vs Array SIMD BS | `1e-5` | — | Identical kernel; minor FMA contraction tolerance. |
| SIMD/Native `vecAdd`, `vecMul` vs Scalar | `1e-5` | — | Float32 rounding only. |
| SIMD/Native `matMul` vs Scalar | `1e-3` | — | Accumulation order & FMA differences across `k` products. |
| Native C BS (`double` internal) vs Java Scalar BS (`double`) | `1e-4` | — | Cast to float32 output array. |

## Test Results

All Week 2 tests passed with `0` failures, `0` errors, `0` skipped:
- `VectorOpsTest`: 2/2 passed (including non-multiple-of-8 tails & odd `19x23 * 23x29` matmul)
- `VectorizedPricingEngineTest`: 2/2 passed (calls/puts, injected `T=0`/`sigma=0` edge cases, fallback parity, off-heap parity)
- `NativeMathOpsTest`: 3/3 passed (all 5 exported C symbols verified against Java scalar)
