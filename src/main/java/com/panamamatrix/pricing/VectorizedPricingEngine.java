package com.panamamatrix.pricing;

import com.panamamatrix.model.OptionType;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;

/**
 * Vectorized Black-Scholes pricing engine using Java Vector API ({@link FloatVector#SPECIES_256}
 * on AVX2/AVX-512 CPUs) with automatic scalar fallback when 256-bit SIMD is not hardware-supported,
 * plus scalar tail handling for array lengths not divisible by 8 lanes.
 */
public final class VectorizedPricingEngine {

    private static final VectorSpecies<Float> SPECIES = FloatVector.SPECIES_256;
    private static final int PREFERRED_BIT_SIZE = FloatVector.SPECIES_PREFERRED.vectorBitSize();
    private static final boolean SIMD_256_SUPPORTED = PREFERRED_BIT_SIZE >= 256;
    private static final ByteOrder NATIVE_ORDER = ByteOrder.nativeOrder();

    // Abramowitz & Stegun 7.1.26 constants for erf(x), max error <= 1.5e-7
    private static final float A1 = 0.254829592f;
    private static final float A2 = -0.284496736f;
    private static final float A3 = 1.421413741f;
    private static final float A4 = -1.453152027f;
    private static final float A5 = 1.061405429f;
    private static final float P = 0.3275911f;
    private static final float INV_SQRT_2 = (float) (1.0 / Math.sqrt(2.0));
    private static final float INV_SQRT_2PI = (float) (1.0 / Math.sqrt(2.0 * Math.PI));

    private VectorizedPricingEngine() {
    }

    public static boolean isSimd256Supported() {
        return SIMD_256_SUPPORTED;
    }

    public static int preferredVectorBitSize() {
        return PREFERRED_BIT_SIZE;
    }

    public static int laneCount() {
        return SPECIES.length();
    }

    /**
     * Prices a batch of European options using 256-bit SIMD lanes when supported.
     */
    public static void priceBatch(
            float[] spots,
            float[] strikes,
            float[] rates,
            float[] vols,
            float[] expiries,
            OptionType type,
            float[] outPrices
    ) {
        priceBatch(spots, strikes, rates, vols, expiries, type, outPrices, false);
    }

