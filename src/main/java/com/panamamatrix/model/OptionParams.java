package com.panamamatrix.model;

/**
 * Immutable parameters defining a European vanilla option under Black-Scholes assumptions.
 *
 * @param spot         current underlying price S (&gt; 0, finite)
 * @param strike       option strike price K (&gt; 0, finite)
 * @param rate         continuously compounded risk-free rate r (annualized, finite)
 * @param volatility   annualized volatility sigma (&gt;= 0, finite)
 * @param timeToExpiry time to expiration T in years (&gt;= 0, finite)
 * @param type         CALL or PUT
 */
public record OptionParams(
        double spot,
        double strike,
        double rate,
        double volatility,
        double timeToExpiry,
        OptionType type
) {
    public OptionParams {
        validate(spot, strike, rate, volatility, timeToExpiry, type);
    }

    public static void validate(
            double spot,
            double strike,
            double rate,
            double volatility,
            double timeToExpiry,
            OptionType type
    ) {
        if (!Double.isFinite(spot) || spot <= 0.0) {
            throw new IllegalArgumentException("Spot price must be finite and > 0, got: " + spot);
        }
        if (!Double.isFinite(strike) || strike <= 0.0) {
            throw new IllegalArgumentException("Strike price must be finite and > 0, got: " + strike);
        }
        if (!Double.isFinite(rate)) {
            throw new IllegalArgumentException("Risk-free rate must be finite, got: " + rate);
        }
        if (!Double.isFinite(volatility) || volatility < 0.0) {
            throw new IllegalArgumentException("Volatility must be finite and >= 0, got: " + volatility);
        }
        if (!Double.isFinite(timeToExpiry) || timeToExpiry < 0.0) {
            throw new IllegalArgumentException("Time to expiry must be finite and >= 0, got: " + timeToExpiry);
        }
        if (type == null) {
            throw new IllegalArgumentException("Option type must not be null");
        }
    }
}
