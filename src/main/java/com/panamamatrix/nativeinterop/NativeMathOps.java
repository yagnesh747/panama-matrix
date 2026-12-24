package com.panamamatrix.nativeinterop;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * FFM API downcall bindings to {@code native/panama_matrix.c}.
 *
 * <p>Uses {@link Linker#downcallHandle(MemorySegment, FunctionDescriptor, Linker.Option...)}
 * to bind directly to C functions with zero JNI boilerplate. Prefer the {@link MemorySegment}
 * overloads in hot loops to avoid heap-to-off-heap copies.
 */
public final class NativeMathOps {

    private static final FunctionDescriptor VEC_BINARY_DESC = FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS, // const float* a
            ValueLayout.ADDRESS, // const float* b
            ValueLayout.ADDRESS, // float* out
            ValueLayout.JAVA_INT // int n
    );

    private static final FunctionDescriptor MATMUL_DESC = FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS, // const float* a
            ValueLayout.ADDRESS, // const float* b
            ValueLayout.ADDRESS, // float* out
            ValueLayout.JAVA_INT, // int m
            ValueLayout.JAVA_INT, // int k
            ValueLayout.JAVA_INT  // int n
    );

    private static final FunctionDescriptor BS_BATCH_DESC = FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS, // const float* spots
            ValueLayout.ADDRESS, // const float* strikes
            ValueLayout.ADDRESS, // const float* rates
            ValueLayout.ADDRESS, // const float* vols
            ValueLayout.ADDRESS, // const float* expiries
            ValueLayout.ADDRESS, // float* out
            ValueLayout.JAVA_INT // int n
    );

    private static final MethodHandle VEC_ADD_F32;
    private static final MethodHandle VEC_MUL_F32;
    private static final MethodHandle MATMUL_F32;
    private static final MethodHandle BS_CALL_BATCH_F32;
    private static final MethodHandle BS_PUT_BATCH_F32;

    static {
        if (NativeLibraryLoader.isAvailable()) {
            Linker linker = NativeLibraryLoader.linker();
            VEC_ADD_F32 = linker.downcallHandle(NativeLibraryLoader.requireSymbol("vec_add_f32"), VEC_BINARY_DESC);
            VEC_MUL_F32 = linker.downcallHandle(NativeLibraryLoader.requireSymbol("vec_mul_f32"), VEC_BINARY_DESC);
            MATMUL_F32 = linker.downcallHandle(NativeLibraryLoader.requireSymbol("matmul_f32"), MATMUL_DESC);
            BS_CALL_BATCH_F32 = linker.downcallHandle(NativeLibraryLoader.requireSymbol("bs_call_batch_f32"), BS_BATCH_DESC);
            BS_PUT_BATCH_F32 = linker.downcallHandle(NativeLibraryLoader.requireSymbol("bs_put_batch_f32"), BS_BATCH_DESC);
        } else {
            VEC_ADD_F32 = null;
            VEC_MUL_F32 = null;
            MATMUL_F32 = null;
            BS_CALL_BATCH_F32 = null;
            BS_PUT_BATCH_F32 = null;
        }
    }

    private NativeMathOps() {
    }

    public static boolean isAvailable() {
        return NativeLibraryLoader.isAvailable();
    }

    public static String statusSummary() {
        if (isAvailable()) {
            return "LOADED (" + NativeLibraryLoader.loadedPath() + ")";
        }
        return "UNAVAILABLE (" + NativeLibraryLoader.unavailableReason() + ")";
    }

    private static void ensureAvailable() {
        if (!isAvailable()) {
            throw new IllegalStateException("Native C library unavailable: " + NativeLibraryLoader.unavailableReason());
        }
    }

    // --- Zero-copy off-heap MemorySegment entry points ---

    public static void vecAdd(MemorySegment a, MemorySegment b, MemorySegment out, int n) {
        ensureAvailable();
        checkSegmentSize(a, (long) n * Float.BYTES, "a");
        checkSegmentSize(b, (long) n * Float.BYTES, "b");
        checkSegmentSize(out, (long) n * Float.BYTES, "out");
        try {
            VEC_ADD_F32.invokeExact(a, b, out, n);
        } catch (Throwable t) {
            throw new RuntimeException("Native vec_add_f32 call failed", t);
        }
    }

    public static void vecMul(MemorySegment a, MemorySegment b, MemorySegment out, int n) {
        ensureAvailable();
        checkSegmentSize(a, (long) n * Float.BYTES, "a");
        checkSegmentSize(b, (long) n * Float.BYTES, "b");
        checkSegmentSize(out, (long) n * Float.BYTES, "out");
        try {
            VEC_MUL_F32.invokeExact(a, b, out, n);
        } catch (Throwable t) {
            throw new RuntimeException("Native vec_mul_f32 call failed", t);
        }
    }

    public static void matMul(MemorySegment a, MemorySegment b, MemorySegment out, int m, int k, int n) {
        ensureAvailable();
        checkSegmentSize(a, (long) m * k * Float.BYTES, "a");
        checkSegmentSize(b, (long) k * n * Float.BYTES, "b");
        checkSegmentSize(out, (long) m * n * Float.BYTES, "out");
        try {
            MATMUL_F32.invokeExact(a, b, out, m, k, n);
        } catch (Throwable t) {
            throw new RuntimeException("Native matmul_f32 call failed", t);
        }
    }

    public static void bsCallBatch(
            MemorySegment spots,
            MemorySegment strikes,
            MemorySegment rates,
            MemorySegment vols,
            MemorySegment expiries,
            MemorySegment out,
            int n
    ) {
        ensureAvailable();
        long reqBytes = (long) n * Float.BYTES;
        checkSegmentSize(spots, reqBytes, "spots");
        checkSegmentSize(strikes, reqBytes, "strikes");
        checkSegmentSize(rates, reqBytes, "rates");
        checkSegmentSize(vols, reqBytes, "vols");
        checkSegmentSize(expiries, reqBytes, "expiries");
        checkSegmentSize(out, reqBytes, "out");
        try {
            BS_CALL_BATCH_F32.invokeExact(spots, strikes, rates, vols, expiries, out, n);
        } catch (Throwable t) {
            throw new RuntimeException("Native bs_call_batch_f32 call failed", t);
        }
    }

    public static void bsPutBatch(
            MemorySegment spots,
            MemorySegment strikes,
            MemorySegment rates,
            MemorySegment vols,
            MemorySegment expiries,
            MemorySegment out,
            int n
    ) {
        ensureAvailable();
        long reqBytes = (long) n * Float.BYTES;
        checkSegmentSize(spots, reqBytes, "spots");
        checkSegmentSize(strikes, reqBytes, "strikes");
        checkSegmentSize(rates, reqBytes, "rates");
        checkSegmentSize(vols, reqBytes, "vols");
        checkSegmentSize(expiries, reqBytes, "expiries");
        checkSegmentSize(out, reqBytes, "out");
        try {
            BS_PUT_BATCH_F32.invokeExact(spots, strikes, rates, vols, expiries, out, n);
        } catch (Throwable t) {
            throw new RuntimeException("Native bs_put_batch_f32 call failed", t);
        }
    }

    // --- Convenience array overloads (includes copy into temporary confined Arena) ---

    public static void vecAdd(float[] a, float[] b, float[] out) {
        int n = a.length;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment sa = arena.allocateFrom(ValueLayout.JAVA_FLOAT, a);
            MemorySegment sb = arena.allocateFrom(ValueLayout.JAVA_FLOAT, b);
            MemorySegment so = arena.allocate((long) n * Float.BYTES, 64);
            vecAdd(sa, sb, so, n);
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, out, 0, n);
        }
    }

    public static void vecMul(float[] a, float[] b, float[] out) {
        int n = a.length;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment sa = arena.allocateFrom(ValueLayout.JAVA_FLOAT, a);
            MemorySegment sb = arena.allocateFrom(ValueLayout.JAVA_FLOAT, b);
            MemorySegment so = arena.allocate((long) n * Float.BYTES, 64);
            vecMul(sa, sb, so, n);
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, out, 0, n);
        }
    }

    public static void matMul(float[] a, float[] b, float[] out, int m, int k, int n) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment sa = arena.allocateFrom(ValueLayout.JAVA_FLOAT, a);
            MemorySegment sb = arena.allocateFrom(ValueLayout.JAVA_FLOAT, b);
            MemorySegment so = arena.allocate((long) m * n * Float.BYTES, 64);
            matMul(sa, sb, so, m, k, n);
            MemorySegment.copy(so, ValueLayout.JAVA_FLOAT, 0, out, 0, m * n);
        }
    }

    private static void checkSegmentSize(MemorySegment segment, long requiredBytes, String name) {
        if (segment == null) {
            throw new IllegalArgumentException("Segment '" + name + "' must not be null");
        }
        if (requiredBytes < 0 || segment.byteSize() < requiredBytes) {
            throw new IllegalArgumentException(
                    "Segment '" + name + "' too small: need " + requiredBytes + " bytes, got " + segment.byteSize());
        }
    }
}
