# Week 3 Report: Market Data Pipeline and Financial Greeks

**Milestone:** Week 3 (`Complete Week 3 - Market Data Pipeline and Financial Greeks`)

## Hardware & Software

- **OS**: Windows 11 (`10.0.26300.0`, amd64)
- **CPU**: 12th Gen Intel Core i5-12450H (12 logical processors; AVX2)
- **RAM**: 16,076.9 MiB total (`4,212.9 MiB` free at run time)
- **JDK**: Eclipse Temurin `25.0.3+9-LTS` (`jdk.incubator.vector@25.0.3`)
- **Libraries**: LMAX Disruptor `4.0.0`, JUnit Jupiter `5.11.4`, JMH `1.37`

## Deliverables

1. **Market Data Pipeline (`com.panamamatrix.marketdata` & `model`)**:
   - `SymbolRegistry`: bi-directional ticker-to-integer-ID mapping (`0..N-1`) to keep strings off the hot path.
   - `MarketDataEvent`: preallocated mutable Disruptor event with primitive fields (`symbolId`, `price`, `timestampNanos`, `volume`, `ingressNanos`).
   - `OffHeapTickStore`: power-of-2 circular ring backed by `OffHeapMemoryManager` (`Arena.ofShared()`), storing fixed 32-byte records (two ticks per 64-byte cache line).
   - `BackpressurePolicy`:
     - `BLOCK`: calls `ringBuffer.next()` (zero drops, producer waits when full).
     - `DROP_NEW`: calls `ringBuffer.tryNext()` (drops & counts immediately when full).
     - `RETRY_THEN_DROP`: bounded `onSpinWait()`/`yield()` retries before dropping & counting.
   - `MarketDataProducer`: publishes into preallocated events with atomic drop/publish counters (`LongAdder`).
   - `MarketDataConsumer`: single-threaded Disruptor `EventHandler` that stores each tick off-heap, prices the option, computes Greeks, updates primitive latest-state arrays, and records end-to-end latency.
   - `LatencyHistogram`: zero-allocation preallocated sample buffer computing min, mean, p50, p99, p99.9, and max latencies.
   - `MarketDataPipeline`: full lifecycle manager with graceful `disruptor.shutdown(5s)` + fallback `halt()` and deterministic off-heap `close()`.

2. **Financial Greeks (`GreeksCalculator`, `GreeksResult`)**:
   - Analytical scalar and AVX2-vectorized (`FloatVector.SPECIES_256` with scalar tail and fallback) Delta, Gamma, Vega, and Theta for European calls and puts.
   - Central finite-difference verification helper (`calculateFiniteDifference`).
   - Edge cases handled explicitly (`T == 0` and `sigma == 0`).

### Greek Units

| Greek | Formula | Unit Convention |
| --- | --- | --- |
| **Delta** | $\partial V / \partial S$ | Price change per `1.0` move in underlying spot (dimensionless) |
| **Gamma** | $\partial^2 V / \partial S^2$ | Delta change per `1.0` spot move |
| **Vega** | $\partial V / \partial \sigma$ | Price change per `1.00` (`100%`) volatility move (`vegaPerPercent()` = per `1%` vol) |
| **Theta (per year)** | $-\partial V / \partial T$ | Currency units per calendar year |
| **Theta (per day)** | $\text{Theta}_{\text{year}} / 365.0$ | Currency units per calendar day |

## Measured CLI Outputs

### Greeks Verification (`S=100, K=100, r=0.05, sigma=0.20, T=1.0`)

Command:

```powershell
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp `
  com.panamamatrix.Main greeks --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL
```

| Type | Greek | Analytical | Finite Difference | Abs Diff |
| --- | --- | ---: | ---: | ---: |
| CALL | Delta (`dV/dS`) | `0.636831` | `0.636831` | `8.599e-09` |
| CALL | Gamma (`d2V/dS2`) | `0.018762` | `0.018762` | `4.102e-10` |
| CALL | Vega (`per 1.00 vol`) | `37.524035` | `37.524034` | `3.045e-07` |
| CALL | Theta (`per year`) | `-6.414028` | `-6.414028` | `1.592e-10` |
| CALL | Theta (`per day/365`) | `-0.017573` | `-0.017573` | `4.361e-13` |
| PUT | Delta (`dV/dS`) | `-0.363169` | `-0.363169` | `8.599e-09` |
| PUT | Gamma (`d2V/dS2`) | `0.018762` | `0.018762` | `3.392e-10` |
| PUT | Vega (`per 1.00 vol`) | `37.524035` | `37.524034` | `3.045e-07` |
| PUT | Theta (`per year`) | `-1.657880` | `-1.657880` | `2.982e-10` |
| PUT | Theta (`per day/365`) | `-0.004542` | `-0.004542` | `8.171e-13` |

### End-to-End Pipeline (`200,000` ticks across 6 instruments: AAPL, MSFT, GOOG, NVDA, META, AMZN)

Commands:

```powershell
# Zero-drop blocking mode
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp `
  com.panamamatrix.Main pipeline --ticks 200000 --ring 16384 --store-cap 262144 --policy BLOCK --wait YIELDING --type CALL --seed 42

# Drop-new backpressure stress mode
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -cp $cp `
  com.panamamatrix.Main pipeline --ticks 200000 --ring 64 --store-cap 262144 --policy DROP_NEW --wait BLOCKING --type CALL --seed 42
```

| Policy / Ring / Wait | Published | Dropped | Processed | Off-Heap Stored | Elapsed | Throughput | min (us) | p50 (us) | p99 (us) | p99.9 (us) | max (us) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `BLOCK` / `16384` / `YIELDING` | `200,000` | `0` | `200,000` | `200,000` | `372.571 ms` | `536,811 ticks/s` | `2175.70` | `8512.80` | `125436.90` | `132075.50` | `132181.30` |
| `DROP_NEW` / `64` / `BLOCKING` | `6,360` | `193,640` | `6,360` | `6,360` | `187.411 ms` | `33,936 ticks/s` | `3.60` | `150.20` | `53188.10` | `58554.40` | `60607.30` |

*Latency note:* `ingressNanos` is captured **before** claiming a ring buffer slot, so measured latency includes honest end-to-end queueing wait during unthrottled burst flooding (plus cold-JVM warmup in single-shot runs). Under `DROP_NEW` with `ring=64`, min latency drops to `3.60 us` (`p50=150.20 us`) because events are never queued deep behind a full ring, at the cost of explicitly dropping and counting `193,640` excess ticks.

## Verification

Full JUnit 5 suite (`mvn -o test`): **32 tests run, 0 failures, 0 errors, 0 skipped** — including:
- `GreeksCalculatorTest` (4 tests: finite-difference parity, call-put Greek identities, vectorized tail/edge cases, `T=0`/`sigma=0`)
- `OffHeapTickStoreTest` (2 tests: 32-byte roundtrip, ring overwrite guard, power-of-2 check)
- `MarketDataPipelineTest` (2 tests: end-to-end zero-drop `BLOCK`, backpressure drop accounting `DROP_NEW`)
