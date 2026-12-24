package com.panamamatrix.pricing;

import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/**
 * Analytical, finite-difference, and SIMD-vectorized Black-Scholes Greeks calculator
 * (Delta, Gamma, Vega, Theta) for European calls and puts.
 *
 * <p>Units (see {@link GreeksResult}):
 * <ul>
 *     <li>Delta: dV / dS (dimensionless)</li>
 *     <li>Gamma: d^2V / dS^2 (per 1.0 spot unit squared)</li>
 *     <li>Vega: dV / d(sigma) (per 1.00 = 100% volatility move)</li>
 *     <li>Theta: per calendar year ({@code thetaPerYear}) and per calendar day ({@code thetaPerYear / 365.0})</li>
 * </ul>
 */
public final class GreeksCalculator {

    private static final VectorSpecies<Float> SPECIES = FloatVector.SPECIES_256;
    private static final boolean SIMD_256_SUPPORTED = FloatVector.SPECIES_PREFERRED.vectorBitSize() >= 256;
    private static final float INV_DAYS_PER_YEAR = (float) (1.0 / GreeksResult.DAYS_PER_YEAR);

    private GreeksCalculator() {
    }

    /**
     * Analytical scalar Greeks for a single option.
     */
    public static GreeksResult calculate(OptionParams params) {
        if (params == null) {
            throw new IllegalArgumentException("OptionParams must not be null");
        }
        return calculate(
                params.spot(),
                params.strike(),
                params.rate(),
                params.volatility(),
                params.timeToExpiry(),
                params.type()
        );
    }

    public static GreeksResult calculate(
            double spot,
            double strike,
            double rate,
            double volatility,
            double timeToExpiry,
            OptionType type
    ) {
        OptionParams.validate(spot, strike, rate, volatility, timeToExpiry, type);

        if (timeToExpiry == 0.0) {
            double delta;
            if (type == OptionType.CALL) {
                delta = spot > strike ? 1.0 : (spot < strike ? 0.0 : 0.5);
            } else {
                delta = spot < strike ? -1.0 : (spot > strike ? 0.0 : -0.5);
            }
            return GreeksResult.ofAnnualTheta(delta, 0.0, 0.0, 0.0);
        }

        double discountFactor = Math.exp(-rate * timeToExpiry);
        if (volatility == 0.0) {
            double fwd = strike * discountFactor;
            if (type == OptionType.CALL) {
                double delta = spot > fwd ? 1.0 : (spot < fwd ? 0.0 : 0.5);
                double theta = spot > fwd ? -rate * fwd : 0.0;
                return GreeksResult.ofAnnualTheta(delta, 0.0, 0.0, theta);
            } else {
                double delta = spot < fwd ? -1.0 : (spot > fwd ? 0.0 : -0.5);
                double theta = spot < fwd ? rate * fwd : 0.0;
                return GreeksResult.ofAnnualTheta(delta, 0.0, 0.0, theta);
            }
        }

        double sqrtT = Math.sqrt(timeToExpiry);
        double volSqrtT = volatility * sqrtT;
        double d1 = (Math.log(spot / strike) + (rate + 0.5 * volatility * volatility) * timeToExpiry) / volSqrtT;
        double d2 = d1 - volSqrtT;
        double pdfD1 = BlackScholesPricer.normPdf(d1);

        double gamma = pdfD1 / (spot * volSqrtT);
        double vega = spot * pdfD1 * sqrtT;
        double decayTerm = -(spot * pdfD1 * volatility) / (2.0 * sqrtT);

        double delta;
        double thetaPerYear;
        if (type == OptionType.CALL) {
            delta = BlackScholesPricer.normCdf(d1);
            thetaPerYear = decayTerm - rate * strike * discountFactor * BlackScholesPricer.normCdf(d2);
        } else {
            delta = BlackScholesPricer.normCdf(d1) - 1.0;
            thetaPerYear = decayTerm + rate * strike * discountFactor * BlackScholesPricer.normCdf(-d2);
        }
        return GreeksResult.ofAnnualTheta(delta, gamma, vega, thetaPerYear);
    }