    /**
     * Prices a batch of European options, optionally forcing the scalar fallback path (used in tests).
     */
    public static void priceBatch(
            float[] spots,
            float[] strikes,
            float[] rates,
            float[] vols,
            float[] expiries,
            OptionType type,
            float[] outPrices,
            boolean forceScalarFallback
    ) {
        int n = spots.length;
        if (strikes.length < n || rates.length < n || vols.length < n
                || expiries.length < n || outPrices.length < n) {
            throw new IllegalArgumentException("Input/output arrays must all have length >= " + n);
        }
        if (type == null) {
            throw new IllegalArgumentException("OptionType must not be null");
        }

        if (forceScalarFallback || !SIMD_256_SUPPORTED) {
            BlackScholesPricer.priceBatchScalar(spots, strikes, rates, vols, expiries, type, outPrices);
            return;
        }

        int i = 0;
        int upperBound = SPECIES.loopBound(n);

        FloatVector zero = FloatVector.zero(SPECIES);
        FloatVector half = FloatVector.broadcast(SPECIES, 0.5f);
        FloatVector one = FloatVector.broadcast(SPECIES, 1.0f);

        for (; i < upperBound; i += SPECIES.length()) {
            FloatVector s = FloatVector.fromArray(SPECIES, spots, i);
            FloatVector k = FloatVector.fromArray(SPECIES, strikes, i);
            FloatVector r = FloatVector.fromArray(SPECIES, rates, i);
            FloatVector v = FloatVector.fromArray(SPECIES, vols, i);
            FloatVector t = FloatVector.fromArray(SPECIES, expiries, i);

            VectorMask<Float> normalMask = t.compare(VectorOperators.GT, 0.0f)
                    .and(v.compare(VectorOperators.GT, 0.0f));

            // Replace non-normal lanes with safe dummy inputs to prevent div-by-zero / NaN in SIMD lanes.
            FloatVector safeT = t.blend(one, normalMask.not());
            FloatVector safeV = v.blend(one, normalMask.not());

            FloatVector sqrtT = safeT.lanewise(VectorOperators.SQRT);
            FloatVector volSqrtT = safeV.mul(sqrtT);
            FloatVector logSK = s.div(k).lanewise(VectorOperators.LOG);
            FloatVector drift = r.add(safeV.mul(safeV).mul(half)).mul(safeT);
            FloatVector d1 = logSK.add(drift).div(volSqrtT);
            FloatVector d2 = d1.sub(volSqrtT);
            FloatVector df = r.neg().mul(safeT).lanewise(VectorOperators.EXP);

            FloatVector result;
            if (type == OptionType.CALL) {
                FloatVector nd1 = normCdfVec(d1);
                FloatVector nd2 = normCdfVec(d2);
                result = s.mul(nd1).sub(k.mul(df).mul(nd2));
            } else {
                FloatVector nmd1 = normCdfVec(d1.neg());
                FloatVector nmd2 = normCdfVec(d2.neg());
                result = k.mul(df).mul(nmd2).sub(s.mul(nmd1));
            }

            // Compute edge-case lanes (T == 0 or sigma == 0) branchlessly via masks.
            if (!normalMask.allTrue()) {
                FloatVector fullDf = r.neg().mul(t).lanewise(VectorOperators.EXP);
                FloatVector edgeFwd = (type == OptionType.CALL)
                        ? s.sub(k.mul(fullDf)).max(zero)
                        : k.mul(fullDf).sub(s).max(zero);
                FloatVector edgeIntrinsic = (type == OptionType.CALL)
                        ? s.sub(k).max(zero)
                        : k.sub(s).max(zero);
                VectorMask<Float> expiredMask = t.compare(VectorOperators.LE, 0.0f);
                FloatVector edge = edgeFwd.blend(edgeIntrinsic, expiredMask);
                result = result.blend(edge, normalMask.not());
            }

            result.intoArray(outPrices, i);
        }

        // Scalar tail loop for remaining elements (n % 8 != 0)
        for (; i < n; i++) {
            outPrices[i] = (float) BlackScholesPricer.price(
                    spots[i], strikes[i], rates[i], vols[i], expiries[i], type);
        }
    }

    /**
     * Zero-copy off-heap batch pricing directly over FFM {@link MemorySegment} buffers.
     */
    public static void priceBatchOffHeap(
            MemorySegment spots,
            MemorySegment strikes,
            MemorySegment rates,
            MemorySegment vols,
            MemorySegment expiries,
            OptionType type,
            MemorySegment outPrices,
            int n
    ) {
        if (type == null) {
            throw new IllegalArgumentException("OptionType must not be null");
        }
        long reqBytes = (long) n * Float.BYTES;
        if (spots.byteSize() < reqBytes || strikes.byteSize() < reqBytes || rates.byteSize() < reqBytes
                || vols.byteSize() < reqBytes || expiries.byteSize() < reqBytes || outPrices.byteSize() < reqBytes) {
            throw new IllegalArgumentException("MemorySegments must all have byteSize >= " + reqBytes);
        }

        if (!SIMD_256_SUPPORTED) {
            for (int i = 0; i < n; i++) {
                long off = (long) i * Float.BYTES;
                float p = (float) BlackScholesPricer.price(
                        spots.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                        strikes.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                        rates.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                        vols.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                        expiries.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                        type
                );
                outPrices.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, off, p);
            }
            return;
        }

        int i = 0;
        int upperBound = SPECIES.loopBound(n);
        FloatVector zero = FloatVector.zero(SPECIES);
        FloatVector half = FloatVector.broadcast(SPECIES, 0.5f);
        FloatVector one = FloatVector.broadcast(SPECIES, 1.0f);

