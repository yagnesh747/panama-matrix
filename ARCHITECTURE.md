# PanamaMatrix Architecture

PanamaMatrix is an off-heap quantitative pricing engine designed for low-latency market data ingestion, deterministic native memory management, SIMD vectorization, and zero-JNI C interoperability on Java 25.

## System Overview

```mermaid
flowchart LR
    subgraph Feed["Market Data Layer"]
        P["MarketDataProducer<br/>(int symbolId, primitive fields)"]
        RB["LMAX Disruptor RingBuffer<br/>(Preallocated MarketDataEvent)"]
        C["MarketDataConsumer<br/>(Single-threaded EventHandler)"]
    end

    subgraph Memory["Off-Heap Memory (FFM API)"]
        AM["OffHeapMemoryManager<br/>(Arena.ofConfined / Arena.ofShared)"]
        TS["OffHeapTickStore<br/>(32-byte records, power-of-2 ring)"]
    end

    subgraph Compute["Pricing & Vector Compute"]
        BS["BlackScholesPricer<br/>(Double-precision analytical)"]
        MC["MonteCarloEngine<br/>(Seeded GBM + Antithetic)"]
        VEC["VectorizedPricingEngine<br/>(FloatVector.SPECIES_256 + tail)"]
        GK["GreeksCalculator<br/>(Scalar + SIMD + Finite Diff)"]
        OPS["VectorOps<br/>(Scalar / AVX2 FMA)"]
    end

    subgraph Native["Native C Layer (No JNI)"]
        FFM["NativeLibraryLoader & NativeMathOps<br/>(Linker, SymbolLookup, MethodHandle)"]
        LIB["panama_matrix.dll / .so / .dylib<br/>(vec_add, vec_mul, matmul, bs_batch)"]
    end

    subgraph Runtime["Week 4 Runtime & Observability"]
        SVC["PricingEngineService<br/>(Unified lifecycle & ExecutionMode)"]
        GC["GcConfig & GcMonitor<br/>(Generational ZGC, JMX deltas)"]
    end

    P -->|"BLOCK / DROP_NEW / RETRY_THEN_DROP"| RB
    RB --> C
    C -->|"32B aligned write"| TS
    TS --> AM
    C -->|"fused zero-alloc pass"| GK
    C -.-> BS
    VEC --> AM
    OPS --> AM
    FFM -->|"zero-copy MemorySegment pointer"| LIB
    OPS -.->|"benchmark comparison"| FFM
    SVC --> AM
    SVC --> RB
    SVC --> VEC
    SVC --> FFM
    SVC --> GC
```

## Package Layout

| Package | Key Classes | Responsibility |
| --- | --- | --- |
| `com.panamamatrix.model` | `OptionType`, `OptionParams`, `PricingResult`, `GreeksResult`, `MarketTick`, `SymbolRegistry`, `ExecutionMode` | Validated immutable domain records, execution backend enum, and compact symbol-to-ID registry. |
| `com.panamamatrix.memory` | `MemoryConfig`, `OffHeapMemoryManager` | Contiguous 64-byte aligned FFM `Arena`/`MemorySegment` management up to 2 GiB (opt-in + RAM guard). |
| `com.panamamatrix.pricing` | `BlackScholesPricer`, `VectorizedPricingEngine`, `GreeksCalculator`, `PricingEngineService` | Analytical BS, SIMD `FloatVector.SPECIES_256` batch pricing, analytical/FD/SIMD/fused Greeks, unified engine facade. |
| `com.panamamatrix.simulation` | `MonteCarloEngine` | Scalar GBM Monte Carlo with `double` accumulation, Box-Muller, optional antithetic pairs. |
| `com.panamamatrix.nativeinterop` | `NativeLibraryLoader`, `NativeMathOps` | FFM downcall bindings (`Linker`, `SymbolLookup`, `FunctionDescriptor`, `MethodHandle`). |
| `com.panamamatrix.marketdata` | `MarketDataEvent`, `MarketDataProducer`, `MarketDataConsumer`, `MarketDataPipeline`, `OffHeapTickStore`, `BackpressurePolicy`, `LatencyHistogram` | Disruptor ingestion pipeline, off-heap 32-byte tick ring, backpressure drop counting, separated queue/compute/E2E percentiles (`p50`/`p95`/`p99`/`p99.9`). |
| `com.panamamatrix.gc` | `GcConfig`, `GcMonitor`, `GcWorkloadBenchmark` | JDK-version-aware Generational ZGC flags, JMX pause/cycle monitoring, controlled multi-collector benchmark. |
| `com.panamamatrix.benchmark` | `VectorOps`, `PanamaMatrixBenchmarks` | Scalar/SIMD vector & matrix kernels and JMH microbenchmark suite. |
| `com.panamamatrix` | `Main` | Professional CLI dispatcher + interactive shell (`start`, `stop`, `status`, `configure`, `price`, `greeks`, `pipeline`, `memory-info`, `gc-stats`, `gc-bench`, `bench`, `report`, `info`, `shell`). |

