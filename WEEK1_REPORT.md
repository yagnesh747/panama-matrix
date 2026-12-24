# Week 1 Report: Memory and Baseline Pricing

**Milestone:** Week 1 (`Complete Week 1 - Off-Heap Memory and Monte Carlo Pricing`)

## Hardware & Software

- **OS**: Windows 11 (`10.0.26300.0`, amd64)
- **CPU**: 12th Gen Intel Core i5-12450H (12 logical processors; SSE3, AVX, AVX2; no AVX-512F)
- **RAM**: 16,076.9 MiB total (3,419.0 MiB reported free during CLI diagnostic)
- **JDK**: Eclipse Temurin `25.0.3+9-LTS` (`jdk.incubator.vector@25.0.3`)
- **Maven**: Apache Maven `3.9.9`

## Deliverables

1. **`OffHeapMemoryManager` & `MemoryConfig`** (`com.panamamatrix.memory`):
   - Backed by FFM `Arena` + `MemorySegment`, 64-byte aligned.
   - Supports `Arena.ofConfined()` (default, single-threaded) and `Arena.ofShared()` (multi-threaded).
   - Contiguous `float` and `double` read/write plus bulk `MemorySegment.copy` and bump-allocator slices.
   - `long` byte-offset arithmetic to safely address up to the 2 GiB cap (`2,147,483,648` bytes).
   - Opt-in guard for allocations > 256 MiB (`allowLargeAllocation=true`) and OS free-RAM check leaving a 256 MiB safety margin.
   - Idempotent `close()` with use-after-close guards.
2. **`BlackScholesPricer`** (`com.panamamatrix.pricing`):
   - Closed-form European Call & Put pricing (no dividends):
     - $d_1 = \frac{\ln(S/K) + (r + \frac{1}{2}\sigma^2)T}{\sigma\sqrt{T}}, \quad d_2 = d_1 - \sigma\sqrt{T}$
     - $C = S\Phi(d_1) - Ke^{-rT}\Phi(d_2), \quad P = Ke^{-rT}\Phi(-d_2) - S\Phi(-d_1)$
   - High-precision `erfc` via positive-term Taylor series near 0 and Laplace continued fraction (modified Lentz) in the tails (~`1e-15` accuracy).
   - Handles `T == 0` (intrinsic payoff), `sigma == 0` (discounted forward payoff), and rejects negative/NaN/Inf inputs.
3. **`MonteCarloEngine`** (`com.panamamatrix.simulation`):
   - GBM terminal price simulation: $S_T = S_0 \exp\left((r - \frac{1}{2}\sigma^2)T + \sigma\sqrt{T}Z\right)$
   - Box-Muller normal generator with seeded `SplittableRandom`.
   - Double-precision payoff and squared-payoff accumulation.
   - Optional antithetic variates (`Z` / `-Z`) for variance reduction.
4. **CLI (`Main.java`)**: `price`, `memory-info`, `help`.

## Verification

Command:

```powershell
mvn -o test
```

Result: **17 tests run, 0 failures, 0 errors, 0 skipped** (`OffHeapMemoryManagerTest`: 7, `BlackScholesPricerTest`: 5, `MonteCarloEngineTest`: 5).

Key checks covered:
- Textbook Black-Scholes values (`S=100, K=100, r=0.05, sigma=0.20, T=1.0` -> C=`10.45058357`, P=`5.57352602`; Hull `S=42, K=40, r=0.10, sigma=0.20, T=0.5`).
- Put-call parity residual `< 1e-10` across a 5×3×4×4×4 parameter grid.
- Monte Carlo agrees with Black-Scholes within `3.0` standard errors for calls/puts, standard/antithetic.
- Antithetic sampling achieves strictly lower standard error than standard sampling on the same seed.
- Confined arena throws `WrongThreadException` on cross-thread access; shared arena permits it.

## Measured CLI Output (Week 1)

Command:

```powershell
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp target\classes com.panamamatrix.Main price --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL --paths 1000000 --seed 42
```

| Option | Method | Price | Reference (BS) | Abs Error | Std Error | Error/SE | Elapsed | Throughput |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| CALL | BS Analytical | `10.450584` | `10.450584` | `0.000e+00` | `0.000e+00` | `0.000σ` | `0.041 ms` | `24,331 paths/s` |
| CALL | MC Scalar (Antithetic, 1M) | `10.450777` | `10.450584` | `1.931e-04` | `1.041e-02` | `0.019σ` | `450.746 ms` | `2,218,545 paths/s` |
| PUT | BS Analytical | `5.573526` | `5.573526` | `0.000e+00` | `0.000e+00` | `0.000σ` | `0.040 ms` | `24,876 paths/s` |
| PUT | MC Scalar (Antithetic, 1M) | `5.572424` | `5.573526` | `1.102e-03` | `6.633e-03` | `0.166σ` | `109.313 ms` | `9,148,043 paths/s` |

*Note: Single-shot CLI timings include cold-JVM interpretation/JIT compilation; the second run (PUT) reflects warmer execution, though JMH in Week 2 is used for properly warmed steady-state benchmarks.*