        for (; i < upperBound; i += SPECIES.length()) {
            long off = (long) i * Float.BYTES;
            FloatVector s = FloatVector.fromMemorySegment(SPECIES, spots, off, NATIVE_ORDER);
            FloatVector k = FloatVector.fromMemorySegment(SPECIES, strikes, off, NATIVE_ORDER);
            FloatVector r = FloatVector.fromMemorySegment(SPECIES, rates, off, NATIVE_ORDER);
            FloatVector v = FloatVector.fromMemorySegment(SPECIES, vols, off, NATIVE_ORDER);
            FloatVector t = FloatVector.fromMemorySegment(SPECIES, expiries, off, NATIVE_ORDER);

            VectorMask<Float> normalMask = t.compare(VectorOperators.GT, 0.0f)
                    .and(v.compare(VectorOperators.GT, 0.0f));
            FloatVector safeT = t.blend(one, normalMask.not());
            FloatVector safeV = v.blend(one, normalMask.not());

            FloatVector sqrtT = safeT.lanewise(VectorOperators.SQRT);
            FloatVector volSqrtT = safeV.mul(sqrtT);
            FloatVector d1 = s.div(k).lanewise(VectorOperators.LOG)
                    .add(r.add(safeV.mul(safeV).mul(half)).mul(safeT))
                    .div(volSqrtT);
            FloatVector d2 = d1.sub(volSqrtT);
            FloatVector df = r.neg().mul(safeT).lanewise(VectorOperators.EXP);

            FloatVector result = (type == OptionType.CALL)
                    ? s.mul(normCdfVec(d1)).sub(k.mul(df).mul(normCdfVec(d2)))
                    : k.mul(df).mul(normCdfVec(d2.neg())).sub(s.mul(normCdfVec(d1.neg())));

            if (!normalMask.allTrue()) {
                FloatVector fullDf = r.neg().mul(t).lanewise(VectorOperators.EXP);
                FloatVector edgeFwd = (type == OptionType.CALL)
                        ? s.sub(k.mul(fullDf)).max(zero)
                        : k.mul(fullDf).sub(s).max(zero);
                FloatVector edgeIntrinsic = (type == OptionType.CALL)
                        ? s.sub(k).max(zero)
                        : k.sub(s).max(zero);
                result = result.blend(edgeFwd.blend(edgeIntrinsic, t.compare(VectorOperators.LE, 0.0f)), normalMask.not());
            }

            result.intoMemorySegment(outPrices, off, NATIVE_ORDER);
        }

        for (; i < n; i++) {
            long off = (long) i * Float.BYTES;
            float p = (float) BlackScholesPricer.price(
                    spots.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                    strikes.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                    rates.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                    vols.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                    expiries.get(java.lang.foreign.ValueLayout.JAVA_FLOAT, off),
                    type
            );
            outPrices.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, off, p);
        }
    }

    /**
     * Vectorized standard normal CDF Phi(x) via A&amp;S 7.1.26 polynomial approximation.
     * Operates purely in SIMD registers across 8 float lanes.
     */
    static FloatVector normCdfVec(FloatVector x) {
        FloatVector one = FloatVector.broadcast(SPECIES, 1.0f);
        FloatVector half = FloatVector.broadcast(SPECIES, 0.5f);

        FloatVector z = x.mul(INV_SQRT_2);
        FloatVector absZ = z.abs();

        // t = 1 / (1 + P * |z|)
        FloatVector t = one.div(one.add(absZ.mul(P)));
        // Horner polynomial: (((((A5*t + A4)*t + A3)*t + A2)*t + A1)*t)
        FloatVector poly = t.mul(A5).add(A4)
                .mul(t).add(A3)
                .mul(t).add(A2)
                .mul(t).add(A1)
                .mul(t);

        FloatVector expNegZ2 = absZ.mul(absZ).neg().lanewise(VectorOperators.EXP);
        FloatVector erfAbs = one.sub(poly.mul(expNegZ2));

        VectorMask<Float> negMask = z.compare(VectorOperators.LT, 0.0f);
        FloatVector erfSigned = erfAbs.blend(erfAbs.neg(), negMask);

        return half.mul(one.add(erfSigned));
    }

    /**
     * Vectorized standard normal PDF phi(x) = exp(-0.5 * x^2) / sqrt(2*pi).
     */
    static FloatVector normPdfVec(FloatVector x) {
        return x.mul(x).mul(-0.5f).lanewise(VectorOperators.EXP).mul(INV_SQRT_2PI);
    }
}