    /**
     * Zero-allocation fused Black-Scholes price and Greeks calculation written directly into
     * caller-provided primitive arrays at {@code index}.
     *
     * <p>Reuses {@code d1}, {@code d2}, {@code sqrtT}, {@code discountFactor}, and {@code normCdf}
     * in a single pass—cutting transcendental math work roughly in half and eliminating the
     * per-tick {@link GreeksResult} allocation on the Disruptor consumer hot path.
     */
    public static void calculatePriceAndGreeksInto(
            double spot,
            double strike,
            double rate,
            double volatility,
            double timeToExpiry,
            OptionType type,
            int index,
            double[] outSpot,
            double[] outPrice,
            double[] outDelta,
            double[] outGamma,
            double[] outVega,
            double[] outThetaPerDay
    ) {
        OptionParams.validate(spot, strike, rate, volatility, timeToExpiry, type);
        outSpot[index] = spot;

        if (timeToExpiry == 0.0) {
            outPrice[index] = type.payoff(spot, strike);
            outDelta[index] = type == OptionType.CALL
                    ? (spot > strike ? 1.0 : (spot < strike ? 0.0 : 0.5))
                    : (spot < strike ? -1.0 : (spot > strike ? 0.0 : -0.5));
            outGamma[index] = 0.0;
            outVega[index] = 0.0;
            outThetaPerDay[index] = 0.0;
            return;
        }

        double discountFactor = Math.exp(-rate * timeToExpiry);
        if (volatility == 0.0) {
            double fwd = strike * discountFactor;
            if (type == OptionType.CALL) {
                outPrice[index] = Math.max(spot - fwd, 0.0);
                outDelta[index] = spot > fwd ? 1.0 : (spot < fwd ? 0.0 : 0.5);
                outThetaPerDay[index] = (spot > fwd ? -rate * fwd : 0.0) / GreeksResult.DAYS_PER_YEAR;
            } else {
                outPrice[index] = Math.max(fwd - spot, 0.0);
                outDelta[index] = spot < fwd ? -1.0 : (spot > fwd ? 0.0 : -0.5);
                outThetaPerDay[index] = (spot < fwd ? rate * fwd : 0.0) / GreeksResult.DAYS_PER_YEAR;
            }
            outGamma[index] = 0.0;
            outVega[index] = 0.0;
            return;
        }

        double sqrtT = Math.sqrt(timeToExpiry);
        double volSqrtT = volatility * sqrtT;
        double d1 = (Math.log(spot / strike) + (rate + 0.5 * volatility * volatility) * timeToExpiry) / volSqrtT;
        double d2 = d1 - volSqrtT;
        double pdfD1 = BlackScholesPricer.normPdf(d1);
        double nd1 = BlackScholesPricer.normCdf(d1);
        double nd2 = BlackScholesPricer.normCdf(d2);
        double strikeDf = strike * discountFactor;
        double decayTerm = -(spot * pdfD1 * volatility) / (2.0 * sqrtT);

        outGamma[index] = pdfD1 / (spot * volSqrtT);
        outVega[index] = spot * pdfD1 * sqrtT;

        if (type == OptionType.CALL) {
            outPrice[index] = spot * nd1 - strikeDf * nd2;
            outDelta[index] = nd1;
            outThetaPerDay[index] = (decayTerm - rate * strikeDf * nd2) / GreeksResult.DAYS_PER_YEAR;
        } else {
            double nmd1 = 1.0 - nd1;
            double nmd2 = 1.0 - nd2;
            outPrice[index] = strikeDf * nmd2 - spot * nmd1;
            outDelta[index] = nd1 - 1.0;
            outThetaPerDay[index] = (decayTerm + rate * strikeDf * nmd2) / GreeksResult.DAYS_PER_YEAR;
        }
    }

