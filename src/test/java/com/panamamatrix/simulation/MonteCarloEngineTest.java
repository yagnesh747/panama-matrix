package com.panamamatrix.simulation;

import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import com.panamamatrix.model.PricingResult;
import com.panamamatrix.pricing.BlackScholesPricer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MonteCarloEngineTest {

    @Test
    void agreesWithBlackScholesWithinThreeStandardErrors() {
        OptionParams[] cases = {
                new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL),
                new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT),
                new OptionParams(120.0, 100.0, 0.04, 0.30, 0.5, OptionType.CALL),
                new OptionParams(85.0, 100.0, 0.03, 0.25, 2.0, OptionType.PUT)
        };

        for (OptionParams params : cases) {
            PricingResult antithetic = MonteCarloEngine.priceScalar(params, 200_000, 12345L, true);
            assertTrue(antithetic.standardError() > 0.0);
            assertTrue(antithetic.zScore() <= 3.0,
                    () -> String.format("Antithetic MC %s deviated by %.3f SE (price=%.6f, bs=%.6f, se=%.6f)",
                            params, antithetic.zScore(), antithetic.price(), antithetic.referencePrice(),
                            antithetic.standardError()));

            PricingResult standard = MonteCarloEngine.priceScalar(params, 200_000, 12345L, false);
            assertTrue(standard.standardError() > 0.0);
            assertTrue(standard.zScore() <= 3.0,
                    () -> String.format("Standard MC %s deviated by %.3f SE (price=%.6f, bs=%.6f, se=%.6f)",
                            params, standard.zScore(), standard.price(), standard.referencePrice(),
                            standard.standardError()));
        }
    }

    @Test
    void antitheticReducesStandardErrorForMonotonicPayoff() {
        OptionParams call = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        PricingResult standard = MonteCarloEngine.priceScalar(call, 200_000, 777L, false);
        PricingResult antithetic = MonteCarloEngine.priceScalar(call, 200_000, 777L, true);
        assertTrue(antithetic.standardError() < standard.standardError(),
                () -> "Expected antithetic SE < standard SE, got "
                        + antithetic.standardError() + " vs " + standard.standardError());
    }

    @Test
    void seededRunsAreDeterministic() {
        OptionParams params = new OptionParams(100.0, 105.0, 0.05, 0.22, 0.75, OptionType.CALL);
        PricingResult r1 = MonteCarloEngine.priceScalar(params, 50_000, 999L, true);
        PricingResult r2 = MonteCarloEngine.priceScalar(params, 50_000, 999L, true);
        assertEquals(r1.price(), r2.price(), 0.0);
        assertEquals(r1.standardError(), r2.standardError(), 0.0);
    }

    @Test
    void deterministicEdgeCasesMatchBlackScholesExactly() {
        OptionParams zeroVol = new OptionParams(100.0, 95.0, 0.05, 0.0, 1.0, OptionType.CALL);
        PricingResult r1 = MonteCarloEngine.priceScalar(zeroVol, 10_000, 1L, true);
        assertEquals(BlackScholesPricer.price(zeroVol), r1.price(), 1e-12);
        assertEquals(0.0, r1.standardError(), 0.0);

        OptionParams expired = new OptionParams(85.0, 100.0, 0.05, 0.20, 0.0, OptionType.PUT);
        PricingResult r2 = MonteCarloEngine.priceScalar(expired, 10_000, 1L, false);
        assertEquals(15.0, r2.price(), 1e-12);
        assertEquals(0.0, r2.standardError(), 0.0);
    }

    @Test
    void rejectsInvalidPathCount() {
        OptionParams p = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        assertThrows(IllegalArgumentException.class, () -> MonteCarloEngine.priceScalar(p, 0));
        assertThrows(IllegalArgumentException.class, () -> MonteCarloEngine.priceScalar(p, -50));
        assertThrows(IllegalArgumentException.class, () -> MonteCarloEngine.priceScalar(null, 100));
    }

    @Test
    void oddPathCountAntitheticMatchesBlackScholes() {
        OptionParams params = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        PricingResult r = MonteCarloEngine.priceScalar(params, 100_001, 42L, true);
        assertEquals(100_001L, r.paths());
        assertTrue(Double.isFinite(r.standardError()) && r.standardError() > 0.0);
        assertTrue(r.zScore() <= 3.0);
    }
}
