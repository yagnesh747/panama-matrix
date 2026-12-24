package com.panamamatrix.nativeinterop;

import com.panamamatrix.benchmark.VectorOps;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.pricing.BlackScholesPricer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class NativeMathOpsTest {

    static boolean isNativeAvailable() {
        return NativeMathOps.isAvailable();
    }

    @Test
    @EnabledIf("isNativeAvailable")
    void nativeVecAddMulAndMatMulMatchJavaScalar() {
        int n = 1027;
        float[] a = new float[n];
        float[] b = new float[n];
        SplittableRandom rng = new SplittableRandom(55L);
        for (int i = 0; i < n; i++) {
            a[i] = (float) rng.nextDouble(-10.0, 10.0);
            b[i] = (float) rng.nextDouble(-10.0, 10.0);
        }

        float[] expectedAdd = new float[n];
        float[] actualAdd = new float[n];
        VectorOps.vecAddScalar(a, b, expectedAdd);
        NativeMathOps.vecAdd(a, b, actualAdd);
        assertArrayEquals(expectedAdd, actualAdd, 1e-5f);

        float[] expectedMul = new float[n];
        float[] actualMul = new float[n];
        VectorOps.vecMulScalar(a, b, expectedMul);
        NativeMathOps.vecMul(a, b, actualMul);
        assertArrayEquals(expectedMul, actualMul, 1e-5f);

        int m = 17, k = 19, cols = 23;
        float[] ma = new float[m * k];
        float[] mb = new float[k * cols];
        for (int i = 0; i < ma.length; i++) ma[i] = (float) rng.nextDouble(-2.0, 2.0);
        for (int i = 0; i < mb.length; i++) mb[i] = (float) rng.nextDouble(-2.0, 2.0);

        float[] expectedMat = new float[m * cols];
        float[] actualMat = new float[m * cols];
        VectorOps.matMulScalar(ma, mb, expectedMat, m, k, cols);
        NativeMathOps.matMul(ma, mb, actualMat, m, k, cols);
        assertArrayEquals(expectedMat, actualMat, 1e-3f);
    }

    @Test
    @EnabledIf("isNativeAvailable")
    void nativeBlackScholesBatchMatchesJavaScalar() {
        int n = 259;
        float[] s = new float[n];
        float[] k = new float[n];
        float[] r = new float[n];
        float[] v = new float[n];
        float[] t = new float[n];
        SplittableRandom rng = new SplittableRandom(88L);
        for (int i = 0; i < n; i++) {
            s[i] = (float) rng.nextDouble(60.0, 150.0);
            k[i] = (float) rng.nextDouble(60.0, 150.0);
            r[i] = (float) rng.nextDouble(-0.01, 0.10);
            v[i] = (float) rng.nextDouble(0.05, 0.70);
            t[i] = (float) rng.nextDouble(0.10, 2.5);
        }
        t[0] = 0.0f;
        v[1] = 0.0f;

        float[] expectedCall = new float[n];
        float[] expectedPut = new float[n];
        BlackScholesPricer.priceBatchScalar(s, k, r, v, t, OptionType.CALL, expectedCall);
        BlackScholesPricer.priceBatchScalar(s, k, r, v, t, OptionType.PUT, expectedPut);

        try (var arena = java.lang.foreign.Arena.ofConfined()) {
            var ss = arena.allocateFrom(java.lang.foreign.ValueLayout.JAVA_FLOAT, s);
            var sk = arena.allocateFrom(java.lang.foreign.ValueLayout.JAVA_FLOAT, k);
            var sr = arena.allocateFrom(java.lang.foreign.ValueLayout.JAVA_FLOAT, r);
            var sv = arena.allocateFrom(java.lang.foreign.ValueLayout.JAVA_FLOAT, v);
            var st = arena.allocateFrom(java.lang.foreign.ValueLayout.JAVA_FLOAT, t);
            var out = arena.allocate((long) n * Float.BYTES, 64);

            NativeMathOps.bsCallBatch(ss, sk, sr, sv, st, out, n);
            float[] actualCall = new float[n];
            java.lang.foreign.MemorySegment.copy(out, java.lang.foreign.ValueLayout.JAVA_FLOAT, 0, actualCall, 0, n);
            assertArrayEquals(expectedCall, actualCall, 1e-4f);

            NativeMathOps.bsPutBatch(ss, sk, sr, sv, st, out, n);
            float[] actualPut = new float[n];
            java.lang.foreign.MemorySegment.copy(out, java.lang.foreign.ValueLayout.JAVA_FLOAT, 0, actualPut, 0, n);
            assertArrayEquals(expectedPut, actualPut, 1e-4f);
        }
    }

    @Test
    void loaderReportsClearStatus() {
        String status = NativeMathOps.statusSummary();
        assertNotNull(status);
        assertFalse(status.isBlank());
    }
}
