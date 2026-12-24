# Week 4 Report: Generational ZGC, Optimization, and Final Integration

**Milestone:** Week 4 (`Complete Week 4 - Generational ZGC and Final CLI Integration`)

## Hardware & JDK Compatibility Finding

- **OS**: Windows 11 (`10.0.26300.0`, amd64)
- **CPU**: 12th Gen Intel Core i5-12450H (12 logical processors; AVX2, hybrid P/E cores)
- **RAM**: 16,076.9 MiB total
- **JDK**: Eclipse Temurin `25.0.3+9-LTS`
- **Important JDK 25 Flag Behavior**: Verified directly with `java -XX:+UseZGC -XX:+ZGenerational -version`:
  ```text
  OpenJDK 64-Bit Server VM warning: Ignoring option ZGenerational; support was removed in 24.0
  ```
  Therefore, Generational ZGC is enabled on JDK 24/25 with **`-XX:+UseZGC`** (no deprecated flag). `GcConfig` and `scripts/run-zgc.{ps1,sh}` auto-detect the JDK major version to add `-XX:+ZGenerational` only on JDK 21–23.

## Deliverables

1. **Generational ZGC Package (`com.panamamatrix.gc`)**:
   - `GcConfig`: JDK-version-aware startup flag generator (`-XX:+UseZGC`, `-Xms`/`-Xmx`, `-XX:+AlwaysPreTouch`, Vector/FFM flags, optional `-Xlog:gc*`).
   - `GcMonitor`: JMX `GarbageCollectorMXBean` + notification listener distinguishing ZGC pause beans from concurrent cycle beans, and correctly capturing G1GC/ParallelGC STW pauses.
   - `GcWorkloadBenchmark`: reproducible multi-collector, multi-heap harness measuring elapsed time, options/sec, p50/p95/p99/max iteration latency, pause counts, total pause ms, max/p99 pause ms, and cycles.
2. **Launcher Scripts**: `scripts/run-zgc.ps1` (Windows) and `scripts/run-zgc.sh` (Linux/macOS), with offline `.m2` fallback in PowerShell.
3. **Hot-Path Optimizations**:
   - **Fused zero-allocation pricing + Greeks** (`GreeksCalculator.calculatePriceAndGreeksInto`): reuses `d1`, `d2`, `sqrtT`, `discountFactor`, `normCdf` in one pass and writes directly into primitive arrays — eliminates per-tick `GreeksResult` allocation and halves transcendental math.
   - **Direct `MemorySegment` writes in `OffHeapTickStore`**: caches the segment reference and performs a single open-check per 32-byte record instead of five redundant checks.
   - **Separated Latency Instrumentation**: `MarketDataConsumer` & `LatencyHistogram` now report **p95** plus separate **Queue Wait**, **Compute Only**, and **End-to-End** distributions, along with per-run **GC deltas**.
4. **Unified Engine Facade (`PricingEngineService`)** & `ExecutionMode` (`SCALAR`, `SIMD`, `NATIVE_C`).
5. **Professional CLI (`Main.java`)**: `start`, `stop`, `status`, `configure`, `price` (single/MC or `--batch --mode`), `greeks` (single or `--batch`), `pipeline`, `memory-info`/`alloc`, `gc-stats`, `gc-bench`, `bench`, `report --out`, `info`, `shell` (interactive REPL), `help`, with strict validation and clear non-zero exit codes.

## Optimization Impact (Week 3 → Week 4, 200k ticks, `BLOCK`, `ring=16384`, `YIELDING`)

| Metric | Week 3 (Separate Price + Greeks) | Week 4 (Fused Zero-Alloc + Direct Segment) | Change |
| --- | ---: | ---: | --- |
| Elapsed (`200k` ticks) | `372.571 ms` | `120.195 ms` (ZGC) / `118.823 ms` (G1GC) | **3.10× faster** |
| Throughput | `536,811 ticks/s` | **`1,663,968 ticks/s`** (ZGC) / **`1,683,173 ticks/s`** (G1GC) | **3.10× higher** |
| End-to-End p50 | `8,512.80 us` | `2,257.50 us` (ZGC) / `1,659.90 us` (G1GC) | **3.8×–5.1× lower** |
| End-to-End p99 | `125,436.90 us` | `35,969.10 us` (ZGC) / `35,929.90 us` (G1GC) | **3.5× lower** |
| Compute-Only p50 / p95 / p99 | *(not split)* | **`0.20 / 1.10 / 3.00 us`** (ZGC) | Isolated cleanly |
| GC During Pipeline Run | *(not tracked)* | **`0` pauses, `0` cycles** (both ZGC & G1GC) | Zero hot-path churn |

*Under `DROP_NEW` (`ring=64`, `BLOCKING`, ZGC)*: `17,878` published, `182,122` dropped (counted), `182,014 ticks/s`, Queue p50=`84.00 us`, Compute p50=`1.60 us`, End-to-End p50=`85.70 us`, `0` GC pauses.

