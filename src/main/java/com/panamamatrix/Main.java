package com.panamamatrix;

import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.PricingResult;
import com.panamamatrix.pricing.BlackScholesPricer;
import com.panamamatrix.simulation.MonteCarloEngine;

import java.util.HashMap;
import java.util.Map;

/**
 * PanamaMatrix CLI entry point.
 *
 * <p>Week 1 commands: {@code price}, {@code memory-info}, {@code help}.
 * Extended in Week 2 (SIMD, native C, benchmarks) and Week 3 (Greeks, market-data pipeline).
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        String command = args.length == 0 ? "price" : args[0].toLowerCase(java.util.Locale.ROOT);
        Map<String, String> flags = parseFlags(args, args.length == 0 ? 0 : 1);

        switch (command) {
            case "price" -> runPrice(flags);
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
        double spot = getDouble(flags, "spot", 100.0);
        double strike = getDouble(flags, "strike", 100.0);
        double rate = getDouble(flags, "rate", 0.05);
        double vol = getDouble(flags, "vol", 0.20);
        double expiry = getDouble(flags, "expiry", 1.0);
        OptionType type = OptionType.parse(flags.getOrDefault("type", "CALL"));
        int paths = getInt(flags, "paths", 1_000_000);
        long seed = getLong(flags, "seed", 42L);
        boolean antithetic = Boolean.parseBoolean(flags.getOrDefault("antithetic", "true"));

        OptionParams params = new OptionParams(spot, strike, rate, vol, expiry, type);

        System.out.println("=== PanamaMatrix Pricing Engine ===");
        System.out.printf("Option: %s | S=%.4f K=%.4f r=%.4f sigma=%.4f T=%.4f%n",
                type, spot, strike, rate, vol, expiry);

        PricingResult bs = BlackScholesPricer.priceWithStats(params);
        PricingResult mc = MonteCarloEngine.priceScalar(params, paths, seed, antithetic);

        printResult(bs);
        printResult(mc);
    }

    private static void runMemoryInfo(Map<String, String> flags) {
        long mb = getLong(flags, "mb", 16L);
        boolean shared = Boolean.parseBoolean(flags.getOrDefault("shared", "false"));
        boolean optInLarge = Boolean.parseBoolean(flags.getOrDefault("allow-large", "false"));
        long bytes = mb * MemoryConfig.ONE_MIB;

        long totalRam = OffHeapMemoryManager.queryTotalPhysicalRamBytes();
        long freeRam = OffHeapMemoryManager.queryAvailablePhysicalRamBytes();

        System.out.println("=== PanamaMatrix Off-Heap Memory Diagnostics ===");
        System.out.printf("Total Physical RAM : %.1f MiB%n", totalRam / (double) MemoryConfig.ONE_MIB);
        System.out.printf("Free Physical RAM  : %.1f MiB%n", freeRam / (double) MemoryConfig.ONE_MIB);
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
                  memory-info [--mb 16] [--shared false] [--allow-large false]
                  help
                """);
    }

    private static Map<String, String> parseFlags(String[] args, int startIdx) {
        Map<String, String> map = new HashMap<>();
        for (int i = startIdx; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("--")) {
                String key = arg.substring(2).toLowerCase(java.util.Locale.ROOT);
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
