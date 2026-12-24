# PanamaMatrix: Off-Heap Quantitative Pricing Engine

An off-heap quantitative option pricing engine built with Java 25, Foreign Function & Memory (FFM) API, Java Vector API (SIMD), native C, and LMAX Disruptor.

**Repository:** https://github.com/yagnesh747/panama-matrix

## Project Progress

- [x] **Week 1** — Off-heap memory manager (`Arena` / `MemorySegment`), analytical Black-Scholes pricer, scalar Monte Carlo engine, CLI, and JUnit 5 tests. See [WEEK1_REPORT.md](WEEK1_REPORT.md).
- [ ] **Week 2** — AVX2 SIMD vectorization (`FloatVector.SPECIES_256`), native C library via FFM API, vector/matrix ops, and JMH benchmarks.
- [ ] **Week 3** — LMAX Disruptor market data pipeline with off-heap tick storage, analytical/vectorized Greeks, and end-to-end latency profiling.

## Week 1 Quick Start

Requires Java 22+ (tested on Temurin `25.0.3+9-LTS`) and Maven 3.8+.

```bash
# Run Week 1 unit tests
mvn test

# Price a European option (Black-Scholes + Monte Carlo)
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
  -cp target/classes com.panamamatrix.Main price \
  --spot 100 --strike 100 --rate 0.05 --vol 0.2 --expiry 1.0 --type CALL --paths 1000000 --seed 42

# Check off-heap memory allocation & OS RAM guard
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED \
  -cp target/classes com.panamamatrix.Main memory-info --mb 64
```

## Week 1 Structure

- `com.panamamatrix.model` — `OptionType`, `OptionParams`, `PricingResult`
- `com.panamamatrix.memory` — `MemoryConfig`, `OffHeapMemoryManager`
- `com.panamamatrix.pricing` — `BlackScholesPricer`
- `com.panamamatrix.simulation` — `MonteCarloEngine`
- `com.panamamatrix.Main` — CLI entry point
