package com.panamamatrix;

import com.panamamatrix.benchmark.PanamaMatrixBenchmarks;
import com.panamamatrix.benchmark.VectorOps;
import com.panamamatrix.marketdata.BackpressurePolicy;
import com.panamamatrix.marketdata.MarketDataPipeline;
import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.PricingResult;
import com.panamamatrix.model.SymbolRegistry;
import com.panamamatrix.nativeinterop.NativeMathOps;
import com.panamamatrix.pricing.BlackScholesPricer;
import com.panamamatrix.pricing.GreeksCalculator;
import com.panamamatrix.pricing.VectorizedPricingEngine;
import com.panamamatrix.simulation.MonteCarloEngine;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * PanamaMatrix CLI entry point covering Weeks 1-3:
 * pricing, Greeks, off-heap memory diagnostics, hardware/native status,
 * Disruptor market data pipeline, and JMH benchmarks.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws RunnerException {
        String command = args.length == 0 ? "price" : args[0].toLowerCase(Locale.ROOT);
        Map<String, String> flags = parseFlags(args, args.length == 0 ? 0 : 1);

        switch (command) {
            case "price" -> runPrice(flags);
            case "greeks" -> runGreeks(flags);
            case "pipeline" -> runPipeline(flags);
            case "bench" -> runBench(flags);
            case "info" -> runInfo();
            case "memory-info" -> runMemoryInfo(flags);
            case "help", "--help", "-h" -> printHelp();
            default -> {
                System.err.println("Unknown command: " + command);
                printHelp();
                System.exit(1);
            }
        }
    }

    private static void runPrice(Map<String, String> flags) {
        OptionParams params = parseOptionParams(flags);
        int paths = getInt(flags, "paths", 1_000_000);
        long seed = getLong(flags, "seed", 42L);
        boolean antithetic = Boolean.parseBoolean(flags.getOrDefault("antithetic", "true"));

        System.out.println("=== PanamaMatrix Pricing Engine ===");
        System.out.printf("Option: %s | S=%.4f K=%.4f r=%.4f sigma=%.4f T=%.4f%n",
                params.type(), params.spot(), params.strike(), params.rate(), params.volatility(), params.timeToExpiry());

        printResult(BlackScholesPricer.priceWithStats(params));
        printResult(MonteCarloEngine.priceScalar(params, paths, seed, antithetic));
    }

    private static void runGreeks(Map<String, String> flags) {
        OptionParams params = parseOptionParams(flags);
        GreeksResult analytic = GreeksCalculator.calculate(params);
        GreeksResult fd = GreeksCalculator.calculateFiniteDifference(params);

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
    }

    private static void runPipeline(Map<String, String> flags) {
        int ticks = getInt(flags, "ticks", 200_000);
        int ringSize = getInt(flags, "ring", 16_384);
        int storeCap = getInt(flags, "store-cap", 262_144);
        long seed = getLong(flags, "seed", 42L);
        OptionType type = OptionType.parse(flags.getOrDefault("type", "CALL"));
        BackpressurePolicy policy = BackpressurePolicy.valueOf(
                flags.getOrDefault("policy", "BLOCK").toUpperCase(Locale.ROOT));
        String waitName = flags.getOrDefault("wait", "YIELDING");

        List<String> tickers = List.of("AAPL", "MSFT", "GOOG", "NVDA", "META", "AMZN");
        double[] initSpots = {185.0, 410.0, 175.0, 130.0, 520.0, 180.0};
        SymbolRegistry registry = new SymbolRegistry(tickers);
        var specs = MarketDataPipeline.defaultSpecs(initSpots, type);

        System.out.println("=== PanamaMatrix End-to-End Market Data Pipeline ===");
        System.out.printf("Ticks=%,d | Ring=%d | StoreCap=%d | Policy=%s | Wait=%s | OptionType=%s%n",
                ticks, ringSize, storeCap, policy, waitName, type);

        try (MarketDataPipeline pipeline = new MarketDataPipeline(
                registry,
                specs,
                ringSize,
                storeCap,
                Math.min(ticks, 500_000),
                policy,
                MarketDataPipeline.parseWaitStrategy(waitName)
        )) {
            MarketDataPipeline.PipelineReport r = pipeline.runMockSimulation(ticks, seed, initSpots);
            var lat = r.latencySummary();
            System.out.printf("%nPublished       : %,d%n", r.publishedTicks());
            System.out.printf("Dropped         : %,d%n", r.droppedTicks());
            System.out.printf("Processed       : %,d%n", r.processedTicks());
            System.out.printf("Off-Heap Stored : %,d%n", r.offHeapTicksStored());
            System.out.printf("Elapsed         : %.3f ms%n", r.elapsedMillis());
            System.out.printf("Throughput      : %,.0f ticks/s%n", r.throughputTicksPerSec());
            System.out.printf("Latency (us)    : min=%.2f | mean=%.2f | p50=%.2f | p99=%.2f | p99.9=%.2f | max=%.2f%n",
                    lat.minMicros(), lat.meanMicros(), lat.p50Micros(), lat.p99Micros(), lat.p999Micros(), lat.maxMicros());

            System.out.println("\nFinal Instrument Snapshots:");
            System.out.println("Symbol   Spot        Price      Delta      Gamma      Vega       Theta/day");
            for (var s : r.snapshots()) {
                System.out.printf("%-7s  %9.4f  %9.4f  %9.5f  %9.6f  %9.4f  %9.5f%n",
                        s.symbol(), s.lastSpot(), s.optionPrice(), s.delta(), s.gamma(), s.vega(), s.thetaPerDay());
            }
        }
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

    private static void runInfo() {
        System.out.println("=== PanamaMatrix Environment Info ===");
        System.out.println("Java Version        : " + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")");
        System.out.println("OS                  : " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        System.out.println("Available Cores     : " + Runtime.getRuntime().availableProcessors());
        System.out.printf("Total Physical RAM  : %.1f MiB%n",
                OffHeapMemoryManager.queryTotalPhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.printf("Free Physical RAM   : %.1f MiB%n",
                OffHeapMemoryManager.queryAvailablePhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.println("Vector API BitSize  : " + VectorizedPricingEngine.preferredVectorBitSize() + " bits");
        System.out.println("SIMD-256 Supported  : " + VectorizedPricingEngine.isSimd256Supported()
                + " (" + VectorizedPricingEngine.laneCount() + " float lanes)");
        System.out.println("Native C Library    : " + NativeMathOps.statusSummary());
        // Quick smoke reference to VectorOps class
        float[] tmp = new float[1];
        VectorOps.vecAddScalar(new float[]{1.0f}, new float[]{2.0f}, tmp);
    }

    private static void runMemoryInfo(Map<String, String> flags) {
        long mb = getLong(flags, "mb", 16L);
        boolean shared = Boolean.parseBoolean(flags.getOrDefault("shared", "false"));
        boolean optInLarge = Boolean.parseBoolean(flags.getOrDefault("allow-large", "false"));
        long bytes = mb * MemoryConfig.ONE_MIB;

        System.out.println("=== PanamaMatrix Off-Heap Memory Diagnostics ===");
        System.out.printf("Total Physical RAM : %.1f MiB%n",
                OffHeapMemoryManager.queryTotalPhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.printf("Free Physical RAM  : %.1f MiB%n",
                OffHeapMemoryManager.queryAvailablePhysicalRamBytes() / (double) MemoryConfig.ONE_MIB);
        System.out.printf("Requested Buffer   : %d MiB (shared=%s, allowLarge=%s)%n", mb, shared, optInLarge);

        MemoryConfig cfg = optInLarge
                ? MemoryConfig.optInLarge(bytes, shared)
                : (shared ? MemoryConfig.defaultShared(bytes) : MemoryConfig.defaultConfined(bytes));

        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(cfg)) {
            mgr.setDouble(0, 123.456);
            mgr.setFloat(4, 78.5f);
            System.out.printf("Allocated OK       : %,d bytes (floatCap=%,d, doubleCap=%,d)%n",
                    mgr.capacityBytes(), mgr.floatCapacity(), mgr.doubleCapacity());
            System.out.printf("Sanity Readback    : double[0]=%.3f, float[4]=%.1f%n",
                    mgr.getDouble(0), mgr.getFloat(4));
        }
        System.out.println("Arena closed cleanly.");
    }

    private static OptionParams parseOptionParams(Map<String, String> flags) {
        return new OptionParams(
                getDouble(flags, "spot", 100.0),
                getDouble(flags, "strike", 100.0),
                getDouble(flags, "rate", 0.05),
                getDouble(flags, "vol", 0.20),
                getDouble(flags, "expiry", 1.0),
                OptionType.parse(flags.getOrDefault("type", "CALL"))
        );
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
                  price [--spot 100] [--strike 100] [--rate 0.05] [--vol 0.2] [--expiry 1.0]
                        [--type CALL|PUT] [--paths 1000000] [--seed 42] [--antithetic true|false]
                  greeks [--spot 100] [--strike 100] [--rate 0.05] [--vol 0.2] [--expiry 1.0]
                         [--type CALL|PUT]
                  pipeline [--ticks 200000] [--ring 16384] [--store-cap 262144]
                           [--policy BLOCK|DROP_NEW|RETRY_THEN_DROP] [--wait BLOCKING|YIELDING|BUSY_SPIN]
                           [--type CALL|PUT] [--seed 42]
                  bench [--include .*] [--forks 1] [--warmup 2] [--measurement 4] [--out file.csv]
                  memory-info [--mb 16] [--shared false] [--allow-large false]
                  info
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

    private static double getDouble(Map<String, String> flags, String key, double def) {
        return flags.containsKey(key) ? Double.parseDouble(flags.get(key)) : def;
    }

    private static int getInt(Map<String, String> flags, String key, int def) {
        return flags.containsKey(key) ? Integer.parseInt(flags.get(key)) : def;
    }

    private static long getLong(Map<String, String> flags, String key, long def) {
        return flags.containsKey(key) ? Long.parseLong(flags.get(key)) : def;
    }
}
