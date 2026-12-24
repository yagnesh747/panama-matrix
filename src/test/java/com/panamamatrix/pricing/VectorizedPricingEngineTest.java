package com.panamamatrix.pricing;

import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.OptionType;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class VectorizedPricingEngineTest {

    // Explicit tolerance for float32 A&S 7.1.26 SIMD BS vs double-precision scalar BS
    private static final float SIMD_ABS_TOL = 2e-3f;
    private static final float SIMD_REL_TOL = 5e-4f;

    @Test
    void matchesScalarForCallsAndPutsWithNonMultipleTail() {
        int n = 1003; // Intentionally not divisible by 8 lanes to exercise scalar tail
        float[] s = new float[n];
        float[] k = new float[n];
        float[] r = new float[n];
        float[] v = new float[n];
        float[] t = new float[n];

        SplittableRandom rng = new SplittableRandom(2026L);
        for (int i = 0; i < n; i++) {
            s[i] = (float) rng.nextDouble(50.0, 200.0);
            k[i] = (float) rng.nextDouble(50.0, 200.0);
            r[i] = (float) rng.nextDouble(-0.01, 0.12);
            v[i] = (float) rng.nextDouble(0.05, 0.80);
            t[i] = (float) rng.nextDouble(0.05, 3.0);
        }

        // Inject explicit edge cases into both SIMD lanes and tail
        t[0] = 0.0f;
        v[1] = 0.0f;
        t[1001] = 0.0f;
        v[1002] = 0.0f;

        for (OptionType type : OptionType.values()) {
            float[] scalar = new float[n];
            float[] simd = new float[n];
            float[] fallback = new float[n];

            BlackScholesPricer.priceBatchScalar(s, k, r, v, t, type, scalar);
            VectorizedPricingEngine.priceBatch(s, k, r, v, t, type, simd, false);
            VectorizedPricingEngine.priceBatch(s, k, r, v, t, type, fallback, true);

            assertArrayEquals(scalar, fallback, 0.0f);

            for (int i = 0; i < n; i++) {
                float tol = Math.max(SIMD_ABS_TOL, Math.abs(scalar[i]) * SIMD_REL_TOL);
                int idx = i;
                assertEquals(scalar[i], simd[i], tol,
                        () -> String.format("Mismatch %s at i=%d: scalar=%f simd=%f (S=%f K=%f r=%f v=%f T=%f)",
                                type, idx, scalar[idx], simd[idx], s[idx], k[idx], r[idx], v[idx], t[idx]));
            }
        }
    }

    @Test
    void offHeapSegmentPricingMatchesArraySimd() {
        int n = 131; // exercises both SIMD body and tail
        float[] s = new float[n];
        float[] k = new float[n];
        float[] r = new float[n];
        float[] v = new float[n];
        float[] t = new float[n];

        SplittableRandom rng = new SplittableRandom(77L);
        for (int i = 0; i < n; i++) {
            s[i] = (float) rng.nextDouble(80.0, 120.0);
            k[i] = (float) rng.nextDouble(80.0, 120.0);
            r[i] = (float) rng.nextDouble(0.0, 0.08);
            v[i] = (float) rng.nextDouble(0.10, 0.50);
            t[i] = (float) rng.nextDouble(0.25, 2.0);
        }
        t[3] = 0.0f;
        v[10] = 0.0f;

        float[] arrayOut = new float[n];
        float[] segOutArr = new float[n];

        VectorizedPricingEngine.priceBatch(s, k, r, v, t, OptionType.CALL, arrayOut);

        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(64 * 1024))) {
            MemorySegment ss = copyToSlice(mgr, s);
            MemorySegment sk = copyToSlice(mgr, k);
            MemorySegment sr = copyToSlice(mgr, r);
            MemorySegment sv = copyToSlice(mgr, v);
            MemorySegment st = copyToSlice(mgr, t);
            MemorySegment so = mgr.allocateFloatArraySlice(n);

            VectorizedPricingEngine.priceBatchOffHeap(ss, sk, sr, sv, st, OptionType.CALL, so, n);
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, segOutArr, 0, n);
        }

        assertArrayEquals(arrayOut, segOutArr, 1e-5f);
    }

    private static MemorySegment copyToSlice(OffHeapMemoryManager mgr, float[] src) {
        MemorySegment slice = mgr.allocateFloatArraySlice(src.length);
        MemorySegment.copy(src, 0, slice, ValueLayout.JAVA_FLOAT, 0, src.length);
        return slice;
    }
}