    /**
     * Central finite-difference Greeks for independent numerical verification.
     */
    public static GreeksResult calculateFiniteDifference(OptionParams params) {
        if (params == null) {
            throw new IllegalArgumentException("OptionParams must not be null");
        }
        double s = params.spot();
        double k = params.strike();
        double r = params.rate();
        double v = params.volatility();
        double t = params.timeToExpiry();
        OptionType type = params.type();

        double dS = Math.max(1e-4, s * 1e-4);
        double pUp = BlackScholesPricer.price(s + dS, k, r, v, t, type);
        double pMid = BlackScholesPricer.price(s, k, r, v, t, type);
        double pDown = BlackScholesPricer.price(s - dS, k, r, v, t, type);

        double delta = (pUp - pDown) / (2.0 * dS);
        double gamma = (pUp - 2.0 * pMid + pDown) / (dS * dS);

        double vega;
        if (v > 1e-4) {
            double dV = 1e-4;
            double vUp = BlackScholesPricer.price(s, k, r, v + dV, t, type);
            double vDown = BlackScholesPricer.price(s, k, r, v - dV, t, type);
            vega = (vUp - vDown) / (2.0 * dV);
        } else {
            double dV = 1e-4;
            vega = (BlackScholesPricer.price(s, k, r, v + dV, t, type) - pMid) / dV;
        }

        double thetaPerYear;
        if (t > 1e-4) {
            double dT = Math.min(1e-5, t * 0.25);
            double tMore = BlackScholesPricer.price(s, k, r, v, t + dT, type);
            double tLess = BlackScholesPricer.price(s, k, r, v, t - dT, type);
            // Theta = -dV / dT (since remaining time shrinks as calendar time advances)
            thetaPerYear = -(tMore - tLess) / (2.0 * dT);
        } else {
            thetaPerYear = 0.0;
        }

        return GreeksResult.ofAnnualTheta(delta, gamma, vega, thetaPerYear);
    }

    /**
     * Batch scalar Greeks into contiguous float arrays.
     */
    public static void calculateBatchScalar(
            float[] spots,
            float[] strikes,
            float[] rates,
            float[] vols,
            float[] expiries,
            OptionType type,
            float[] outDelta,
            float[] outGamma,
            float[] outVega,
            float[] outThetaPerYear,
            float[] outThetaPerDay
    ) {
        int n = spots.length;
        validateBatchLengths(n, strikes, rates, vols, expiries, outDelta, outGamma, outVega, outThetaPerYear, outThetaPerDay, type);
        for (int i = 0; i < n; i++) {
            GreeksResult g = calculate(spots[i], strikes[i], rates[i], vols[i], expiries[i], type);
            outDelta[i] = (float) g.delta();
            outGamma[i] = (float) g.gamma();
            outVega[i] = (float) g.vega();
            outThetaPerYear[i] = (float) g.thetaPerYear();
            outThetaPerDay[i] = (float) g.thetaPerDay();
        }
    }

    /**
     * Batch vectorized Greeks using {@link FloatVector#SPECIES_256} with scalar tail and fallback.
     */
    public static void calculateBatchVectorized(
            float[] spots,
            float[] strikes,
            float[] rates,
            float[] vols,
            float[] expiries,
            OptionType type,
            float[] outDelta,
            float[] outGamma,
            float[] outVega,
            float[] outThetaPerYear,
            float[] outThetaPerDay
    ) {
        calculateBatchVectorized(spots, strikes, rates, vols, expiries, type,
                outDelta, outGamma, outVega, outThetaPerYear, outThetaPerDay, false);
    }