## Memory Confinement & Safety Model

```mermaid
flowchart TD
    A["MemoryConfig"] -->|"sharedAcrossThreads = false"| B["Arena.ofConfined()"]
    A -->|"sharedAcrossThreads = true"| C["Arena.ofShared()"]
    B --> D["Single-thread JMH / batch compute<br/>(throws WrongThreadException on misuse)"]
    C --> E["OffHeapTickStore<br/>(Disruptor consumer writes, reporter reads)"]
    A --> F{"capacityBytes > 256 MiB?"}
    F -->|No| G["Check OS free RAM >= req + 256 MiB"]
    F -->|Yes| H{"allowLargeAllocation == true<br/>and <= 2 GiB?"}
    H -->|Yes| G
    H -->|No| I["Throw IllegalArgumentException"]
```

- All byte offsets use `long` to avoid signed 32-bit integer overflow near the 2 GiB cap (`536,870,912` floats).
- Base allocations are **64-byte aligned** (cache-line width and twice AVX2 register width).
- `OffHeapMemoryManager.close()` is idempotent and guards subsequent reads/writes via an `AtomicBoolean`.

## Off-Heap Tick Record Layout (32 bytes)

Two records fit cleanly in a single 64-byte CPU cache line:

```text
Offset  Size  Type    Field
+0      4B    int     symbolId
+4      4B    int     volume
+8      8B    double  price
+16     8B    long    timestampNanos
+24     8B    long    ingressNanos
```

## Backpressure & Latency Flow

```mermaid
sequenceDiagram
    participant Prod as MarketDataProducer
    participant Ring as Disruptor RingBuffer
    participant Cons as MarketDataConsumer
    participant Store as OffHeapTickStore
    participant Hist as LatencyHistogram

    Prod->>Prod: record ingressNanos = System.nanoTime()
    alt policy == BLOCK
        Prod->>Ring: next() (waits for free slot)
    else policy == DROP_NEW
        Prod->>Ring: tryNext() (drops & counts on full)
    else policy == RETRY_THEN_DROP
        Prod->>Ring: retry tryNext() w/ onSpinWait + yield
    end
    Prod->>Ring: populate preallocated MarketDataEvent & publish(seq)
    Ring->>Cons: onEvent(event, seq, endOfBatch)
    Cons->>Store: write 32B record off-heap
    Cons->>Cons: BlackScholesPricer.price + GreeksCalculator.calculate
    Cons->>Hist: record(System.nanoTime() - ingressNanos)
```

## Key Design Decisions

1. **Zero JNI**: Native C kernels are called purely through Java's finalized Foreign Function & Memory (FFM) API.
2. **Branchless SIMD Edge Handling**: `VectorizedPricingEngine` uses `VectorMask` blending so `T == 0` and `sigma == 0` lanes inside an 8-lane vector never divide by zero or emit `NaN`.
3. **Explicit Precision Separation**: Analytical BS and Monte Carlo accumulation use `double`; SIMD kernels and C comparison kernels use `float32` (8 lanes per 256-bit AVX2 register) with documented numerical tolerances.
4. **Zero Allocation on Hot Path**: Preallocated Disruptor events, compact `int symbolId`, primitive consumer state arrays, and preallocated `LatencyHistogram` sample buffer avoid GC pressure during tick bursts.
