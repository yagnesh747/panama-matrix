# Technical Explanation & Defense Guide

This document explains every core engineering concept in **PanamaMatrix** in clear, review-ready terms so you can defend architectural choices, formulas, and benchmark findings in a technical interview or internship evaluation.

---

## 1. Why Off-Heap Memory (Project Panama FFM API)?

Standard Java arrays live on the **GC-managed heap**. When pricing millions of options or buffering high-frequency ticks:
- The GC must trace, relocate, or compact large object graphs.
- Heap arrays can fragment caches and introduce stop-the-world (STW) or concurrent barrier overhead.
- Sharing a Java array with native C historically required **JNI** (`GetPrimitiveArrayCritical` or extra copies).

PanamaMatrix uses Java's finalized **Foreign Function & Memory (FFM) API** (`java.lang.foreign`):
- `Arena.ofConfined()` — single-threaded ownership; zero cross-thread synchronization cost; throws `WrongThreadException` if misused from another thread (used for batch compute & JMH).
- `Arena.ofShared()` — safe multi-threaded access with deterministic `close()` (used by `OffHeapTickStore`, where the Disruptor consumer writes and the reporter thread reads).
- `MemorySegment` — bounds-checked contiguous native memory aligned to **64 bytes** (one CPU cache line and twice AVX2 register width).
- `long` byte offsets — safely addresses up to the **2 GiB** opt-in hard limit without signed 32-bit `int` overflow (`536,870,912` floats).
- **Available RAM guard** — queries `OperatingSystemMXBean.getFreeMemorySize()` and enforces a 256 MiB safety margin before allocating.

---

## 2. Quantitative Finance Models & Formulas

### Black-Scholes-Merton (European, No Dividends)

$$d_1 = \frac{\ln(S/K) + \left(r + \frac{1}{2}\sigma^2\right)T}{\sigma\sqrt{T}}, \qquad d_2 = d_1 - \sigma\sqrt{T}$$

$$C = S\,\Phi(d_1) - K e^{-rT}\Phi(d_2), \qquad P = K e^{-rT}\Phi(-d_2) - S\,\Phi(-d_1)$$

- **Scalar `erfc(x)` accuracy**: Positive-term Taylor series for $|x| < 2.2$ and Laplace continued fraction (modified Lentz algorithm) for $|x| \ge 2.2$, avoiding catastrophic cancellation in the tails (~`1e-15` accuracy).
- **Edge cases**: $T = 0 \Rightarrow \max(S-K,0)$ or $\max(K-S,0)$; $\sigma = 0 \Rightarrow$ discounted deterministic forward payoff.
- **Put-call parity**: $C - P = S - Ke^{-rT}$ verified to `< 1e-10` across a 5×3×4×4×4 grid.

### Financial Greeks & Explicit Units

| Greek | Definition | Call | Put | Unit Convention |
| --- | --- | --- | --- | --- |
| **Delta** | $\partial V / \partial S$ | $\Phi(d_1)$ | $\Phi(d_1) - 1$ | Price change per `1.0` spot unit |
| **Gamma** | $\partial^2 V / \partial S^2$ | $\frac{\phi(d_1)}{S\sigma\sqrt{T}}$ | same | Delta change per `1.0` spot unit |
| **Vega** | $\partial V / \partial \sigma$ | $S\,\phi(d_1)\sqrt{T}$ | same | Price change per `1.00` (100%) vol (`vegaPerPercent()` = per `1%`) |
| **Theta** | $-\partial V / \partial T$ | $-\frac{S\phi(d_1)\sigma}{2\sqrt{T}} - rKe^{-rT}\Phi(d_2)$ | $-\frac{S\phi(d_1)\sigma}{2\sqrt{T}} + rKe^{-rT}\Phi(-d_2)$ | Per year (`thetaPerYear`) and per calendar day (`thetaPerYear / 365.0`) |

All analytical Greeks are verified against **central finite differences** (`~1e-10` to `1e-7` error on textbook cases).

### Monte Carlo (GBM + Antithetic Variates)

$$S_T = S_0 \exp\!\left(\left(r - \frac{1}{2}\sigma^2\right)T + \sigma\sqrt{T}\,Z\right), \quad Z \sim \mathcal{N}(0, 1)$$

- Uses **Box-Muller transform** driven by seeded `SplittableRandom` for reproducibility.
- Accumulates discounted payoffs and squared payoffs in **`double`** precision to avoid catastrophic loss over millions of paths.
- **Antithetic variates** pair $(Z, -Z)$, reducing variance for monotonic option payoffs while keeping the estimator unbiased.
- Correctness criterion: $|V_{\text{MC}} - V_{\text{BS}}| \le 3\,\text{SE}$.

---

## 3. SIMD Vectorization (`FloatVector.SPECIES_256`)

