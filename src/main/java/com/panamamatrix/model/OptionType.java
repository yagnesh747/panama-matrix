package com.panamamatrix.model;

/**
 * European option exercise type.
 */
public enum OptionType {
    CALL,
    PUT;

    public static OptionType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Option type must not be null or blank");
        }
        return switch (raw.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "CALL", "C" -> CALL;
            case "PUT", "P" -> PUT;
            default -> throw new IllegalArgumentException("Unsupported option type: " + raw + " (expected CALL or PUT)");
        };
    }

    /**
     * Intrinsic payoff at expiry for a given terminal spot price and strike.
     */
    public double payoff(double terminalSpot, double strike) {
        return this == CALL
                ? Math.max(terminalSpot - strike, 0.0)
                : Math.max(strike - terminalSpot, 0.0);
    }
}
