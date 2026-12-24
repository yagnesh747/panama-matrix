package com.panamamatrix.benchmark;

import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorSpecies;

import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;

/**
 * Scalar and Vector API (256-bit AVX2) implementations of vector add, vector multiply,
 * and matrix multiply for cross-language benchmarking against {@code native/panama_matrix.c}.
 */
public final class VectorOps {

    private static final VectorSpecies<Float> SPECIES = FloatVector.SPECIES_256;
    private static final boolean SIMD_256_SUPPORTED = FloatVector.SPECIES_PREFERRED.vectorBitSize() >= 256;
    private static final ByteOrder NATIVE_ORDER = ByteOrder.nativeOrder();

    private VectorOps() {
    }

    // --- Vector Add ---

    public static void vecAddScalar(float[] a, float[] b, float[] out) {
        int n = a.length;
        for (int i = 0; i < n; i++) {
            out[i] = a[i] + b[i];
        }
    }

    public static void vecAddSimd(float[] a, float[] b, float[] out) {
        if (!SIMD_256_SUPPORTED) {
            vecAddScalar(a, b, out);
            return;
        }
        int n = a.length;
        int i = 0;
        int upper = SPECIES.loopBound(n);
        for (; i < upper; i += SPECIES.length()) {
            FloatVector va = FloatVector.fromArray(SPECIES, a, i);
            FloatVector vb = FloatVector.fromArray(SPECIES, b, i);
            va.add(vb).intoArray(out, i);
        }
        for (; i < n; i++) {
            out[i] = a[i] + b[i];
        }
    }

    public static void vecAddSimdSegment(MemorySegment a, MemorySegment b, MemorySegment out, int n) {
        int i = 0;
        if (SIMD_256_SUPPORTED) {
            int upper = SPECIES.loopBound(n);
            for (; i < upper; i += SPECIES.length()) {
                long off = (long) i * Float.BYTES;
                FloatVector va = FloatVector.fromMemorySegment(SPECIES, a, off, NATIVE_ORDER);
                FloatVector vb = FloatVector.fromMemorySegment(SPECIES, b, off, NATIVE_ORDER);
                va.add(vb).intoMemorySegment(out, off, NATIVE_ORDER);
            }
        }
        for (; i < n; i++) {
            long off = (long) i * Float.BYTES;
            out.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, off,
                    a.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off)
                            + b.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off));
        }
    }

    // --- Vector Multiply ---

    public static void vecMulScalar(float[] a, float[] b, float[] out) {
        int n = a.length;
        for (int i = 0; i < n; i++) {
            out[i] = a[i] * b[i];
        }
    }

    public static void vecMulSimd(float[] a, float[] b, float[] out) {
        if (!SIMD_256_SUPPORTED) {
            vecMulScalar(a, b, out);
            return;
        }
        int n = a.length;
        int i = 0;
        int upper = SPECIES.loopBound(n);
        for (; i < upper; i += SPECIES.length()) {
            FloatVector va = FloatVector.fromArray(SPECIES, a, i);
            FloatVector vb = FloatVector.fromArray(SPECIES, b, i);
            va.mul(vb).intoArray(out, i);
        }
        for (; i < n; i++) {
            out[i] = a[i] * b[i];
        }
    }

    public static void vecMulSimdSegment(MemorySegment a, MemorySegment b, MemorySegment out, int n) {
        int i = 0;
        if (SIMD_256_SUPPORTED) {
            int upper = SPECIES.loopBound(n);
            for (; i < upper; i += SPECIES.length()) {
                long off = (long) i * Float.BYTES;
                FloatVector va = FloatVector.fromMemorySegment(SPECIES, a, off, NATIVE_ORDER);
                FloatVector vb = FloatVector.fromMemorySegment(SPECIES, b, off, NATIVE_ORDER);
                va.mul(vb).intoMemorySegment(out, off, NATIVE_ORDER);
            }
        }
        for (; i < n; i++) {
            long off = (long) i * Float.BYTES;
            out.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, off,
                    a.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off)
                            * b.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off));
        }
    }

    // --- Matrix Multiply C[m x n] = A[m x k] * B[k x n] ---

    public static void matMulScalar(float[] a, float[] b, float[] out, int m, int k, int n) {
        for (int i = 0; i < m; i++) {
            int cRow = i * n;
            for (int j = 0; j < n; j++) {
                out[cRow + j] = 0.0f;
            }
            for (int p = 0; p < k; p++) {
                float aIp = a[i * k + p];
                int bRow = p * n;
                for (int j = 0; j < n; j++) {
                    out[cRow + j] += aIp * b[bRow + j];
                }
            }
        }
    }

    public static void matMulSimd(float[] a, float[] b, float[] out, int m, int k, int n) {
        if (!SIMD_256_SUPPORTED) {
            matMulScalar(a, b, out, m, k, n);
            return;
        }
        int upper = SPECIES.loopBound(n);
        for (int i = 0; i < m; i++) {
            int cRow = i * n;
            int j = 0;
            FloatVector zero = FloatVector.zero(SPECIES);
            for (; j < upper; j += SPECIES.length()) {
                zero.intoArray(out, cRow + j);
            }
            for (; j < n; j++) {
                out[cRow + j] = 0.0f;
            }

            for (int p = 0; p < k; p++) {
                float aIp = a[i * k + p];
                FloatVector vA = FloatVector.broadcast(SPECIES, aIp);
                int bRow = p * n;
                j = 0;
                for (; j < upper; j += SPECIES.length()) {
                    FloatVector vB = FloatVector.fromArray(SPECIES, b, bRow + j);
                    FloatVector vC = FloatVector.fromArray(SPECIES, out, cRow + j);
                    vA.fma(vB, vC).intoArray(out, cRow + j);
                }
                for (; j < n; j++) {
                    out[cRow + j] += aIp * b[bRow + j];
                }
            }
        }
    }

    public static void matMulSimdSegment(MemorySegment a, MemorySegment b, MemorySegment out, int m, int k, int n) {
        int upper = SPECIES.loopBound(n);
        FloatVector zero = FloatVector.zero(SPECIES);
        for (int i = 0; i < m; i++) {
            long cRowOff = (long) i * n * Float.BYTES;
            int j = 0;
            for (; j < upper; j += SPECIES.length()) {
                zero.intoMemorySegment(out, cRowOff + (long) j * Float.BYTES, NATIVE_ORDER);
            }
            for (; j < n; j++) {
                out.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, cRowOff + (long) j * Float.BYTES, 0.0f);
            }

            for (int p = 0; p < k; p++) {
                float aIp = a.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, ((long) i * k + p) * Float.BYTES);
                FloatVector vA = FloatVector.broadcast(SPECIES, aIp);
                long bRowOff = (long) p * n * Float.BYTES;
                j = 0;
                for (; j < upper; j += SPECIES.length()) {
                    long jBytes = (long) j * Float.BYTES;
                    FloatVector vB = FloatVector.fromMemorySegment(SPECIES, b, bRowOff + jBytes, NATIVE_ORDER);
                    FloatVector vC = FloatVector.fromMemorySegment(SPECIES, out, cRowOff + jBytes, NATIVE_ORDER);
                    vA.fma(vB, vC).intoMemorySegment(out, cRowOff + jBytes, NATIVE_ORDER);
                }
                for (; j < n; j++) {
                    long jBytes = (long) j * Float.BYTES;
                    float cur = out.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, cRowOff + jBytes);
                    float bv = b.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, bRowOff + jBytes);
                    out.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, cRowOff + jBytes, cur + aIp * bv);
                }
            }
        }
    }
}
