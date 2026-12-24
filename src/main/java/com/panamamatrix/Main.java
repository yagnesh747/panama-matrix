package com.panamamatrix;

import com.panamamatrix.benchmark.PanamaMatrixBenchmarks;
import com.panamamatrix.gc.GcConfig;
import com.panamamatrix.gc.GcMonitor;
import com.panamamatrix.gc.GcWorkloadBenchmark;
import com.panamamatrix.marketdata.BackpressurePolicy;
import com.panamamatrix.marketdata.LatencyHistogram;
import com.panamamatrix.marketdata.MarketDataPipeline;
import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.ExecutionMode;
import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.PricingResult;
import com.panamamatrix.nativeinterop.NativeMathOps;
import com.panamamatrix.pricing.BlackScholesPricer;
import com.panamamatrix.pricing.GreeksCalculator;
import com.panamamatrix.pricing.PricingEngineService;
import com.panamamatrix.pricing.VectorizedPricingEngine;
import com.panamamatrix.web.DashboardServer;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * PanamaMatrix professional CLI entry point integrating Weeks 1–4:
 * off-heap memory, Black-Scholes, Monte Carlo, SIMD/Native C execution selection,
 * Greeks, Disruptor market data pipeline (with queue/compute/E2E latencies),
 * Generational ZGC monitoring, performance reporting, JMH benchmarks, and interactive shell.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        try {
            int exitCode = execute(args);
            if (exitCode != 0) {
                System.exit(exitCode);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            System.err.println("ERROR: " + e.getMessage());
            System.err.println("Run 'help' for usage information.");
            System.exit(2);
        } catch (RunnerException e) {
            System.err.println("BENCHMARK ERROR: " + e.getMessage());
            System.exit(3);
        } catch (IOException e) {
            System.err.println("I/O ERROR: " + e.getMessage());
            System.exit(4);
        }
    }

    /**
     * Testable CLI dispatcher returning an exit code (0 = success, non-zero = error).
     */
    public static int execute(String[] args) throws RunnerException, IOException {
        try (PricingEngineService engine = new PricingEngineService()) {
            engine.start();
            return dispatch(engine, args);
        }
    }

    static int dispatch(PricingEngineService engine, String[] args) throws RunnerException, IOException {
        String command = (args == null || args.length == 0) ? "info" : args[0].toLowerCase(Locale.ROOT);
        Map<String, String> flags = parseFlags(args == null ? new String[0] : args, (args == null || args.length == 0) ? 0 : 1);

        switch (command) {
            case "start" -> {
                engine.start();
                System.out.println("PanamaMatrix engine started (mode=" + engine.executionMode()
                        + ", GC=" + engine.gcSnapshot().collectorFamily() + ").");
            }
            case "stop" -> {
                engine.stop();
                System.out.println("PanamaMatrix engine stopped cleanly and off-heap memory released.");
            }
            case "status" -> printStatus(engine);
            case "configure" -> runConfigure(engine, flags);
            case "price" -> runPrice(engine, flags);
            case "greeks" -> runGreeks(engine, flags);
            case "pipeline" -> runPipeline(engine, flags);
            case "memory-info", "alloc" -> runMemoryInfo(engine, flags);
            case "gc-stats" -> runGcStats(engine);
            case "gc-bench" -> runGcBench(flags);
            case "bench" -> runBench(flags);
            case "report" -> runReport(engine, flags);
            case "info" -> runInfo();
            case "serve", "web", "dashboard" -> runServe(engine, flags);
            case "shell" -> runShell(engine);
            case "help", "--help", "-h" -> printHelp();
            default -> {
                System.err.println("Unknown command: " + command);
                printHelp();
                return 1;
            }
        }
        return 0;
    }

    private static void printStatus(PricingEngineService engine) {
        OptionParams p = engine.activeInstrument();
        GcMonitor.GcSnapshot gc = engine.gcSnapshot();
        System.out.println("=== PanamaMatrix Engine Status ===");
        System.out.println("Running         : " + engine.isRunning());
        System.out.println("Execution Mode  : " + engine.executionMode());
        System.out.printf("Instrument      : %s S=%.4f K=%.4f r=%.4f sigma=%.4f T=%.4f%n",
                p.type(), p.spot(), p.strike(), p.rate(), p.volatility(), p.timeToExpiry());
        System.out.printf("Monte Carlo     : paths=%,d seed=%d antithetic=%s%n",
                engine.mcPaths(), engine.mcSeed(), engine.mcAntithetic());
        System.out.printf("Off-Heap Buffer : %,d bytes%n", engine.allocatedOffHeapBytes());
        System.out.println("Active GC       : " + gc.collectorFamily());
    }

    private static void runConfigure(PricingEngineService engine, Map<String, String> flags) {
        if (flags.containsKey("mode")) {
            engine.setExecutionMode(ExecutionMode.parse(flags.get("mode")));
        }
        if (hasAny(flags, "spot", "strike", "rate", "vol", "expiry", "type")) {
            engine.configureInstrument(parseOptionParams(flags, engine.activeInstrument()));
        }
        if (hasAny(flags, "paths", "seed", "antithetic")) {
            int paths = getInt(flags, "paths", engine.mcPaths());
            long seed = getLong(flags, "seed", engine.mcSeed());
            boolean anti = getBoolean(flags, "antithetic", engine.mcAntithetic());
            engine.configureMonteCarlo(paths, seed, anti);
        }
        printStatus(engine);
    }

    private static void runPrice(PricingEngineService engine, Map<String, String> flags) {
        OptionParams params = parseOptionParams(flags, engine.activeInstrument());
        engine.configureInstrument(params);

        ExecutionMode mode = flags.containsKey("mode")
                ? ExecutionMode.parse(flags.get("mode"))
                : engine.executionMode();

        if (flags.containsKey("batch")) {
            int batchSize = getInt(flags, "batch", 65_536);
            long seed = getLong(flags, "seed", 42L);
            PricingEngineService.BatchPricingSummary s = engine.priceBatch(batchSize, params.type(), mode, seed);
            System.out.println("=== PanamaMatrix Batch Pricing ===");
            System.out.printf("Mode            : %s%n", s.mode());
            System.out.printf("Option Type     : %s%n", s.type());
            System.out.printf("Batch Size      : %,d%n", s.batchSize());
            System.out.printf("Elapsed         : %.3f ms%n", s.elapsedMillis());
            System.out.printf("Throughput      : %,.0f options/s%n", s.throughputOptionsPerSec());
            System.out.printf("Sample Price[0] : %.6f%n", s.sampleFirstPrice());
            System.out.printf("Max |Diff| vs BS: %.6e%n", s.maxAbsDiffVsScalar());
            return;
        }

        int paths = getInt(flags, "paths", engine.mcPaths());
        long seed = getLong(flags, "seed", engine.mcSeed());
        boolean antithetic = getBoolean(flags, "antithetic", engine.mcAntithetic());
        engine.configureMonteCarlo(paths, seed, antithetic);

        System.out.println("=== PanamaMatrix Pricing Engine ===");
        System.out.printf("Option: %s | S=%.4f K=%.4f r=%.4f sigma=%.4f T=%.4f | Mode=%s%n",
                params.type(), params.spot(), params.strike(), params.rate(), params.volatility(), params.timeToExpiry(), mode);

        printResult(engine.priceAnalytical());
        printResult(engine.priceMonteCarlo());
    }

    private static void runGreeks(PricingEngineService engine, Map<String, String> flags) {
        OptionParams params = parseOptionParams(flags, engine.activeInstrument());
        engine.configureInstrument(params);

        GreeksResult analytic = engine.calculateGreeks();
        GreeksResult fd = engine.calculateFiniteDifferenceGreeks();

        System.out.println("=== PanamaMatrix Greeks ===");
        System.out.printf("Option: %s | S=%.4f K=%.4f r=%.4f sigma=%.4f T=%.4f%n",
                params.type(), params.spot(), params.strike(), params.rate(), params.volatility(), params.timeToExpiry());
        System.out.printf("Price (BS)          : %.6f%n", BlackScholesPricer.price(params));
        System.out.println("Metric                Analytical       FiniteDiff       Diff");
        System.out.printf("Delta (dV/dS)       : %12.6f   %12.6f   %12.3e%n",
                analytic.delta(), fd.delta(), Math.abs(analytic.delta() - fd.delta()));
        System.out.printf("Gamma (d2V/dS2)     : %12.6f   %12.6f   %12.3e%n",
                analytic.gamma(), fd.gamma(), Math.abs(analytic.gamma() - fd.gamma()));
        System.out.printf("Vega (per 1.00 vol) : %12.6f   %12.6f   %12.3e%n",
                analytic.vega(), fd.vega(), Math.abs(analytic.vega() - fd.vega()));
        System.out.printf("Vega (per 1%% vol)   : %12.6f   %12.6f%n",
                analytic.vegaPerPercent(), fd.vegaPerPercent());
        System.out.printf("Theta (per year)    : %12.6f   %12.6f   %12.3e%n",
                analytic.thetaPerYear(), fd.thetaPerYear(), Math.abs(analytic.thetaPerYear() - fd.thetaPerYear()));
        System.out.printf("Theta (per day/365) : %12.6f   %12.6f   %12.3e%n",
                analytic.thetaPerDay(), fd.thetaPerDay(), Math.abs(analytic.thetaPerDay() - fd.thetaPerDay()));

        if (flags.containsKey("batch")) {
            int n = getInt(flags, "batch", 65_536);
            float[] s = new float[n], k = new float[n], r = new float[n], v = new float[n], t = new float[n];
            float[] d = new float[n], g = new float[n], vg = new float[n], ty = new float[n], td = new float[n];
            java.util.SplittableRandom rng = new java.util.SplittableRandom(getLong(flags, "seed", 42L));
            for (int i = 0; i < n; i++) {
                s[i] = (float) rng.nextDouble(70.0, 130.0);
                k[i] = (float) rng.nextDouble(70.0, 130.0);
                r[i] = (float) rng.nextDouble(0.0, 0.10);
                v[i] = (float) rng.nextDouble(0.05, 0.60);
                t[i] = (float) rng.nextDouble(0.10, 2.5);
            }
            long t0 = System.nanoTime();
            GreeksCalculator.calculateBatchVectorized(s, k, r, v, t, params.type(), d, g, vg, ty, td);
            long elapsed = System.nanoTime() - t0;
            System.out.printf("%nSIMD Batch Greeks (n=%,d): %.3f ms (%,.0f options/s)%n",
                    n, elapsed / 1_000_000.0, (n * 1_000_000_000.0) / Math.max(1L, elapsed));
        }
    }

    private static void runPipeline(PricingEngineService engine, Map<String, String> flags) {
        int ticks = getInt(flags, "ticks", 200_000);
        int ringSize = getInt(flags, "ring", 16_384);
        int storeCap = getInt(flags, "store-cap", 262_144);
        long seed = getLong(flags, "seed", 42L);
        OptionType type = OptionType.parse(flags.getOrDefault("type", "CALL"));
        BackpressurePolicy policy = parsePolicy(flags.getOrDefault("policy", "BLOCK"));
        String waitName = flags.getOrDefault("wait", "YIELDING");

        if (ticks <= 0) {
            throw new IllegalArgumentException("ticks must be > 0, got: " + ticks);
        }

        System.out.println("=== PanamaMatrix End-to-End Market Data Pipeline ===");
        System.out.printf("Ticks=%,d | Ring=%d | StoreCap=%d | Policy=%s | Wait=%s | OptionType=%s%n",
                ticks, ringSize, storeCap, policy, waitName, type);

        MarketDataPipeline.PipelineReport r = engine.runPipeline(
                ticks, ringSize, storeCap, policy, waitName, type, seed);

        System.out.printf("%nPublished       : %,d%n", r.publishedTicks());
        System.out.printf("Dropped         : %,d%n", r.droppedTicks());
        System.out.printf("Processed       : %,d%n", r.processedTicks());
        System.out.printf("Off-Heap Stored : %,d%n", r.offHeapTicksStored());
        System.out.printf("Elapsed         : %.3f ms%n", r.elapsedMillis());
        System.out.printf("Throughput      : %,.0f ticks/s%n", r.throughputTicksPerSec());

        printLatencyLine("Queue Wait (us) ", r.queueLatencySummary());
        printLatencyLine("Compute Only(us)", r.computeLatencySummary());
        printLatencyLine("End-to-End (us) ", r.latencySummary());

        var gc = r.gcDelta();
        System.out.printf("GC During Run   : pauses=%d (total=%dms, max=%.1fms) | cycles=%d (%dms)%n",
                gc.pauseCount(), gc.pauseTotalMillis(), gc.maxObservedPauseMillis(),
                gc.cycleCount(), gc.cycleTotalMillis());

        System.out.println("\nFinal Instrument Snapshots:");
        System.out.println("Symbol   Spot        Price      Delta      Gamma      Vega       Theta/day");
        for (var s : r.snapshots()) {
            System.out.printf("%-7s  %9.4f  %9.4f  %9.5f  %9.6f  %9.4f  %9.5f%n",
                    s.symbol(), s.lastSpot(), s.optionPrice(), s.delta(), s.gamma(), s.vega(), s.thetaPerDay());
        }
    }

    private static void printLatencyLine(String label, LatencyHistogram.Summary lat) {
        System.out.printf("%s: min=%.2f | mean=%.2f | p50=%.2f | p95=%.2f | p99=%.2f | p99.9=%.2f | max=%.2f%n",
                label, lat.minMicros(), lat.meanMicros(), lat.p50Micros(),
                lat.p95Micros(), lat.p99Micros(), lat.p999Micros(), lat.maxMicros());
    }

    private static void runGcStats(PricingEngineService engine) {
        GcMonitor.GcSnapshot s = engine.gcSnapshot();
        int jdk = GcConfig.runtimeMajorVersion();
        System.out.println("=== PanamaMatrix JVM & GC Statistics ===");
        System.out.println("JDK Version         : " + System.getProperty("java.version") + " (major=" + jdk + ")");
        System.out.println("Collector Family    : " + s.collectorFamily());
        System.out.println("Generational ZGC    : " + s.generationalZgcActive());
        System.out.printf("Heap Used/Comm/Max  : %.1f / %.1f / %.1f MiB%n",
                s.heapUsedMiB(), s.heapCommittedMiB(), s.heapMaxMiB());
        System.out.printf("Non-Heap Used       : %.1f MiB%n", s.nonHeapUsedMiB());
        System.out.printf("Total GC Pauses     : %d (%d ms)%n", s.totalGcPauseCount(), s.totalGcPauseMillis());
        System.out.printf("Total GC Cycles     : %d (%d ms)%n", s.totalGcCycleCount(), s.totalGcCycleMillis());
        System.out.println("\nCollector Beans:");
        for (var b : s.beans()) {
            System.out.printf("  %-24s count=%d  time=%d ms%n", b.name(), b.count(), b.timeMillis());
        }
        System.out.println("\nMemory Pools:");
        for (var p : s.pools()) {
            System.out.printf("  %-30s %-8s used=%7.1f MiB  committed=%7.1f MiB%n",
                    p.name(), p.type(), p.usedMiB(), p.committedMiB());
        }
        System.out.println("\nRecommended Generational ZGC flags (JDK " + jdk + "):");
        System.out.println("  " + String.join(" ", GcConfig.recommendedZgcFlags(512)));
    }

    private static void runGcBench(Map<String, String> flags) {
        int iterations = getInt(flags, "iterations", 600);
        int batchSize = getInt(flags, "batch", 16_384);
        boolean churn = getBoolean(flags, "churn", true);
        System.out.println("=== PanamaMatrix GC Workload Benchmark ===");
        GcWorkloadBenchmark.run(iterations, batchSize, churn);
    }

    private static void runBench(Map<String, String> flags) throws RunnerException {
        String include = flags.getOrDefault("include", ".*");
        int forks = getInt(flags, "forks", 1);
        int warmup = getInt(flags, "warmup", 2);
        int meas = getInt(flags, "measurement", 4);
        String resultFile = flags.getOrDefault("out", "");

        if (!NativeMathOps.isAvailable() && include.equals(".*")) {
            System.err.println("WARNING: Native C library not loaded (" + NativeMathOps.statusSummary()
                    + "). Excluding NativeC benchmarks.");
            include = "^(?!.*NativeC).*$";
        }

        OptionsBuilder builder = (OptionsBuilder) new OptionsBuilder()
                .include(PanamaMatrixBenchmarks.class.getSimpleName() + "\\." + include)
                .forks(forks)
                .warmupIterations(warmup)
                .measurementIterations(meas)
                .jvmArgsAppend("--add-modules", "jdk.incubator.vector", "--enable-native-access=ALL-UNNAMED");

        if (!resultFile.isBlank()) {
            builder.result(resultFile);
        }
        Options opt = builder.build();
        new Runner(opt).run();
    }

    private static void runReport(PricingEngineService engine, Map<String, String> flags) throws IOException {
        String outFile = flags.getOrDefault("out", "");
        GcMonitor.GcSnapshot gc = engine.gcSnapshot();
        int batch = getInt(flags, "batch", 65_536);

        StringBuilder sb = new StringBuilder();
        sb.append("# PanamaMatrix Live Performance Snapshot\n\n");
        sb.append("- **Java**: ").append(System.getProperty("java.version")).append(" (").append(System.getProperty("java.vendor")).append(")\n");
        sb.append("- **OS**: ").append(System.getProperty("os.name")).append(" ").append(System.getProperty("os.arch")).append('\n');
        sb.append("- **Logical Cores**: ").append(Runtime.getRuntime().availableProcessors()).append('\n');
        sb.append("- **Vector API**: ").append(VectorizedPricingEngine.preferredVectorBitSize())
                .append(" bits (SIMD-256=").append(VectorizedPricingEngine.isSimd256Supported()).append(")\n");
        sb.append("- **Native C Library**: ").append(NativeMathOps.statusSummary()).append('\n');
        sb.append("- **Active GC**: ").append(gc.collectorFamily())
                .append(" (heapMax=").append(String.format(Locale.ROOT, "%.0f", gc.heapMaxMiB())).append(" MiB)\n\n");

        sb.append("## Batch Black-Scholes Comparison (n=").append(batch).append(")\n\n");
        sb.append("| Mode | Elapsed (ms) | Throughput (opts/s) | Max |Diff| vs Scalar |\n");
        sb.append("| --- | ---: | ---: | ---: |\n");
        for (ExecutionMode m : ExecutionMode.values()) {
            if (m == ExecutionMode.NATIVE_C && !NativeMathOps.isAvailable()) {
                sb.append("| NATIVE_C | unavailable | unavailable | — |\n");
                continue;
            }
            var s = engine.priceBatch(batch, OptionType.CALL, m, 42L);
            sb.append(String.format(Locale.ROOT, "| %s | %.3f | %,.0f | %.3e |\n",
                    s.mode(), s.elapsedMillis(), s.throughputOptionsPerSec(), s.maxAbsDiffVsScalar()));
        }

        String text = sb.toString();
        System.out.print(text);
        if (!outFile.isBlank()) {
            Path path = Path.of(outFile);
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, text, StandardCharsets.UTF_8);
            System.out.println("\nReport written to: " + path.toAbsolutePath());
        }
    }

    private static void runInfo() {
        GcMonitor.GcSnapshot gc = GcMonitor.capture();
        System.out.println("=== PanamaMatrix Environment Info ===");
        System.out.println("Java Version        : " + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")");
        System.out.println("OS                  : " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        System.out.println("Available Cores     : " + Runtime.getRuntime().availableProcessors());
        System.out.printf("Total Physical RAM  : %.1f MiB%n",
                OffHeapMemoryManager.queryTotalPhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.printf("Free Physical RAM   : %.1f MiB%n",
                OffHeapMemoryManager.queryAvailablePhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.println("Active GC           : " + gc.collectorFamily()
                + " (generationalZgc=" + gc.generationalZgcActive() + ")");
        System.out.println("Vector API BitSize  : " + VectorizedPricingEngine.preferredVectorBitSize() + " bits");
        System.out.println("SIMD-256 Supported  : " + VectorizedPricingEngine.isSimd256Supported()
                + " (" + VectorizedPricingEngine.laneCount() + " float lanes)");
        System.out.println("Native C Library    : " + NativeMathOps.statusSummary());
    }

    private static void runMemoryInfo(PricingEngineService engine, Map<String, String> flags) {
        long mb = getLong(flags, "mb", 16L);
        boolean shared = getBoolean(flags, "shared", false);
        boolean optInLarge = getBoolean(flags, "allow-large", false);
        if (mb <= 0L) {
            throw new IllegalArgumentException("mb must be > 0, got: " + mb);
        }
        long bytes = mb * MemoryConfig.ONE_MIB;

        System.out.println("=== PanamaMatrix Off-Heap Memory Diagnostics ===");
        System.out.printf("Total Physical RAM : %.1f MiB%n",
                OffHeapMemoryManager.queryTotalPhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.printf("Free Physical RAM  : %.1f MiB%n",
                OffHeapMemoryManager.queryAvailablePhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.printf("Requested Buffer   : %d MiB (shared=%s, allowLarge=%s)%n", mb, shared, optInLarge);

        OffHeapMemoryManager mgr = engine.allocateOffHeap(bytes, shared, optInLarge);
        mgr.setDouble(0, 123.456);
        mgr.setFloat(4, 78.5f);
        System.out.printf("Allocated OK       : %,d bytes (floatCap=%,d, doubleCap=%,d)%n",
                mgr.capacityBytes(), mgr.floatCapacity(), mgr.doubleCapacity());
        System.out.printf("Sanity Readback    : double[0]=%.3f, float[4]=%.1f%n",
                mgr.getDouble(0), mgr.getFloat(4));
        System.out.println("Buffer managed by engine lifecycle (released cleanly on stop/exit).");
    }

    private static void runServe(PricingEngineService engine, Map<String, String> flags) throws IOException {
        int port = getInt(flags, "port", 8080);
        try (DashboardServer server = new DashboardServer(engine, port)) {
            server.start();
            System.out.println("=== PanamaMatrix Localhost Dashboard ===");
            System.out.println("Listening on : " + server.url());
            System.out.println("Active GC    : " + engine.gcSnapshot().collectorFamily());
            System.out.println("Native C Lib : " + NativeMathOps.statusSummary());
            System.out.println("Press Ctrl+C to stop.");
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(latch::countDown, "panama-web-shutdown"));
            try {
                latch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        System.out.println("Dashboard server stopped cleanly.");
    }

    private static void runShell(PricingEngineService engine) throws IOException {
        System.out.println("PanamaMatrix Interactive Shell (type 'help' for commands, 'exit' to quit).");
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        while (true) {
            System.out.print("panama> ");
            String line = reader.readLine();
            if (line == null) {
                break;
            }
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equalsIgnoreCase("exit") || line.equalsIgnoreCase("quit")) {
                break;
            }
            String[] tokens = tokenize(line);
            try {
                dispatch(engine, tokens);
            } catch (Exception e) {
                System.err.println("ERROR: " + e.getMessage());
            }
        }
        System.out.println("Exiting PanamaMatrix shell.");
    }

    private static String[] tokenize(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
            } else if (Character.isWhitespace(ch) && !inQuotes) {
                if (!cur.isEmpty()) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(ch);
            }
        }
        if (!cur.isEmpty()) {
            out.add(cur.toString());
        }
        return out.toArray(String[]::new);
    }

    private static OptionParams parseOptionParams(Map<String, String> flags, OptionParams defaults) {
        return new OptionParams(
                getDouble(flags, "spot", defaults.spot()),
                getDouble(flags, "strike", defaults.strike()),
                getDouble(flags, "rate", defaults.rate()),
                getDouble(flags, "vol", defaults.volatility()),
                getDouble(flags, "expiry", defaults.timeToExpiry()),
                flags.containsKey("type") ? OptionType.parse(flags.get("type")) : defaults.type()
        );
    }

    private static BackpressurePolicy parsePolicy(String raw) {
        try {
            return BackpressurePolicy.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid backpressure policy: " + raw + " (expected BLOCK, DROP_NEW, or RETRY_THEN_DROP)");
        }
    }

    private static void printResult(PricingResult r) {
        System.out.printf("%n[%s]%n", r.method());
        System.out.printf("  Price          : %.6f%n", r.price());
        System.out.printf("  Reference (BS) : %.6f%n", r.referencePrice());
        System.out.printf("  Abs Error      : %.6e%n", r.absoluteError());
        System.out.printf("  Std Error      : %.6e%n", r.standardError());
        System.out.printf("  Error / SE     : %.3f sigma%n", r.zScore());
        System.out.printf("  Paths          : %,d%n", r.paths());
        System.out.printf("  Elapsed        : %.3f ms%n", r.elapsedMillis());
        System.out.printf("  Throughput     : %,.0f paths/s%n", r.throughputPerSecond());
    }

    private static void printHelp() {
        System.out.println("""
                PanamaMatrix CLI
                Usage:
                  start | stop | status
                  configure [--spot S] [--strike K] [--rate r] [--vol v] [--expiry T] [--type CALL|PUT]
                            [--paths N] [--seed S] [--antithetic true|false] [--mode SCALAR|SIMD|NATIVE_C]
                  price [--spot 100] [--strike 100] [--rate 0.05] [--vol 0.2] [--expiry 1.0]
                        [--type CALL|PUT] [--paths 1000000] [--seed 42] [--antithetic true|false]
                        [--mode SCALAR|SIMD|NATIVE_C] [--batch N]
                  greeks [--spot 100] [--strike 100] [--rate 0.05] [--vol 0.2] [--expiry 1.0]
                         [--type CALL|PUT] [--batch N]
                  pipeline [--ticks 200000] [--ring 16384] [--store-cap 262144]
                           [--policy BLOCK|DROP_NEW|RETRY_THEN_DROP] [--wait BLOCKING|YIELDING|BUSY_SPIN]
                           [--type CALL|PUT] [--seed 42]
                  memory-info [--mb 16] [--shared false] [--allow-large false]
                  gc-stats
                  gc-bench [--iterations 600] [--batch 16384] [--churn true|false]
                  bench [--include .*] [--forks 1] [--warmup 2] [--measurement 4] [--out file.csv]
                  report [--batch 65536] [--out path.md]
                  info
                  serve [--port 8080]
                  shell
                  help
                """);
    }

    private static Map<String, String> parseFlags(String[] args, int startIdx) {
        Map<String, String> map = new HashMap<>();
        for (int i = startIdx; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("--")) {
                String key = arg.substring(2).toLowerCase(Locale.ROOT);
                int eq = key.indexOf('=');
                if (eq >= 0) {
                    map.put(key.substring(0, eq), key.substring(eq + 1));
                } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                    map.put(key, args[++i]);
                } else {
                    map.put(key, "true");
                }
            }
        }
        return map;
    }

    private static boolean hasAny(Map<String, String> flags, String... keys) {
        for (String k : keys) {
            if (flags.containsKey(k)) return true;
        }
        return false;
    }

    private static double getDouble(Map<String, String> flags, String key, double def) {
        if (!flags.containsKey(key)) return def;
        try {
            return Double.parseDouble(flags.get(key));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid number for --" + key + ": " + flags.get(key));
        }
    }

    private static int getInt(Map<String, String> flags, String key, int def) {
        if (!flags.containsKey(key)) return def;
        try {
            return Integer.parseInt(flags.get(key));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for --" + key + ": " + flags.get(key));
        }
    }

    private static long getLong(Map<String, String> flags, String key, long def) {
        if (!flags.containsKey(key)) return def;
        try {
            return Long.parseLong(flags.get(key));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for --" + key + ": " + flags.get(key));
        }
    }

    private static boolean getBoolean(Map<String, String> flags, String key, boolean def) {
        if (!flags.containsKey(key)) return def;
        String val = flags.get(key).trim().toLowerCase(Locale.ROOT);
        return switch (val) {
            case "true", "1", "yes" -> true;
            case "false", "0", "no" -> false;
            default -> throw new IllegalArgumentException("Invalid boolean for --" + key + ": " + flags.get(key));
        };
    }
}
