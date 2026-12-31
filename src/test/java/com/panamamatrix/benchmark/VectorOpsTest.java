package com.panamamatrix.benchmark;

import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class VectorOpsTest {

    private static final float VEC_TOL = 1e-5f;
    private static final float MATMUL_TOL = 1e-3f;

    @Test
    void vectorAddAndMultiplyMatchScalarWithTail() {
        int n = 1031; // non-multiple of 8
        float[] a = new float[n];
        float[] b = new float[n];
        SplittableRandom rng = new SplittableRandom(11L);
        for (int i = 0; i < n; i++) {
            a[i] = (float) rng.nextDouble(-50.0, 50.0);
            b[i] = (float) rng.nextDouble(-50.0, 50.0);
        }

        float[] addScalar = new float[n];
        float[] addSimd = new float[n];
        float[] mulScalar = new float[n];
        float[] mulSimd = new float[n];

        VectorOps.vecAddScalar(a, b, addScalar);
        VectorOps.vecAddSimd(a, b, addSimd);
        VectorOps.vecMulScalar(a, b, mulScalar);
        VectorOps.vecMulSimd(a, b, mulSimd);

        assertArrayEquals(addScalar, addSimd, VEC_TOL);
        assertArrayEquals(mulScalar, mulSimd, VEC_TOL);

        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(64 * 1024))) {
            MemorySegment sa = mgr.allocateFloatArraySlice(n);
            MemorySegment sb = mgr.allocateFloatArraySlice(n);
            MemorySegment so = mgr.allocateFloatArraySlice(n);
            MemorySegment.copy(a, 0, sa, ValueLayout.JAVA_FLOAT, 0, n);
            MemorySegment.copy(b, 0, sb, ValueLayout.JAVA_FLOAT, 0, n);

            VectorOps.vecAddSimdSegment(sa, sb, so, n);
            float[] segOut = new float[n];
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, segOut, 0, n);
            assertArrayEquals(addScalar, segOut, VEC_TOL);

            VectorOps.vecMulSimdSegment(sa, sb, so, n);
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, segOut, 0, n);
            assertArrayEquals(mulScalar, segOut, VEC_TOL);
        }
    }

    @Test
    void matMulMatchesScalarWithNonAlignedDimensions() {
        int m = 19, k = 23, n = 29; // deliberately odd non-multiples of 8
        float[] a = new float[m * k];
        float[] b = new float[k * n];
        SplittableRandom rng = new SplittableRandom(99L);
        for (int i = 0; i < a.length; i++) a[i] = (float) rng.nextDouble(-2.0, 2.0);
        for (int i = 0; i < b.length; i++) b[i] = (float) rng.nextDouble(-2.0, 2.0);

        float[] scalar = new float[m * n];
        float[] simd = new float[m * n];
        VectorOps.matMulScalar(a, b, scalar, m, k, n);
        VectorOps.matMulSimd(a, b, simd, m, k, n);

        assertArrayEquals(scalar, simd, MATMUL_TOL);

        try (OffHeapMemoryManager mgr = new OffHeapMemoryManager(MemoryConfig.defaultConfined(64 * 1024))) {
            MemorySegment sa = mgr.allocateFloatArraySlice(a.length);
            MemorySegment sb = mgr.allocateFloatArraySlice(b.length);
            MemorySegment so = mgr.allocateFloatArraySlice(m * n);
            MemorySegment.copy(a, 0, sa, ValueLayout.JAVA_FLOAT, 0, a.length);
            MemorySegment.copy(b, 0, sb, ValueLayout.JAVA_FLOAT, 0, b.length);

            VectorOps.matMulSimdSegment(sa, sb, so, m, k, n);
            float[] segOut = new float[m * n];
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, segOut, 0, segOut.length);
            assertArrayEquals(scalar, segOut, MATMUL_TOL);
        }
    }

    @Test
    void singleElementAndIdentityMatMul() {
        float[] a1 = {3.5f};
        float[] b1 = {2.0f};
        float[] out1 = new float[1];
        VectorOps.vecAddSimd(a1, b1, out1);
        assertEquals(5.5f, out1[0], VEC_TOL);
        VectorOps.vecMulSimd(a1, b1, out1);
        assertEquals(7.0f, out1[0], VEC_TOL);

        float[] id = {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        };
        float[] x = {
                1, 2, 3, 4,
                5, 6, 7, 8,
                9, 10, 11, 12,
                13, 14, 15, 16
        };
        float[] outMat = new float[16];
        VectorOps.matMulSimd(x, id, outMat, 4, 4, 4);
        assertArrayEquals(x, outMat, VEC_TOL);
    }
}