    public static void calculateBatchVectorized(
            float[] spots,
            float[] strikes,
            float[] rates,
            float[] vols,
            float[] expiries,
            OptionType type,
            float[] outDelta,
            float[] outGamma,
            float[] outVega,
            float[] outThetaPerYear,
            float[] outThetaPerDay,
            boolean forceScalarFallback
    ) {
        int n = spots.length;
        validateBatchLengths(n, strikes, rates, vols, expiries, outDelta, outGamma, outVega, outThetaPerYear, outThetaPerDay, type);

        if (forceScalarFallback || !SIMD_256_SUPPORTED) {
            calculateBatchScalar(spots, strikes, rates, vols, expiries, type,
                    outDelta, outGamma, outVega, outThetaPerYear, outThetaPerDay);
            return;
        }

        int i = 0;
        int upper = SPECIES.loopBound(n);
        FloatVector zero = FloatVector.zero(SPECIES);
        FloatVector half = FloatVector.broadcast(SPECIES, 0.5f);
        FloatVector one = FloatVector.broadcast(SPECIES, 1.0f);
        FloatVector two = FloatVector.broadcast(SPECIES, 2.0f);

        for (; i < upper; i += SPECIES.length()) {
            FloatVector s = FloatVector.fromArray(SPECIES, spots, i);
            FloatVector k = FloatVector.fromArray(SPECIES, strikes, i);
            FloatVector r = FloatVector.fromArray(SPECIES, rates, i);
            FloatVector v = FloatVector.fromArray(SPECIES, vols, i);
            FloatVector t = FloatVector.fromArray(SPECIES, expiries, i);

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
            FloatVector pdfD1 = VectorizedPricingEngine.normPdfVec(d1);
            FloatVector df = r.neg().mul(safeT).lanewise(VectorOperators.EXP);

            FloatVector gamma = pdfD1.div(s.mul(volSqrtT));
            FloatVector vega = s.mul(pdfD1).mul(sqrtT);
            FloatVector decay = s.mul(pdfD1).mul(safeV).div(sqrtT.mul(two)).neg();

            FloatVector delta;
            FloatVector thetaYr;
            if (type == OptionType.CALL) {
                delta = VectorizedPricingEngine.normCdfVec(d1);
                thetaYr = decay.sub(r.mul(k).mul(df).mul(VectorizedPricingEngine.normCdfVec(d2)));
            } else {
                delta = VectorizedPricingEngine.normCdfVec(d1).sub(one);
                thetaYr = decay.add(r.mul(k).mul(df).mul(VectorizedPricingEngine.normCdfVec(d2.neg())));
            }

            // Override edge-case lanes with exact scalar results for T==0 or sigma==0.
            if (!normalMask.allTrue()) {
                float[] td = new float[SPECIES.length()];
                float[] tg = new float[SPECIES.length()];
                float[] tv = new float[SPECIES.length()];
                float[] tt = new float[SPECIES.length()];
                delta.intoArray(td, 0);
                gamma.intoArray(tg, 0);
                vega.intoArray(tv, 0);
                thetaYr.intoArray(tt, 0);
                for (int lane = 0; lane < SPECIES.length(); lane++) {
                    if (!normalMask.laneIsSet(lane)) {
                        int idx = i + lane;
                        GreeksResult edge = calculate(spots[idx], strikes[idx], rates[idx], vols[idx], expiries[idx], type);
                        td[lane] = (float) edge.delta();
                        tg[lane] = (float) edge.gamma();
                        tv[lane] = (float) edge.vega();
                        tt[lane] = (float) edge.thetaPerYear();
                    }
                }
                delta = FloatVector.fromArray(SPECIES, td, 0);
                gamma = FloatVector.fromArray(SPECIES, tg, 0);
                vega = FloatVector.fromArray(SPECIES, tv, 0);
                thetaYr = FloatVector.fromArray(SPECIES, tt, 0);
            }

            delta.intoArray(outDelta, i);
            gamma.intoArray(outGamma, i);
            vega.intoArray(outVega, i);
            thetaYr.intoArray(outThetaPerYear, i);
            thetaYr.mul(INV_DAYS_PER_YEAR).intoArray(outThetaPerDay, i);
        }

        // Scalar tail
        for (; i < n; i++) {
            GreeksResult g = calculate(spots[i], strikes[i], rates[i], vols[i], expiries[i], type);
            outDelta[i] = (float) g.delta();
            outGamma[i] = (float) g.gamma();
            outVega[i] = (float) g.vega();
            outThetaPerYear[i] = (float) g.thetaPerYear();
            outThetaPerDay[i] = (float) g.thetaPerDay();
        }
    }

    private static void validateBatchLengths(
            int n,
            float[] strikes,
            float[] rates,
            float[] vols,
            float[] expiries,
            float[] outDelta,
            float[] outGamma,
            float[] outVega,
            float[] outThetaPerYear,
            float[] outThetaPerDay,
            OptionType type
    ) {
        if (type == null) {
            throw new IllegalArgumentException("OptionType must not be null");
        }
        if (strikes.length < n || rates.length < n || vols.length < n || expiries.length < n
                || outDelta.length < n || outGamma.length < n || outVega.length < n
                || outThetaPerYear.length < n || outThetaPerDay.length < n) {
            throw new IllegalArgumentException("All input/output arrays must have length >= " + n);
        }
    }
}
