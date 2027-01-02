package com.panamamatrix.pricing;

import com.panamamatrix.model.GreeksResult;
import com.panamamatrix.model.OptionParams;
import com.panamamatrix.model.OptionType;
import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class GreeksCalculatorTest {

    @Test
    void analyticalMatchesFiniteDifferencesForCallsAndPuts() {
        OptionParams[] cases = {
                new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL),
                new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT),
                new OptionParams(125.0, 100.0, 0.04, 0.30, 0.75, OptionType.CALL),
                new OptionParams(80.0, 100.0, 0.03, 0.25, 1.5, OptionType.PUT),
                new OptionParams(42.0, 40.0, 0.10, 0.20, 0.5, OptionType.CALL),
                new OptionParams(42.0, 40.0, 0.10, 0.20, 0.5, OptionType.PUT)
        };

        for (OptionParams p : cases) {
            GreeksResult analytic = GreeksCalculator.calculate(p);
            GreeksResult fd = GreeksCalculator.calculateFiniteDifference(p);

            assertEquals(fd.delta(), analytic.delta(), 1e-4, () -> "Delta mismatch for " + p);
            assertEquals(fd.gamma(), analytic.gamma(), 1e-4, () -> "Gamma mismatch for " + p);
            assertEquals(fd.vega(), analytic.vega(), 1e-3, () -> "Vega mismatch for " + p);
            assertEquals(fd.thetaPerYear(), analytic.thetaPerYear(), 1e-3, () -> "Theta/yr mismatch for " + p);
            assertEquals(analytic.thetaPerYear() / 365.0, analytic.thetaPerDay(), 1e-12);
        }
    }

    @Test
    void callPutGreekIdentitiesHold() {
        OptionParams call = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL);
        OptionParams put = new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT);
        GreeksResult gc = GreeksCalculator.calculate(call);
        GreeksResult gp = GreeksCalculator.calculate(put);

        // Call Delta - Put Delta = 1
        assertEquals(1.0, gc.delta() - gp.delta(), 1e-12);
        // Gamma and Vega are identical for call and put
        assertEquals(gc.gamma(), gp.gamma(), 1e-12);
        assertEquals(gc.vega(), gp.vega(), 1e-12);
        // Call Theta - Put Theta = -r * K * exp(-r*T)
        double expectedThetaDiff = -0.05 * 100.0 * Math.exp(-0.05 * 1.0);
        assertEquals(expectedThetaDiff, gc.thetaPerYear() - gp.thetaPerYear(), 1e-10);
    }

    @Test
    void vectorizedGreeksMatchScalarWithTailAndEdgeCases() {
        int n = 517; // non-multiple of 8 lanes
        float[] s = new float[n];
        float[] k = new float[n];
        float[] r = new float[n];
        float[] v = new float[n];
        float[] t = new float[n];

        SplittableRandom rng = new SplittableRandom(31415L);
        for (int i = 0; i < n; i++) {
            s[i] = (float) rng.nextDouble(60.0, 160.0);
            k[i] = (float) rng.nextDouble(60.0, 160.0);
            r[i] = (float) rng.nextDouble(0.0, 0.10);
            v[i] = (float) rng.nextDouble(0.08, 0.60);
            t[i] = (float) rng.nextDouble(0.10, 2.5);
        }
        t[0] = 0.0f;
        v[1] = 0.0f;
        t[515] = 0.0f;
        v[516] = 0.0f;

        for (OptionType type : OptionType.values()) {
            float[] sd = new float[n], sg = new float[n], sv = new float[n], sty = new float[n], std = new float[n];
            float[] vd = new float[n], vg = new float[n], vv = new float[n], vty = new float[n], vtd = new float[n];

            GreeksCalculator.calculateBatchScalar(s, k, r, v, t, type, sd, sg, sv, sty, std);
            GreeksCalculator.calculateBatchVectorized(s, k, r, v, t, type, vd, vg, vv, vty, vtd, false);

            for (int i = 0; i < n; i++) {
                assertEquals(sd[i], vd[i], 2e-4f, "Delta mismatch at " + i);
                assertEquals(sg[i], vg[i], 2e-4f, "Gamma mismatch at " + i);
                assertEquals(sv[i], vv[i], Math.max(2e-3f, Math.abs(sv[i]) * 5e-4f), "Vega mismatch at " + i);
                assertEquals(sty[i], vty[i], Math.max(5e-3f, Math.abs(sty[i]) * 5e-4f), "ThetaYr mismatch at " + i);
                assertEquals(std[i], vtd[i], Math.max(2e-4f, Math.abs(std[i]) * 5e-4f), "ThetaDay mismatch at " + i);
            }
        }
    }

    @Test
    void handlesEdgeCasesZeroExpiryAndZeroVolatility() {
        GreeksResult itmCallExp = GreeksCalculator.calculate(110.0, 100.0, 0.05, 0.2, 0.0, OptionType.CALL);
        assertEquals(1.0, itmCallExp.delta(), 0.0);
        assertEquals(0.0, itmCallExp.gamma(), 0.0);
        assertEquals(0.0, itmCallExp.vega(), 0.0);
        assertEquals(0.0, itmCallExp.thetaPerYear(), 0.0);

        GreeksResult otmPutExp = GreeksCalculator.calculate(110.0, 100.0, 0.05, 0.2, 0.0, OptionType.PUT);
        assertEquals(0.0, otmPutExp.delta(), 0.0);

        GreeksResult zeroVolCall = GreeksCalculator.calculate(110.0, 100.0, 0.05, 0.0, 1.0, OptionType.CALL);
        assertEquals(1.0, zeroVolCall.delta(), 0.0);
        assertEquals(0.0, zeroVolCall.gamma(), 0.0);
        assertEquals(0.0, zeroVolCall.vega(), 0.0);
    }

    @Test
    void fusedZeroAllocationMatchesSeparatePriceAndGreeks() {
        OptionParams[] cases = {
                new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.CALL),
                new OptionParams(100.0, 100.0, 0.05, 0.20, 1.0, OptionType.PUT),
                new OptionParams(115.0, 100.0, 0.03, 0.35, 0.5, OptionType.CALL),
                new OptionParams(85.0, 100.0, 0.04, 0.0, 1.0, OptionType.PUT),
                new OptionParams(120.0, 100.0, 0.05, 0.2, 0.0, OptionType.CALL)
        };
        double[] outSpot = new double[1], outPrice = new double[1], outDelta = new double[1],
                outGamma = new double[1], outVega = new double[1], outThetaDay = new double[1];

        for (OptionParams p : cases) {
            GreeksCalculator.calculatePriceAndGreeksInto(
                    p.spot(), p.strike(), p.rate(), p.volatility(), p.timeToExpiry(), p.type(),
                    0, outSpot, outPrice, outDelta, outGamma, outVega, outThetaDay
            );
            assertEquals(p.spot(), outSpot[0], 0.0);
            assertEquals(BlackScholesPricer.price(p), outPrice[0], 1e-12);
            GreeksResult g = GreeksCalculator.calculate(p);
            assertEquals(g.delta(), outDelta[0], 1e-12);
            assertEquals(g.gamma(), outGamma[0], 1e-12);
            assertEquals(g.vega(), outVega[0], 1e-12);
            assertEquals(g.thetaPerDay(), outThetaDay[0], 1e-12);
        }
    }

    @Test
    void scalarFallbackMatchesCalculateBatchScalar() {
        int n = 13;
        float[] s = new float[n], k = new float[n], r = new float[n], v = new float[n], t = new float[n];
        for (int i = 0; i < n; i++) {
            s[i] = 90.0f + i * 2.0f;
            k[i] = 100.0f;
            r[i] = 0.05f;
            v[i] = 0.20f;
            t[i] = 0.5f + i * 0.1f;
        }
        float[] sd = new float[n], sg = new float[n], sv = new float[n], sty = new float[n], std = new float[n];
        float[] fd = new float[n], fg = new float[n], fv = new float[n], fty = new float[n], ftd = new float[n];

        GreeksCalculator.calculateBatchScalar(s, k, r, v, t, OptionType.PUT, sd, sg, sv, sty, std);
        GreeksCalculator.calculateBatchVectorized(s, k, r, v, t, OptionType.PUT, fd, fg, fv, fty, ftd, true);

        assertArrayEquals(sd, fd, 0.0f);
        assertArrayEquals(sg, fg, 0.0f);
        assertArrayEquals(sv, fv, 0.0f);
        assertArrayEquals(sty, fty, 0.0f);
        assertArrayEquals(std, ftd, 0.0f);
    }
}
