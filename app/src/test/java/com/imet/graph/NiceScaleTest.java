package com.imet.graph;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NiceScaleTest {

    private static void assertScale(double lower, double upper, double step, NiceScale.Scale scale) {
        // Exactly: an axis must read 0.3, not 0.30000000000000004.
        assertEquals(lower, scale.lower(), 0.0, "lower");
        assertEquals(upper, scale.upper(), 0.0, "upper");
        assertEquals(step, scale.step(), 0.0, "step");
    }

    @Test
    void limitsAreRoundNumbersAroundTheData() {
        assertScale(10, 60, 10, NiceScale.linear(11, 59));
        assertScale(10, 60, 10, NiceScale.linear(10, 60));
        assertScale(0, 80, 20, NiceScale.linear(8.9, 61));
        assertScale(-20, 30, 10, NiceScale.linear(-17.5, 23.1));
    }

    @Test
    void theStepFollowsTheSizeOfTheData() {
        assertScale(985, 1000, 5, NiceScale.linear(986.4, 998.03));
        assertScale(0, 60000, 20000, NiceScale.linear(1200, 52000));
        assertScale(0.1, 0.35, 0.05, NiceScale.linear(0.103, 0.3301));
        assertScale(0.0002, 0.0012, 0.0002, NiceScale.linear(0.00021, 0.00119));
        assertScale(20.6, 21.4, 0.2, NiceScale.linear(20.61, 21.38));
    }

    @Test
    void aFlatLineGetsRoomEitherSide() {
        NiceScale.Scale scale = NiceScale.linear(21.3, 21.3);
        assertTrue(scale.lower() < 21.3 && scale.upper() > 21.3);
        assertScale(21, 21.6, 0.1, scale);
        assertScale(-1, 1, 0.5, NiceScale.linear(0, 0));
    }

    @Test
    void noDataGivesZeroToOne() {
        assertScale(0, 1, 0.2, NiceScale.linear(Double.NaN, Double.NaN));
    }

    @Test
    void logLimitsComeFromOneTwoFive() {
        assertScale(500, 2000, 0, NiceScale.log(986, 1012));
        assertScale(0.1, 1000, 0, NiceScale.log(0.13, 870));
        assertScale(1, 10, 0, NiceScale.log(-5, -1));
        assertScale(20, 50, 0, NiceScale.log(20, 20));
    }

    @Test
    void logTicksSuitTheRange() {
        assertArrayEquals(new double[] {0.01, 0.1, 1, 10, 100, 1000},
                NiceScale.logTicks(0.01, 1000), 0.0);
        assertArrayEquals(new double[] {0.5, 1, 2, 5, 10, 20},
                NiceScale.logTicks(0.5, 20), 0.0);
        assertArrayEquals(new double[] {500, 1000, 2000},
                NiceScale.logTicks(500, 2000), 0.0);
        // Too narrow for 1-2-5: round numbers instead.
        assertArrayEquals(new double[] {600, 700, 800, 900},
                NiceScale.logTicks(600, 900), 0.0);
        assertArrayEquals(new double[] {20, 30, 40, 50},
                NiceScale.logTicks(20, 50), 0.0);
    }

    @Test
    void labelsShowWhatTheStepNeeds() {
        assertEquals("30", NiceScale.format(10).format(30));
        assertEquals("0.30", NiceScale.format(0.05).format(0.3));
        assertEquals("1000.5", NiceScale.format(0.5).format(1000.5));
        assertEquals("50000", NiceScale.format(10000).format(50000));
        assertEquals("0.002", NiceScale.logLabel(0.002));
        assertEquals("500", NiceScale.logLabel(500));
    }
}
