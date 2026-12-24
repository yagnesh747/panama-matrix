package com.panamamatrix.pricing;

import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.PricingResult;

/**
 * Analytical Black-Scholes-Merton European option pricer (no dividends).
 *
 * <p>Formulas:
 * <pre>
 *   d1 = [ln(S / K) + (r + 0.5 * sigma^2) * T] / (sigma * sqrt(T))
 *   d2 = d1 - sigma * sqrt(T)
 *   C  = S * N(d1) - K * exp(-r * T) * N(d2)
 *   P  = K * exp(-r * T) * N(-d2) - S * N(-d1)
 * </pre>
 *
 * <p>Edge cases:
 * <ul>
 *     <li>{@code T == 0}: returns exact intrinsic value {@code max(S - K, 0)} or {@code max(K - S, 0)}.</li>
 *     <li>{@code sigma == 0}: returns deterministic discounted forward payoff.</li>
 * </ul>
 */
public final class BlackScholesPricer {

    private static final double INV_SQRT_2 = 1.0 / Math.sqrt(2.0);
    private static final double INV_SQRT_2PI = 1.0 / Math.sqrt(2.0 * Math.PI);
    private static final double TWO_OVER_SQRT_PI = 2.0 / Math.sqrt(Math.PI);

    private BlackScholesPricer() {
    }

    public static double price(OptionParams params) {
        if (params == null) {
            throw new IllegalArgumentException("OptionParams must not be null");
        }
        return price(
                params.spot(),
                params.strike(),
                params.rate(),
                params.volatility(),
                params.timeToExpiry(),
                params.type()
        );
    }

    public static double price(
            double spot,
            double strike,
            double rate,
            double volatility,
            double timeToExpiry,
            OptionType type
    ) {
        OptionParams.validate(spot, strike, rate, volatility, timeToExpiry, type);

        if (timeToExpiry == 0.0) {
            return type.payoff(spot, strike);
        }

        double discountFactor = Math.exp(-rate * timeToExpiry);
        if (volatility == 0.0) {
            double forwardPayoff = (type == OptionType.CALL)
                    ? spot - strike * discountFactor
                    : strike * discountFactor - spot;
            return Math.max(forwardPayoff, 0.0);
        }

        double volSqrtT = volatility * Math.sqrt(timeToExpiry);
        double d1 = (Math.log(spot / strike) + (rate + 0.5 * volatility * volatility) * timeToExpiry) / volSqrtT;
        double d2 = d1 - volSqrtT;

        if (type == OptionType.CALL) {
            return spot * normCdf(d1) - strike * discountFactor * normCdf(d2);
        } else {
            return strike * discountFactor * normCdf(-d2) - spot * normCdf(-d1);
        }
    }

    public static PricingResult priceWithStats(OptionParams params) {
        long start = System.nanoTime();
        double p = price(params);
        long elapsed = System.nanoTime() - start;
        return new PricingResult(p, p, 0.0, 0.0, 1L, elapsed, "Black-Scholes (Analytical)");
    }

    /**
     * Batch scalar pricing over contiguous float arrays (baseline for Week 2 SIMD comparisons).
     */
    public static void priceBatchScalar(
            float[] spots,
            float[] strikes,
            float[] rates,
            float[] vols,
            float[] expiries,
            OptionType type,
            float[] outPrices
    ) {
        int n = spots.length;
        if (strikes.length < n || rates.length < n || vols.length < n
                || expiries.length < n || outPrices.length < n) {
            throw new IllegalArgumentException("Input/output arrays must all have length >= " + n);
        }
        if (type == null) {
            throw new IllegalArgumentException("OptionType must not be null");
        }
        for (int i = 0; i < n; i++) {
            outPrices[i] = (float) price(spots[i], strikes[i], rates[i], vols[i], expiries[i], type);
        }
    }

    /**
     * Standard normal probability density function phi(x).
     */
    public static double normPdf(double x) {
        return INV_SQRT_2PI * Math.exp(-0.5 * x * x);
    }

    /**
     * High-precision standard normal cumulative distribution function Phi(x)
     * accurate to ~1e-15 across the entire floating-point domain.
     */
    public static double normCdf(double x) {
        if (Double.isNaN(x)) {
            return Double.NaN;
        }
        if (x <= -38.0) {
            return 0.0;
        }
        if (x >= 38.0) {
            return 1.0;
        }
        return 0.5 * erfc(-x * INV_SQRT_2);
    }

    /**
     * Complementary error function erfc(x) = 1 - erf(x), using a positive-term series near 0
     * and the Laplace continued fraction in the tails to avoid catastrophic cancellation.
     */
    public static double erfc(double x) {
        if (x < 0.0) {
            return 2.0 - erfc(-x);
        }
        if (x > 27.0) {
            return 0.0;
        }
        if (x < 2.2) {
            // Positive-term Taylor series for erf(x):
            // erf(x) = (2/sqrt(pi)) * exp(-x^2) * sum_{n=0}^inf (2^n * x^(2n+1)) / (1*3*...*(2n+1))
            double x2 = x * x;
            double term = x;
            double sum = term;
            for (int n = 1; n <= 120; n++) {
                term *= (2.0 * x2) / (2.0 * n + 1.0);
                sum += term;
                if (term <= sum * 1e-16) {
                    break;
                }
            }
            double erf = TWO_OVER_SQRT_PI * Math.exp(-x2) * sum;
            return Math.max(0.0, 1.0 - erf);
        }
        // Laplace continued fraction for erfc(x) (all terms positive):
        // erfc(x) = exp(-x^2) / sqrt(pi) * 1 / (x + (1/2)/(x + 1/(x + (3/2)/(x + ...))))
        // Evaluated using the modified Lentz algorithm.
        final double tiny = 1e-300;
        double f = x;
        if (f == 0.0) {
            f = tiny;
        }
        double c = f;
        double d = 0.0;
        for (int n = 1; n <= 120; n++) {
            double a = 0.5 * n;
            double b = x;
            d = b + a * d;
            if (Math.abs(d) < tiny) {
                d = tiny;
            }
            c = b + a / c;
            if (Math.abs(c) < tiny) {
                c = tiny;
            }
            d = 1.0 / d;
            double delta = c * d;
            f *= delta;
            if (Math.abs(delta - 1.0) <= 1e-15) {
                break;
            }
        }
        return (Math.exp(-x * x) / Math.sqrt(Math.PI)) / f;
    }

    /**
     * Put-call parity residual: (C - P) - (S - K * exp(-r * T)).
     */
    public static double putCallParityResidual(
            double callPrice,
            double putPrice,
            double spot,
            double strike,
            double rate,
            double timeToExpiry
    ) {
        return (callPrice - putPrice) - (spot - strike * Math.exp(-rate * timeToExpiry));
    }
}
