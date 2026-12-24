package com.panamamatrix.web;

import com.panamamatrix.gc.GcConfig;
import com.panamamatrix.gc.GcMonitor;
import com.panamamatrix.marketdata.BackpressurePolicy;
import com.panamamatrix.marketdata.LatencyHistogram;
import com.panamamatrix.marketdata.MarketDataPipeline;
import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.PricingResult;
import com.panamamatrix.nativeinterop.NativeMathOps;
import com.panamamatrix.pricing.BlackScholesPricer;
import com.panamamatrix.pricing.GreeksCalculator;
import com.panamamatrix.pricing.PricingEngineService;
import com.panamamatrix.pricing.VectorizedPricingEngine;
import com.panamamatrix.simulation.MonteCarloEngine;
import com.sun.management.OperatingSystemMXBean;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Zero-dependency HTTP dashboard server using JDK's built-in {@link HttpServer}.
 * Exposes live, real-data PanamaMatrix REST endpoints for telemetry, JVM/off-heap monitoring,
 * pricing &amp; Greeks, 4-way batch benchmarks, one-shot Disruptor bursts, and a continuous
 * live mock market data feed.
 */
public final class DashboardServer implements AutoCloseable {

    private final HttpServer server;
    private final PricingEngineService engine;
    private final LiveMarketFeed liveFeed;
    private final byte[] dashboardHtml;
    private final int port;

    public DashboardServer(PricingEngineService engine, int port) throws IOException {
        if (engine == null) {
            throw new IllegalArgumentException("PricingEngineService must not be null");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be in 0..65535, got: " + port);
        }
        this.engine = engine;
        this.liveFeed = new LiveMarketFeed();
        this.dashboardHtml = loadDashboardHtml();
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.port = server.getAddress().getPort();
        this.server.setExecutor(Executors.newFixedThreadPool(6));

        this.server.createContext("/", this::handleRoot);
        this.server.createContext("/api/status", this::handleStatus);
        this.server.createContext("/api/price", this::handlePrice);
        this.server.createContext("/api/batch", this::handleBatch);
        this.server.createContext("/api/pipeline", this::handlePipeline);
        this.server.createContext("/api/memory", this::handleMemory);
        this.server.createContext("/api/market/start", this::handleMarketStart);
        this.server.createContext("/api/market/stop", this::handleMarketStop);
        this.server.createContext("/api/market/state", this::handleMarketState);
    }

    public void start() {
        server.start();
    }

    public int port() {
        return port;
    }

    public String url() {
        return "http://localhost:" + port;
    }

