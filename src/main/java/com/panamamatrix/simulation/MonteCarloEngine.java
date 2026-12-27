package com.panamamatrix.simulation;

import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.PricingResult;
import com.panamamatrix.pricing.BlackScholesPricer;

import java.util.SplittableRandom;

/**
 * Scalar Monte Carlo pricing engine for European vanilla options under Geometric Brownian Motion.
 *
 * <p>Terminal price formula:
 * <pre>
 *   S_T = S_0 * exp((r - 0.5 * sigma^2) * T + sigma * sqrt(T) * Z),   Z ~ N(0, 1)
 * </pre>
 * 
 * <p>Uses online Welford-style variance and mean accumulation to prevent catastrophic cancellation
 * across millions of paths, providing robust standard error estimation.
 */
public final class MonteCarloEngine {

    private static final double TWO_PI = 2.0 * Math.PI;
    private static final long DEFAULT_SEED = 42L;

    private MonteCarloEngine() {
    }

    public static PricingResult priceScalar(OptionParams params, int numPaths) {
        return priceScalar(params, numPaths, DEFAULT_SEED, true);
    }

    public static PricingResult priceScalar(OptionParams params, int numPaths, long seed, boolean antithetic) {
        if (params == null) {
            throw new IllegalArgumentException("OptionParams must not be null");
        }
        if (numPaths <= 0) {
            throw new IllegalArgumentException("numPaths must be > 0, got: " + numPaths);
        }

        double reference = BlackScholesPricer.price(params);
        long startNanos = System.nanoTime();

        double spot = params.spot();
        double strike = params.strike();
        double rate = params.rate();
        double vol = params.volatility();
        double expiry = params.timeToExpiry();

        if (expiry == 0.0 || vol == 0.0) {
            long elapsed = System.nanoTime() - startNanos;
            return new PricingResult(
                    reference,
                    reference,
                    0.0,
                    0.0,
                    numPaths,
                    elapsed,
                    antithetic ? "Monte Carlo Scalar (Antithetic, deterministic edge)" : "Monte Carlo Scalar (deterministic edge)"
            );
        }

        double discountFactor = Math.exp(-rate * expiry);
        double drift = (rate - 0.5 * vol * vol) * expiry;
        double diffusion = vol * Math.sqrt(expiry);

        SplittableRandom rng = new SplittableRandom(seed);

        double mean = 0.0;
        double m2 = 0.0;
        long count = 0L;

        if (antithetic) {
            int pairs = (numPaths + 1) / 2;
            double zSpare = 0.0;
            boolean hasSpare = false;

            for (int i = 0; i < pairs; i++) {
                double z;
                if (hasSpare) {
                    z = zSpare;
                    hasSpare = false;
                } else {
                    double u1 = nextOpenUnit(rng);
                    double u2 = rng.nextDouble();
                    double r = Math.sqrt(-2.0 * Math.log(u1));
                    double theta = TWO_PI * u2;
                    z = r * Math.cos(theta);
                    zSpare = r * Math.sin(theta);
                    hasSpare = true;
                }

                double sPos = spot * Math.exp(drift + diffusion * z);
                double pPos = params.type().payoff(sPos, strike) * discountFactor;

                if (count + 2L <= numPaths) {
                    double sNeg = spot * Math.exp(drift - diffusion * z);
                    double pNeg = params.type().payoff(sNeg, strike) * discountFactor;
                    double pairMean = 0.5 * (pPos + pNeg);
                    
                    // Update Welford's M2 for the pair mean (weighting 2 effective paths)
                    count += 2L;
                    double delta1 = pairMean - mean;
                    mean += delta1 / count;
                    double delta2 = pairMean - mean;
                    m2 += delta1 * delta2 * 2.0;
                } else {
                    count += 1L;
                    double delta = pPos - mean;
                    mean += delta / count;
                    m2 += delta * (pPos - mean);
                }
            }

            double variance = (count > 1) ? Math.max(0.0, m2 / (count - 1)) : 0.0;
            double standardError = (pairs > 1) ? Math.sqrt(variance / pairs) : 0.0;
            long elapsed = System.nanoTime() - startNanos;

            return new PricingResult(
                    mean,
                    reference,
                    Math.abs(mean - reference),
                    standardError,
                    count,
                    elapsed,
                    "Monte Carlo Scalar (Antithetic)"
            );
        } else {
            double zSpare = 0.0;
            boolean hasSpare = false;

            for (int i = 0; i < numPaths; i++) {
                double z;
                if (hasSpare) {
                    z = zSpare;
                    hasSpare = false;
                } else {
                    double u1 = nextOpenUnit(rng);
                    double u2 = rng.nextDouble();
                    double r = Math.sqrt(-2.0 * Math.log(u1));
                    double theta = TWO_PI * u2;
                    z = r * Math.cos(theta);
                    zSpare = r * Math.sin(theta);
                    hasSpare = true;
                }

                double terminalSpot = spot * Math.exp(drift + diffusion * z);
                double payoff = params.type().payoff(terminalSpot, strike) * discountFactor;

                count++;
                double delta = payoff - mean;
                mean += delta / count;
                m2 += delta * (payoff - mean);
            }

            double variance = (count > 1) ? Math.max(0.0, m2 / (count - 1)) : 0.0;
            double standardError = (count > 1) ? Math.sqrt(variance / count) : 0.0;
            long elapsed = System.nanoTime() - startNanos;

            return new PricingResult(
                    mean,
                    reference,
                    Math.abs(mean - reference),
                    standardError,
                    numPaths,
                    elapsed,
                    "Monte Carlo Scalar (Standard)"
            );
        }
    }

    /**
     * Generates a uniform double strictly in (0, 1] so {@code Math.log(u1)} is never {@code -Infinity}.
     */
    private static double nextOpenUnit(SplittableRandom rng) {
        double u = rng.nextDouble();
        return u == 0.0 ? Double.MIN_VALUE : u;
    }
}