On this CPU (Intel i5-12450H, AVX2, no AVX-512), a 256-bit YMM register holds **8 `float` values simultaneously**:
- `VectorizedPricingEngine` checks `FloatVector.SPECIES_PREFERRED.vectorBitSize() >= 256` at startup and falls back automatically to scalar if unsupported.
- A **scalar tail loop** processes leftover elements when `n % 8 != 0`.
- **Branchless masking** (`VectorMask.blend`) swaps dummy safe values (`1.0f`) into non-normal lanes ($T = 0$ or $\sigma = 0$) before dividing by $\sigma\sqrt{T}$, preventing `NaN`/`Infinity` from poisoning neighboring lanes.
- Uses the **Abramowitz & Stegun 7.1.26** polynomial for `erf` inside registers (max CDF error $\le 1.5 \times 10^{-7}$). That introduces an intentional `float32` vs `double` accuracy/speed tradeoff explicitly tested with tolerance `max(2e-3, 5e-4 * |price|)`.

---

## 4. Native C Integration Without JNI

Using `Linker.nativeLinker()`, `SymbolLookup.libraryLookup(path, arena)`, `FunctionDescriptor`, and `MethodHandle.invokeExact()`:
- No C header generation (`javah`), no `JNIEnv*`, no pinning/copying of Java heap arrays.
- Off-heap `MemorySegment` addresses pass **straight to C pointers** (`const float* restrict a`).
- In `native/panama_matrix.c`, `restrict` tells GCC 16.2.0 (`-O3 -march=native`) that arrays do not alias, unlocking AVX2 auto-vectorization and loop unrolling in `matmul_f32` (`i-p-j` cache-friendly loop order).

---

## 5. LMAX Disruptor & Zero-Allocation Tick Pipeline

- **Why Disruptor instead of `ArrayBlockingQueue`**: Lock-free sequence barriers, power-of-2 ring buffer, and **preallocated** mutable `MarketDataEvent` slots eliminate lock contention and per-tick allocations.
- **Integer symbol IDs** (`SymbolRegistry`): Strings are resolved once at setup; hot-path events carry only primitives (`int`, `double`, `long`, `int`, `long`).
- **32-byte off-heap tick record**: Exactly two records fit per 64-byte CPU cache line.
- **Single-pass fused pricing & Greeks (`calculatePriceAndGreeksInto`)**: Week 4 optimization eliminated the per-tick `GreeksResult` record allocation and cut redundant `log`/`exp`/`sqrt`/`normCdf` calls roughly in half — tripling burst throughput from **`536k ticks/s` to `1.66M ticks/s`** (`0.20 us` median compute-only latency).
- **Queue vs Compute latency**: Capturing `ingressNanos`, `pickupNanos`, and `doneNanos` proves that during unthrottled burst flooding, 99%+ of end-to-end time is **ring queueing**, while pure off-heap store + BS price + 4 Greeks takes **`~0.20 us` median (`~1.10 us` p95)**.
- **Backpressure policies**: `BLOCK` (zero loss, stalls producer), `DROP_NEW` (immediate drop + `LongAdder` counter), `RETRY_THEN_DROP` (bounded spin/yield then drop + count).

---

## 6. Generational ZGC on JDK 25

- **Critical version nuance**: JDK 21–23 enabled Generational ZGC with `-XX:+UseZGC -XX:+ZGenerational`. In **JDK 24+** (including **Temurin 25.0.3** here), Generational ZGC is the **only** ZGC mode and `-XX:+ZGenerational` was removed (passing it prints a warning). `GcConfig` and `scripts/run-zgc.*` detect the runtime JDK major version automatically.
- **What we actually measured** (rather than assuming marketing claims):
  - Under artificial heap churn (`~1.5 MiB/iter` transient + `64 KiB` retained), ZGC's STW pause phases in `-Xlog:gc,gc+phases=info` measured **`0.006 ms – 0.035 ms`**, whereas G1GC pauses reached **`3–4 ms`** and ParallelGC reached **`2–3 ms`**.
  - On the **pure off-heap** workload (`churn=false`), G1GC (`26.4M opts/s`) and ParallelGC (`25.8M opts/s`) slightly beat ZGC (`25.4M opts/s`) because ZGC's colored-pointer barriers still run even when almost no garbage exists.
  - On the **zero-allocation Disruptor pipeline** (`200k ticks`), **both** ZGC and G1GC reported **`0` pauses and `0` cycles**!

*Why this matters in a review:* Low-latency Java combines **two** strategies — (1) eliminate hot-path allocations (off-heap + fused primitive math + Disruptor) so GC rarely needs to run, and (2) choose Generational ZGC when remaining on-heap churn makes STW tail pauses unacceptable.