    private void handleRoot(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "text/plain", "Method Not Allowed");
            return;
        }
        String path = ex.getRequestURI().getPath();
        if (!"/".equals(path) && !"/index.html".equals(path)) {
            sendText(ex, 404, "text/plain", "Not Found");
            return;
        }
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, dashboardHtml.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(dashboardHtml);
        }
    }

    private void handleStatus(HttpExchange ex) throws IOException {
        try {
            GcMonitor.GcSnapshot gc = engine.gcSnapshot();
            long totalRam = OffHeapMemoryManager.queryTotalPhysicalRamBytes();
            long freeRam = OffHeapMemoryManager.queryAvailablePhysicalRamBytes();
            long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();

            double processCpuPct = -1.0;
            double systemCpuPct = -1.0;
            var osBean = ManagementFactory.getOperatingSystemMXBean();
            if (osBean instanceof OperatingSystemMXBean sunOs) {
                double pLoad = sunOs.getProcessCpuLoad();
                double sLoad = sunOs.getCpuLoad();
                if (pLoad >= 0.0) processCpuPct = pLoad * 100.0;
                if (sLoad >= 0.0) systemCpuPct = sLoad * 100.0;
            }

            long arenaBytes = engine.allocatedOffHeapBytes();
            long liveFeedOffHeapBytes = liveFeed.snapshot().offHeapBytes();
            long directBufferBytes = 0L;
            for (BufferPoolMXBean bp : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
                directBufferBytes += Math.max(0L, bp.getMemoryUsed());
            }
            long totalOffHeapBytes = arenaBytes + liveFeedOffHeapBytes + directBufferBytes;
            long totalAllocatedBytes = gc.heapCommittedBytes() + gc.nonHeapUsedBytes() + totalOffHeapBytes;

            StringBuilder beansJson = new StringBuilder("[");
            for (int i = 0; i < gc.beans().size(); i++) {
                var b = gc.beans().get(i);
                if (i > 0) beansJson.append(',');
                beansJson.append(String.format(Locale.ROOT,
                        "{\"name\":\"%s\",\"count\":%d,\"timeMs\":%d}",
                        esc(b.name()), b.count(), b.timeMillis()));
            }
            beansJson.append(']');

            StringBuilder poolsJson = new StringBuilder("[");
            for (int i = 0; i < gc.pools().size(); i++) {
                var p = gc.pools().get(i);
                if (i > 0) poolsJson.append(',');
                poolsJson.append(String.format(Locale.ROOT,
                        "{\"name\":\"%s\",\"type\":\"%s\",\"usedMiB\":%.2f,\"committedMiB\":%.2f,\"maxMiB\":%.2f}",
                        esc(p.name()), esc(p.type()), p.usedMiB(), p.committedMiB(), p.maxMiB()));
            }
            poolsJson.append(']');

            String json = String.format(Locale.ROOT,
                    "{\"javaVersion\":\"%s\",\"javaVendor\":\"%s\",\"jdkMajor\":%d,\"os\":\"%s %s\",\"cores\":%d,"
                            + "\"uptimeMs\":%d,\"processCpuPct\":%.2f,\"systemCpuPct\":%.2f,"
                            + "\"totalRamMiB\":%.1f,\"freeRamMiB\":%.1f,"
                            + "\"gcFamily\":\"%s\",\"generationalZgc\":%s,"
                            + "\"heapUsedMiB\":%.2f,\"heapCommittedMiB\":%.2f,\"heapMaxMiB\":%.2f,"
                            + "\"nonHeapUsedMiB\":%.2f,"
                            + "\"offHeapArenaMiB\":%.2f,\"offHeapFeedMiB\":%.2f,\"directBufferMiB\":%.2f,"
                            + "\"offHeapTotalMiB\":%.2f,\"totalAllocatedMiB\":%.2f,"
                            + "\"gcPauseCount\":%d,\"gcPauseMs\":%d,\"gcCycleCount\":%d,\"gcCycleMs\":%d,"
                            + "\"vectorBits\":%d,\"simd256\":%s,\"floatLanes\":%d,"
                            + "\"nativeAvailable\":%s,\"nativeStatus\":\"%s\","
                            + "\"liveFeedRunning\":%s,\"gcBeans\":%s,\"pools\":%s}",
                    esc(System.getProperty("java.version")),
                    esc(System.getProperty("java.vendor")),
                    GcConfig.runtimeMajorVersion(),
                    esc(System.getProperty("os.name")),
                    esc(System.getProperty("os.arch")),
                    Runtime.getRuntime().availableProcessors(),
                    uptimeMs,
                    processCpuPct,
                    systemCpuPct,
                    totalRam / (double) MemoryConfig.ONE_MIB,
                    freeRam / (double) MemoryConfig.ONE_MIB,
                    esc(gc.collectorFamily()),
                    gc.generationalZgcActive(),
                    gc.heapUsedMiB(),
                    gc.heapCommittedMiB(),
                    gc.heapMaxMiB(),
                    gc.nonHeapUsedMiB(),
                    arenaBytes / (double) MemoryConfig.ONE_MIB,
                    liveFeedOffHeapBytes / (double) MemoryConfig.ONE_MIB,
                    directBufferBytes / (double) MemoryConfig.ONE_MIB,
                    totalOffHeapBytes / (double) MemoryConfig.ONE_MIB,
                    totalAllocatedBytes / (double) MemoryConfig.ONE_MIB,
                    gc.totalGcPauseCount(),
                    gc.totalGcPauseMillis(),
                    gc.totalGcCycleCount(),
                    gc.totalGcCycleMillis(),
                    VectorizedPricingEngine.preferredVectorBitSize(),
                    VectorizedPricingEngine.isSimd256Supported(),
                    VectorizedPricingEngine.laneCount(),
                    NativeMathOps.isAvailable(),
                    esc(NativeMathOps.statusSummary()),
                    liveFeed.isRunning(),
                    beansJson,
                    poolsJson
            );
            sendJson(ex, 200, json);
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private void handleMemory(HttpExchange ex) throws IOException {
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            String action = q.getOrDefault("action", "status").toLowerCase(Locale.ROOT);
            if ("alloc".equals(action)) {
                long mb = getLong(q, "mb", 64L);
                if (mb <= 0L || mb > 512L) {
                    sendError(ex, 400, "mb must be between 1 and 512 for dashboard allocation");
                    return;
                }
                long bytes = mb * MemoryConfig.ONE_MIB;
                boolean allowLarge = bytes > MemoryConfig.LARGE_ALLOCATION_THRESHOLD_BYTES;
                engine.allocateOffHeap(bytes, true, allowLarge);
                sendJson(ex, 200, String.format(Locale.ROOT,
                        "{\"status\":\"allocated\",\"offHeapArenaMiB\":%.2f,\"bytes\":%d}",
                        mb * 1.0, bytes));
            } else if ("release".equals(action)) {
                engine.releaseOffHeap();
                sendJson(ex, 200, "{\"status\":\"released\",\"offHeapArenaMiB\":0.00,\"bytes\":0}");
            } else {
                long bytes = engine.allocatedOffHeapBytes();
                sendJson(ex, 200, String.format(Locale.ROOT,
                        "{\"status\":\"ok\",\"offHeapArenaMiB\":%.2f,\"bytes\":%d}",
                        bytes / (double) MemoryConfig.ONE_MIB, bytes));
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendError(ex, 400, e.getMessage());
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private void handlePrice(HttpExchange ex) throws IOException {
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            double spot = getDouble(q, "spot", 100.0);
            double strike = getDouble(q, "strike", 100.0);
            double rate = getDouble(q, "rate", 0.05);
            double vol = getDouble(q, "vol", 0.20);
            double expiry = getDouble(q, "expiry", 1.0);
            OptionType type = OptionType.parse(q.getOrDefault("type", "CALL"));
            int paths = Math.min(5_000_000, Math.max(1_000, getInt(q, "paths", 250_000)));
            long seed = getLong(q, "seed", 42L);
            boolean antithetic = Boolean.parseBoolean(q.getOrDefault("antithetic", "true"));

            OptionParams params = new OptionParams(spot, strike, rate, vol, expiry, type);
            PricingResult bs = BlackScholesPricer.priceWithStats(params);
            PricingResult mc = MonteCarloEngine.priceScalar(params, paths, seed, antithetic);

            long gStart = System.nanoTime();
            GreeksResult g = GreeksCalculator.calculate(params);
            GreeksResult fd = GreeksCalculator.calculateFiniteDifference(params);
            double greeksMs = (System.nanoTime() - gStart) / 1_000_000.0;

            String json = String.format(Locale.ROOT,
                    "{\"type\":\"%s\",\"spot\":%.6f,\"strike\":%.6f,\"rate\":%.6f,\"vol\":%.6f,\"expiry\":%.6f,"
                            + "\"bs\":{\"price\":%.8f,\"elapsedMs\":%.4f},"
                            + "\"mc\":{\"price\":%.8f,\"absError\":%.8e,\"stdError\":%.8e,\"zScore\":%.4f,"
                            + "\"paths\":%d,\"elapsedMs\":%.3f,\"throughput\":%.0f,\"antithetic\":%s},"
                            + "\"greeks\":{\"delta\":%.8f,\"deltaFd\":%.8f,\"gamma\":%.8f,\"gammaFd\":%.8f,"
                            + "\"vega\":%.8f,\"vegaPerPct\":%.8f,\"vegaFd\":%.8f,"
                            + "\"thetaYear\":%.8f,\"thetaYearFd\":%.8f,\"thetaDay\":%.8f,\"thetaDayFd\":%.8f,"
                            + "\"elapsedMs\":%.4f}}",
                    type, spot, strike, rate, vol, expiry,
                    bs.price(), bs.elapsedMillis(),
                    mc.price(), mc.absoluteError(), mc.standardError(), mc.zScore(),
                    mc.paths(), mc.elapsedMillis(), mc.throughputPerSecond(), antithetic,
                    g.delta(), fd.delta(), g.gamma(), fd.gamma(),
                    g.vega(), g.vegaPerPercent(), fd.vega(),
                    g.thetaPerYear(), fd.thetaPerYear(), g.thetaPerDay(), fd.thetaPerDay(),
                    greeksMs
            );
            sendJson(ex, 200, json);
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private void handleBatch(HttpExchange ex) throws IOException {
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            int batchSize = getInt(q, "size", 65_536);
            if (batchSize < 64 || batchSize > 262_144) {
                throw new IllegalArgumentException("size must be between 64 and 262144, got: " + batchSize);
            }
            OptionType type = OptionType.parse(q.getOrDefault("type", "CALL"));
            long seed = getLong(q, "seed", 42L);
            boolean warmup = Boolean.parseBoolean(q.getOrDefault("warmup", "true"));

            List<PricingEngineService.BackendBatchResult> list = engine.compareAllBackends(batchSize, type, seed, warmup);
            StringBuilder modesJson = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                var s = list.get(i);
                if (i > 0) modesJson.append(',');
                modesJson.append(String.format(Locale.ROOT,
                        "{\"mode\":\"%s\",\"elapsedMs\":%.3f,\"throughput\":%.0f,\"speedup\":%.2f,\"maxDiff\":%.6e,\"samplePrice\":%.6f}",
                        s.mode(), s.elapsedMillis(), s.throughputOptionsPerSec(), s.speedupVsScalar(),
                        s.maxAbsDiffVsScalar(), s.sampleFirstPrice()));
            }
            modesJson.append(']');

            sendJson(ex, 200, String.format(Locale.ROOT,
                    "{\"batchSize\":%d,\"type\":\"%s\",\"warmed\":%s,\"results\":%s}",
                    batchSize, type, warmup, modesJson));
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private void handlePipeline(HttpExchange ex) throws IOException {
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            int ticks = Math.min(500_000, Math.max(1_000, getInt(q, "ticks", 100_000)));
            int ring = getInt(q, "ring", 16_384);
            int storeCap = Math.max(ring, 262_144);
            OptionType type = OptionType.parse(q.getOrDefault("type", "CALL"));
            BackpressurePolicy policy = BackpressurePolicy.valueOf(
                    q.getOrDefault("policy", "BLOCK").trim().toUpperCase(Locale.ROOT));
            String wait = q.getOrDefault("wait", "YIELDING").trim().toUpperCase(Locale.ROOT);
            long seed = getLong(q, "seed", 42L);

            MarketDataPipeline.PipelineReport r = engine.runPipeline(ticks, ring, storeCap, policy, wait, type, seed);

            StringBuilder snaps = new StringBuilder("[");
            for (int i = 0; i < r.snapshots().size(); i++) {
                var s = r.snapshots().get(i);
                if (i > 0) snaps.append(',');
                snaps.append(String.format(Locale.ROOT,
                        "{\"symbol\":\"%s\",\"spot\":%.4f,\"price\":%.4f,\"delta\":%.5f,\"gamma\":%.6f,\"vega\":%.4f,\"thetaDay\":%.5f}",
                        esc(s.symbol()), s.lastSpot(), s.optionPrice(), s.delta(), s.gamma(), s.vega(), s.thetaPerDay()));
            }
            snaps.append(']');

            String json = String.format(Locale.ROOT,
                    "{\"policy\":\"%s\",\"wait\":\"%s\",\"ring\":%d,\"type\":\"%s\","
                            + "\"published\":%d,\"dropped\":%d,\"processed\":%d,\"offHeapStored\":%d,"
                            + "\"elapsedMs\":%.3f,\"throughput\":%.0f,"
                            + "\"queue\":%s,\"compute\":%s,\"e2e\":%s,"
                            + "\"gcPauses\":%d,\"gcPauseMs\":%d,\"gcCycles\":%d,\"gcCycleMs\":%d,"
                            + "\"snapshots\":%s}",
                    r.backpressurePolicy(), esc(wait), ring, type,
                    r.publishedTicks(), r.droppedTicks(), r.processedTicks(), r.offHeapTicksStored(),
                    r.elapsedMillis(), r.throughputTicksPerSec(),
                    latJson(r.queueLatencySummary()),
                    latJson(r.computeLatencySummary()),
                    latJson(r.latencySummary()),
                    r.gcDelta().pauseCount(), r.gcDelta().pauseTotalMillis(),
                    r.gcDelta().cycleCount(), r.gcDelta().cycleTotalMillis(),
                    snaps
            );
            sendJson(ex, 200, json);
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private void handleMarketStart(HttpExchange ex) throws IOException {
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            int rate = getInt(q, "rate", 2_000);
            int ring = getInt(q, "ring", 4_096);
            OptionType type = OptionType.parse(q.getOrDefault("type", "CALL"));
            BackpressurePolicy policy = BackpressurePolicy.valueOf(
                    q.getOrDefault("policy", "DROP_NEW").trim().toUpperCase(Locale.ROOT));
            liveFeed.start(rate, type, policy, ring);
            sendJson(ex, 200, formatMarketState(liveFeed.snapshot()));
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private void handleMarketStop(HttpExchange ex) throws IOException {
        try {
            liveFeed.stop();
            sendJson(ex, 200, formatMarketState(liveFeed.snapshot()));
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private void handleMarketState(HttpExchange ex) throws IOException {
        try {
            sendJson(ex, 200, formatMarketState(liveFeed.snapshot()));
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    private static String formatMarketState(LiveMarketFeed.LiveState st) {
        StringBuilder tickers = new StringBuilder("[");
        for (int i = 0; i < st.tickers().size(); i++) {
            var t = st.tickers().get(i);
            if (i > 0) tickers.append(',');
            tickers.append(String.format(Locale.ROOT,
                    "{\"symbol\":\"%s\",\"spot\":%.4f,\"prevSpot\":%.4f,\"volume\":%d,\"ts\":%d,"
                            + "\"price\":%.4f,\"delta\":%.5f,\"gamma\":%.6f,\"vega\":%.4f,\"thetaDay\":%.5f}",
                    esc(t.symbol()), t.spot(), t.prevSpot(), t.volume(), t.timestampEpochMs(),
                    t.optionPrice(), t.delta(), t.gamma(), t.vega(), t.thetaDay()));
        }
        tickers.append(']');

        return String.format(Locale.ROOT,
                "{\"running\":%s,\"rate\":%d,\"type\":\"%s\",\"policy\":\"%s\","
                        + "\"ringSize\":%d,\"ringRemaining\":%d,\"ringUtilPct\":%.2f,"
                        + "\"incoming\":%d,\"published\":%d,\"processed\":%d,\"dropped\":%d,"
                        + "\"offHeapStored\":%d,\"offHeapMiB\":%.2f,\"uptimeMs\":%d,"
                        + "\"queue\":{\"p50\":%.2f,\"p95\":%.2f,\"p99\":%.2f},"
                        + "\"compute\":{\"p50\":%.2f,\"p95\":%.2f,\"p99\":%.2f},"
                        + "\"e2e\":{\"p50\":%.2f,\"p95\":%.2f,\"p99\":%.2f},"
                        + "\"tickers\":%s}",
                st.running(), st.ticksPerSecond(), st.optionType(), st.policy(),
                st.ringSize(), st.ringRemaining(), st.ringUtilizationPct(),
                st.incomingTicks(), st.publishedTicks(), st.processedTicks(), st.droppedTicks(),
                st.offHeapStored(), st.offHeapBytes() / (double) MemoryConfig.ONE_MIB, st.uptimeMillis(),
                st.p50QueueUs(), st.p95QueueUs(), st.p99QueueUs(),
                st.p50ComputeUs(), st.p95ComputeUs(), st.p99ComputeUs(),
                st.p50E2eUs(), st.p95E2eUs(), st.p99E2eUs(),
                tickers
        );
    }

    private static String latJson(LatencyHistogram.Summary s) {
        return String.format(Locale.ROOT,
                "{\"min\":%.2f,\"mean\":%.2f,\"p50\":%.2f,\"p95\":%.2f,\"p99\":%.2f,\"p999\":%.2f,\"max\":%.2f}",
                s.minMicros(), s.meanMicros(), s.p50Micros(), s.p95Micros(), s.p99Micros(), s.p999Micros(), s.maxMicros());
    }

    private static byte[] loadDashboardHtml() throws IOException {
        try (InputStream in = DashboardServer.class.getResourceAsStream("/dashboard.html")) {
            if (in == null) {
                throw new IOException("Missing classpath resource: /dashboard.html");
            }
            return in.readAllBytes();
        }
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        sendText(ex, status, "application/json; charset=UTF-8", json);
    }

    private static void sendError(HttpExchange ex, int status, String message) throws IOException {
        sendJson(ex, status, "{\"error\":\"" + esc(message == null ? "Unknown error" : message) + "\"}");
    }

    private static void sendText(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private static double getDouble(Map<String, String> q, String key, double def) {
        if (!q.containsKey(key)) return def;
        return Double.parseDouble(q.get(key));
    }

    private static int getInt(Map<String, String> q, String key, int def) {
        if (!q.containsKey(key)) return def;
        return Integer.parseInt(q.get(key));
    }

    private static long getLong(Map<String, String> q, String key, long def) {
        if (!q.containsKey(key)) return def;
        return Long.parseLong(q.get(key));
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    @Override
    public void close() {
        liveFeed.close();
        server.stop(0);
    }
}
