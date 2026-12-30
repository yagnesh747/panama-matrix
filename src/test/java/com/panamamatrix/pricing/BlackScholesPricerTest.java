package com.panamamatrix.pricing;

import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BlackScholesPricerTest {

    @Test
    void matchesKnownReferenceValues() {
        // Classic textbook benchmark: S=100, K=100, r=0.05, sigma=0.20, T=1.0
        OptionParams call = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        OptionParams put = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT);
        assertEquals(10.450583572185565, BlackScholesPricer.price(call), 1e-10);
        assertEquals(5.573526022256971, BlackScholesPricer.price(put), 1e-10);

        // Hull "Options, Futures, and Other Derivatives" Example: S=42, K=40, r=0.10, sigma=0.20, T=0.5
        OptionParams hullCall = new OptionParams(42.0, 40.0, 0.10, 0.20, 0.5, OptionType.CALL);
        OptionParams hullPut = new OptionParams(42.0, 40.0, 0.10, 0.20, 0.5, OptionType.PUT);
        assertEquals(4.759422392871532, BlackScholesPricer.price(hullCall), 1e-10);
        assertEquals(0.8085993729000922, BlackScholesPricer.price(hullPut), 1e-10);
    }

    @Test
    void satisfiesPutCallParityAcrossGrid() {
        double[] spots = {50.0, 80.0, 100.0, 125.0, 180.0};
        double[] strikes = {60.0, 100.0, 140.0};
        double[] rates = {-0.01, 0.0, 0.05, 0.12};
        double[] vols = {0.0, 0.05, 0.25, 0.80};
        double[] expiries = {0.0, 0.25, 1.0, 3.0};

        for (double s : spots) {
            for (double k : strikes) {
                for (double r : rates) {
                    for (double v : vols) {
                        for (double t : expiries) {
                            double c = BlackScholesPricer.price(s, k, r, v, t, OptionType.CALL);
                            double p = BlackScholesPricer.price(s, k, r, v, t, OptionType.PUT);
                            double residual = BlackScholesPricer.putCallParityResidual(c, p, s, k, r, t);
                            assertEquals(0.0, residual, 1e-10,
                                    () -> String.format("Parity violated for S=%s K=%s r=%s v=%s T=%s", s, k, r, v, t));
                        }
                    }
                }
            }
        }
    }

    @Test
    void handlesEdgeCasesZeroVolatilityAndExpiry() {
        // Expiry T = 0 -> intrinsic value
        assertEquals(15.0, BlackScholesPricer.price(115.0, 100.0, 0.05, 0.20, 0.0, OptionType.CALL), 1e-12);
        assertEquals(0.0, BlackScholesPricer.price(85.0, 100.0, 0.05, 0.20, 0.0, OptionType.CALL), 1e-12);
        assertEquals(15.0, BlackScholesPricer.price(85.0, 100.0, 0.05, 0.20, 0.0, OptionType.PUT), 1e-12);
        assertEquals(0.0, BlackScholesPricer.price(115.0, 100.0, 0.05, 0.20, 0.0, OptionType.PUT), 1e-12);

        // Zero volatility -> discounted deterministic forward payoff
        double expectedCall = Math.max(100.0 - 100.0 * Math.exp(-0.05 * 2.0), 0.0);
        assertEquals(expectedCall, BlackScholesPricer.price(100.0, 100.0, 0.05, 0.0, 2.0, OptionType.CALL), 1e-12);
        assertEquals(0.0, BlackScholesPricer.price(100.0, 100.0, 0.05, 0.0, 2.0, OptionType.PUT), 1e-12);

        double expectedPut = Math.max(120.0 * Math.exp(-0.05 * 1.0) - 100.0, 0.0);
        assertEquals(expectedPut, BlackScholesPricer.price(100.0, 120.0, 0.05, 0.0, 1.0, OptionType.PUT), 1e-12);
    }

    @Test
    void rejectsInvalidInputs() {
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(0.0, 100, 0.05, 0.2, 1.0, OptionType.CALL));
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(-10.0, 100, 0.05, 0.2, 1.0, OptionType.CALL));
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(100, 0.0, 0.05, 0.2, 1.0, OptionType.CALL));
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(100, 100, Double.NaN, 0.2, 1.0, OptionType.CALL));
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(100, 100, 0.05, -0.01, 1.0, OptionType.CALL));
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(100, 100, 0.05, 0.2, -0.5, OptionType.PUT));
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(100, 100, 0.05, Double.POSITIVE_INFINITY, 1.0, OptionType.CALL));
        assertThrows(IllegalArgumentException.class, () -> new OptionParams(100, 100, 0.05, 0.2, 1.0, null));
    }

    @Test
    void normCdfAccuracyAndSymmetry() {
        assertEquals(0.5, BlackScholesPricer.normCdf(0.0), 1e-15);
        assertEquals(0.8413447460685429, BlackScholesPricer.normCdf(1.0), 1e-14);
        assertEquals(0.9772498680518208, BlackScholesPricer.normCdf(2.0), 1e-14);
        assertEquals(0.9986501019683699, BlackScholesPricer.normCdf(3.0), 1e-14);
        assertEquals(0.9999997133484281, BlackScholesPricer.normCdf(5.0), 1e-14);
        for (double x : new double[]{0.1, 1.25, 2.5, 4.0, 6.0}) {
            assertEquals(1.0, BlackScholesPricer.normCdf(x) + BlackScholesPricer.normCdf(-x), 1e-14);
        }
    }

    @Test
    void monotoneInSpotAndVolatility() {
        double cLow = BlackScholesPricer.price(90.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        double cMid = BlackScholesPricer.price(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        double cHigh = BlackScholesPricer.price(110.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        assertTrue(cLow < cMid && cMid < cHigh);

        double pLow = BlackScholesPricer.price(90.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT);
        double pMid = BlackScholesPricer.price(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT);
        double pHigh = BlackScholesPricer.price(110.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT);
        assertTrue(pLow > pMid && pMid > pHigh);

        double cVolLow = BlackScholesPricer.price(100.0, 100.0, 0.05, 0.10, 1.0, OptionType.CALL);
        double cVolHigh = BlackScholesPricer.price(100.0, 100.0, 0.05, 0.40, 1.0, OptionType.CALL);
        assertTrue(cVolLow < cVolHigh);
    }
}
