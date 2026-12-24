package com.panamamatrix.web;

import com.panamamatrix.pricing.PricingEngineService;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

class DashboardServerTest {

    @Test
    void servesDashboardAndAllRealBackendEndpoints() throws Exception {
        try (PricingEngineService engine = new PricingEngineService();
             DashboardServer server = new DashboardServer(engine, 0)) {
            engine.start();
            server.start();
            String base = server.url();
            HttpClient client = HttpClient.newHttpClient();

            // 1. HTML Dashboard
            var root = get(client, base + "/");
            assertEquals(200, root.statusCode());
            assertTrue(root.body().contains("PanamaMatrix — Live Quantitative Pricing Engine"));
            assertTrue(root.body().contains("Live Market Data Feed"));
            assertTrue(root.body().contains("Batch Execution Comparison"));

            // 2. Status & JVM telemetry
            var status = get(client, base + "/api/status");
            assertEquals(200, status.statusCode());
            assertTrue(status.body().contains("\"gcFamily\""));
            assertTrue(status.body().contains("\"uptimeMs\""));
            assertTrue(status.body().contains("\"offHeapTotalMiB\""));
            assertTrue(status.body().contains("\"gcBeans\""));

            // 3. Pricing & Greeks (valid + invalid)
            var price = get(client, base + "/api/price?type=CALL&spot=100&strike=100&rate=0.05&vol=0.2&expiry=1.0&paths=20000");
            assertEquals(200, price.statusCode());
            assertTrue(price.body().contains("10.4505"));
            assertTrue(price.body().contains("\"thetaDay\""));

            var badPrice = get(client, base + "/api/price?spot=-10");
            assertEquals(400, badPrice.statusCode());

            // 4. 4-Way Batch Benchmark
            var batch = get(client, base + "/api/batch?size=1024&type=CALL&warmup=false");
            assertEquals(200, batch.statusCode());
            assertTrue(batch.body().contains("\"SCALAR\""));
            assertTrue(batch.body().contains("\"SIMD_ARRAY\""));
            assertTrue(batch.body().contains("\"SIMD_OFFHEAP\""));

            // 5. Off-Heap Arena allocate & release
            var alloc = get(client, base + "/api/memory?action=alloc&mb=16");
            assertEquals(200, alloc.statusCode());
            assertTrue(alloc.body().contains("\"allocated\""));

            var release = get(client, base + "/api/memory?action=release");
            assertEquals(200, release.statusCode());
            assertTrue(release.body().contains("\"released\""));

            var badAlloc = get(client, base + "/api/memory?action=alloc&mb=9999");
            assertEquals(400, badAlloc.statusCode());

            // 6. One-shot burst pipeline
            var pipe = get(client, base + "/api/pipeline?ticks=2000&ring=512&policy=BLOCK&wait=YIELDING");
            assertEquals(200, pipe.statusCode());
            assertTrue(pipe.body().contains("\"published\":2000"));
            assertTrue(pipe.body().contains("\"dropped\":0"));

            // 7. Continuous live market feed start -> state -> stop
            var startFeed = get(client, base + "/api/market/start?rate=2000&ring=1024&policy=DROP_NEW");
            assertEquals(200, startFeed.statusCode());
            assertTrue(startFeed.body().contains("\"running\":true"));

            Thread.sleep(250);
            var feedState = get(client, base + "/api/market/state");
            assertEquals(200, feedState.statusCode());
            assertTrue(feedState.body().contains("\"AAPL\""));
            assertTrue(feedState.body().contains("\"ringUtilPct\""));

            var stopFeed = get(client, base + "/api/market/stop");
            assertEquals(200, stopFeed.statusCode());
            assertTrue(stopFeed.body().contains("\"running\":false"));

            // 8. Invalid input handling
            var badBatch = get(client, base + "/api/batch?size=0");
            assertEquals(400, badBatch.statusCode());
            var badPipe = get(client, base + "/api/pipeline?policy=INVALID");
            assertEquals(400, badPipe.statusCode());

            // 9. 404 check
            var notFound = get(client, base + "/does-not-exist");
            assertEquals(404, notFound.statusCode());
        }
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