## Measured GC Matrix (`600` iterations × `16,384` options, `-XX:+AlwaysPreTouch`)

### With On-Heap Churn (`~1.5 MiB/iter` transient + `64 KiB` retained ring)

| Collector | Heap | Elapsed (ms) | Opts/s | Iter p50/p95/p99 (ms) | Pauses | Total Pause | Max / p99 Pause (JMX) | Cycles (ms) |
| --- | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: |
| Generational ZGC | `256 MiB` | `512.5` | `19,182,470` | `0.284 / 3.634 / 6.820` | `33` | `0 ms` | `0.0 / 0.0 ms` | `11` (`46 ms`) |
| Generational ZGC | `512 MiB` | `484.1` | `20,308,113` | `0.329 / 3.194 / 4.554` | `20` | `0 ms` | `0.0 / 0.0 ms` | `6` (`47 ms`) |
| Generational ZGC | `1024 MiB` | `486.9` | `20,188,010` | `0.307 / 3.304 / 4.852` | `16` | `0 ms` | `0.0 / 0.0 ms` | `4` (`54 ms`) |
| G1GC | `256 MiB` | `529.6` | `18,562,095` | `0.329 / 3.438 / 5.879` | `10` | `20 ms` | `3.0 / 3.0 ms` | `10` (`20 ms`) |
| G1GC | `512 MiB` | `476.1` | `20,647,377` | `0.292 / 3.205 / 4.519` | `5` | `14 ms` | `4.0 / 4.0 ms` | `5` (`14 ms`) |
| G1GC | `1024 MiB` | `498.2` | `19,732,302` | `0.279 / 3.436 / 5.488` | `3` | `9 ms` | `3.0 / 3.0 ms` | `3` (`9 ms`) |
| ParallelGC | `256 MiB` (`252` actual) | `526.9` | `18,658,797` | `0.406 / 3.119 / 5.208` | `19` | `18 ms` | `2.0 / 2.0 ms` | `19` (`18 ms`) |
| ParallelGC | `512 MiB` (`499` actual) | `473.4` | `20,763,416` | `0.333 / 2.742 / 6.050` | `11` | `17 ms` | `2.0 / 2.0 ms` | `11` (`17 ms`) |
| ParallelGC | `1024 MiB` (`996` actual) | `452.8` | `21,710,415` | `0.319 / 2.987 / 3.779` | `6` | `14 ms` | `3.0 / 3.0 ms` | `6` (`14 ms`) |

### Pure Off-Heap (`churn=false`, `512 MiB` heap)

| Collector | Elapsed (ms) | Opts/s | Iter p50/p95/p99 (ms) | Pauses | Total Pause | Max Pause (JMX) | Cycles (ms) |
| --- | ---: | ---: | --- | ---: | ---: | ---: | ---: |
| Generational ZGC | `387.2` | `25,386,128` | `0.121 / 3.512 / 4.933` | `8` | `0 ms` | `0.0 ms` | `2` (`18 ms`) |
| G1GC | `372.5` | `26,388,345` | `0.177 / 2.774 / 5.171` | `2` | `4 ms` | `2.0 ms` | `2` (`4 ms`) |
| ParallelGC | `381.2` | `25,789,749` | `0.149 / 2.905 / 4.153` | `4` | `6 ms` | `2.0 ms` | `4` (`6 ms`) |

### Actual Generational ZGC Sub-Millisecond Pause Lines (`-Xlog:gc,gc+phases=info`, `512m`, `churn=true`)

JMX rounds sub-millisecond durations to integer milliseconds (`0 ms`). Unified GC logging captures the true durations:

```text
[2026-12-24T09:48:10.184+0530][0.547s][info][gc,phases] GC(0) Y: Pause Mark Start (Major) 0.019ms
[2026-12-24T09:48:10.187+0530][0.551s][info][gc,phases] GC(0) Y: Pause Mark End 0.029ms
[2026-12-24T09:48:10.188+0530][0.552s][info][gc,phases] GC(0) Y: Pause Relocate Start 0.013ms
[2026-12-24T09:48:10.189+0530][0.553s][info][gc,phases] GC(0) O: Pause Mark End 0.023ms
[2026-12-24T09:48:10.192+0530][0.556s][info][gc,phases] GC(0) O: Pause Relocate Start 0.024ms
[2026-12-24T09:48:10.246+0530][0.610s][info][gc,phases] GC(1) Y: Pause Relocate Start 0.006ms
[2026-12-24T09:48:10.453+0530][0.817s][info][gc,phases] GC(2) Y: Pause Mark Start (Major) 0.035ms
```

All observed ZGC pauses in this sample were **`0.006 ms – 0.035 ms`** (`6–35 us`), compared with `2.0–4.0 ms` max STW pauses for G1GC and ParallelGC. (This is **observed** behavior on this workload and machine, not a hard real-time guarantee.)

## Verification

Command: `mvn -o clean test`

Result: **40 tests run, 0 failures, 0 errors, 0 skipped** across 12 test classes.
