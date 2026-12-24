package com.panamamatrix.model;

/**
 * First- and second-order Black-Scholes Greeks for a European vanilla option.
 *
 * <p>Units:
 * <ul>
 *     <li>{@code delta}: dV / dS (price change per 1.0 unit move in underlying spot; dimensionless)</li>
 *     <li>{@code gamma}: d^2V / dS^2 (delta change per 1.0 unit move in spot)</li>
 *     <li>{@code vega}: dV / d(sigma) (price change per 1.00 = 100 vol points; use {@link #vegaPerPercent()} for per 1% vol)</li>
 *     <li>{@code thetaPerYear}: dV / dT = -dV / dt (annualized time decay in currency units per year)</li>
 *     <li>{@code thetaPerDay}: {@code thetaPerYear / 365.0} (time decay per calendar day)</li>
 * </ul>
 */
public record GreeksResult(
        double delta,
        double gamma,
        double vega,
        double thetaPerYear,
        double thetaPerDay
) {
    public static final double DAYS_PER_YEAR = 365.0;

    public double vegaPerPercent() {
        return vega * 0.01;
    }

    public static GreeksResult ofAnnualTheta(double delta, double gamma, double vega, double thetaPerYear) {
        return new GreeksResult(delta, gamma, vega, thetaPerYear, thetaPerYear / DAYS_PER_YEAR);
    }
}
