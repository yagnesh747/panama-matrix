package com.panamamatrix.benchmark;

import com.panamamatrix.memory.MemoryConfig;
import com.panamamatrix.memory.OffHeapMemoryManager;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.nativeinterop.NativeMathOps;
import com.panamamatrix.pricing.BlackScholesPricer;
import com.panamamatrix.pricing.VectorizedPricingEngine;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

/**
 * JMH microbenchmarks comparing Java scalar, Java Vector API (SPECIES_256 / AVX2),
 * and Native C (FFM API zero-copy MemorySegment) across vector ops, matrix multiply,
 * and batch Black-Scholes option pricing.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = {"--add-modules", "jdk.incubator.vector", "--enable-native-access=ALL-UNNAMED"})
@State(Scope.Benchmark)
public class PanamaMatrixBenchmarks {

    @Param({"65536"})
    public int vectorSize;

    @Param({"256"})
    public int matrixSize;

    @Param({"65536"})
    public int batchSize;

    private float[] a;
    private float[] b;
    private float[] outVec;

    private float[] matA;
    private float[] matB;
    private float[] matOut;

    private float[] spots;
    private float[] strikes;
    private float[] rates;
    private float[] vols;
    private float[] expiries;
    private float[] pricesOut;

    private OffHeapMemoryManager memoryManager;
    private MemorySegment segA;
    private MemorySegment segB;
    private MemorySegment segOutVec;

    private MemorySegment segMatA;
    private MemorySegment segMatB;
    private MemorySegment segMatOut;

    private MemorySegment segSpots;
    private MemorySegment segStrikes;
    private MemorySegment segRates;
    private MemorySegment segVols;
    private MemorySegment segExpiries;
    private MemorySegment segPricesOut;

    @Setup(Level.Trial)
    public void setup() {
        SplittableRandom rng = new SplittableRandom(1337L);

        a = new float[vectorSize];
        b = new float[vectorSize];
        outVec = new float[vectorSize];
        for (int i = 0; i < vectorSize; i++) {
            a[i] = (float) rng.nextDouble(0.1, 100.0);
            b[i] = (float) rng.nextDouble(0.1, 100.0);
        }

        int matElems = matrixSize * matrixSize;
        matA = new float[matElems];
        matB = new float[matElems];
        matOut = new float[matElems];
        for (int i = 0; i < matElems; i++) {
            matA[i] = (float) rng.nextDouble(-1.0, 1.0);
            matB[i] = (float) rng.nextDouble(-1.0, 1.0);
        }

        spots = new float[batchSize];
        strikes = new float[batchSize];
        rates = new float[batchSize];
        vols = new float[batchSize];
        expiries = new float[batchSize];
        pricesOut = new float[batchSize];
        for (int i = 0; i < batchSize; i++) {
            spots[i] = (float) rng.nextDouble(70.0, 130.0);
            strikes[i] = (float) rng.nextDouble(70.0, 130.0);
            rates[i] = (float) rng.nextDouble(0.0, 0.10);
            vols[i] = (float) rng.nextDouble(0.05, 0.60);
            expiries[i] = (float) rng.nextDouble(0.1, 2.5);
        }

        long totalBytes = 64L * MemoryConfig.ONE_MIB;
        memoryManager = new OffHeapMemoryManager(MemoryConfig.defaultConfined(totalBytes));

        segA = allocateAndCopy(a);
        segB = allocateAndCopy(b);
        segOutVec = memoryManager.allocateFloatArraySlice(vectorSize);

        segMatA = allocateAndCopy(matA);
        segMatB = allocateAndCopy(matB);
        segMatOut = memoryManager.allocateFloatArraySlice(matElems);

        segSpots = allocateAndCopy(spots);
        segStrikes = allocateAndCopy(strikes);
        segRates = allocateAndCopy(rates);
        segVols = allocateAndCopy(vols);
        segExpiries = allocateAndCopy(expiries);
        segPricesOut = memoryManager.allocateFloatArraySlice(batchSize);
    }

    private MemorySegment allocateAndCopy(float[] src) {
        MemorySegment seg = memoryManager.allocateFloatArraySlice(src.length);
        MemorySegment.copy(src, 0, seg, ValueLayout.JAVA_FLOAT, 0, src.length);
        return seg;
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        if (memoryManager != null) {
            memoryManager.close();
        }
    }

    // --- Vector Add ---

    @Benchmark
    public float[] vecAddScalar() {
        VectorOps.vecAddScalar(a, b, outVec);
        return outVec;
    }

    @Benchmark
    public float[] vecAddSimdArray() {
        VectorOps.vecAddSimd(a, b, outVec);
        return outVec;
    }

    @Benchmark
    public MemorySegment vecAddSimdSegment() {
        VectorOps.vecAddSimdSegment(segA, segB, segOutVec, vectorSize);
        return segOutVec;
    }

    @Benchmark
    public MemorySegment vecAddNativeC() {
        NativeMathOps.vecAdd(segA, segB, segOutVec, vectorSize);
        return segOutVec;
    }

    // --- Vector Multiply ---

    @Benchmark
    public float[] vecMulScalar() {
        VectorOps.vecMulScalar(a, b, outVec);
        return outVec;
    }

    @Benchmark
    public float[] vecMulSimdArray() {
        VectorOps.vecMulSimd(a, b, outVec);
        return outVec;
    }

    @Benchmark
    public MemorySegment vecMulSimdSegment() {
        VectorOps.vecMulSimdSegment(segA, segB, segOutVec, vectorSize);
        return segOutVec;
    }

    @Benchmark
    public MemorySegment vecMulNativeC() {
        NativeMathOps.vecMul(segA, segB, segOutVec, vectorSize);
        return segOutVec;
    }

    // --- Matrix Multiply ---

    @Benchmark
    public float[] matMulScalar() {
        VectorOps.matMulScalar(matA, matB, matOut, matrixSize, matrixSize, matrixSize);
        return matOut;
    }

    @Benchmark
    public float[] matMulSimdArray() {
        VectorOps.matMulSimd(matA, matB, matOut, matrixSize, matrixSize, matrixSize);
        return matOut;
    }

    @Benchmark
    public MemorySegment matMulSimdSegment() {
        VectorOps.matMulSimdSegment(segMatA, segMatB, segMatOut, matrixSize, matrixSize, matrixSize);
        return segMatOut;
    }

    @Benchmark
    public MemorySegment matMulNativeC() {
        NativeMathOps.matMul(segMatA, segMatB, segMatOut, matrixSize, matrixSize, matrixSize);
        return segMatOut;
    }

    // --- Black-Scholes Batch Call Pricing ---

    @Benchmark
    public float[] bsCallBatchScalar() {
        BlackScholesPricer.priceBatchScalar(spots, strikes, rates, vols, expiries, OptionType.CALL, pricesOut);
        return pricesOut;
    }

    @Benchmark
    public float[] bsCallBatchSimdArray() {
        VectorizedPricingEngine.priceBatch(spots, strikes, rates, vols, expiries, OptionType.CALL, pricesOut);
        return pricesOut;
    }

    @Benchmark
    public MemorySegment bsCallBatchSimdSegment() {
        VectorizedPricingEngine.priceBatchOffHeap(
                segSpots, segStrikes, segRates, segVols, segExpiries, OptionType.CALL, segPricesOut, batchSize);
        return segPricesOut;
    }

    @Benchmark
    public MemorySegment bsCallBatchNativeC() {
        NativeMathOps.bsCallBatch(
                segSpots, segStrikes, segRates, segVols, segExpiries, segPricesOut, batchSize);
        return segPricesOut;
    }
}
