package com.panamamatrix.model;

/**
 * Result of pricing a European option via Black-Scholes or Monte Carlo.
 *
 * @param price            estimated option price
 * @param referencePrice   analytical Black-Scholes reference price (NaN if not computed)
 * @param absoluteError    |price - referencePrice| (0.0 for analytical BS)
 * @param standardError    Monte Carlo standard error (0.0 for analytical BS)
 * @param paths            number of simulation paths (1 for analytical BS)
 * @param elapsedNanos     wall-clock duration in nanoseconds
 * @param method           human-readable pricing method label
 */
public record PricingResult(
        double price,
        double referencePrice,
        double absoluteError,
        double standardError,
        long paths,
        long elapsedNanos,
        String method
) {
    public double elapsedMillis() {
        return elapsedNanos / 1_000_000.0;
    }

    public double throughputPerSecond() {
        if (elapsedNanos <= 0) {
            return Double.POSITIVE_INFINITY;
        }
        return (paths * 1_000_000_000.0) / elapsedNanos;
    }

    public double zScore() {
        if (standardError <= 0.0 || !Double.isFinite(standardError)) {
            return 0.0;
        }
        return absoluteError / standardError;
    }
}
