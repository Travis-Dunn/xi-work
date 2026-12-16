package com.imet.device;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class XQ2SettingsTest {

    /** As a real XQ2 reported its settings. */
    private static XQ2Settings device() {
        return new XQ2Settings("00067909", "0001", "2", "+000",
                List.of("+9.069456e-04", "+2.909300e-04", "-2.885396e-06", "+2.429178e-07"),
                List.of());
    }

    @Test
    void theDevicesPaddingIsNotADifference() {
        XQ2Settings wanted = new XQ2Settings("67909", "1", "2", "0",
                List.of("+9.069456e-04", "+2.909300e-04", "-2.885396e-06", "+2.429178e-07"),
                List.of());
        assertEquals(List.of(), wanted.differencesFrom(device()));
    }

    @Test
    void changesAreNamed() {
        XQ2Settings wanted = new XQ2Settings("112804", "5", "1", "-15",
                List.of("+9.05774591E-004", "+2.909300e-04", "-2.885396e-06", "0"),
                List.of());
        assertEquals(List.of("Serial Number", "Seconds Between Data Points", "Logging Mode",
                "Humidity Offset", "Thermistor Coefficient 0", "Thermistor Coefficient 3"),
                wanted.differencesFrom(device()));
    }

    /** Nine digits from a calibration file against the seven the device keeps. */
    @Test
    void aCoefficientIsNotSentAgainForDigitsTheDeviceDrops() {
        assertTrue(SevenDigits.agree("+9.05774591E-004", "+9.057745e-04", SevenDigits.CHANGED));
        assertTrue(SevenDigits.agree("+9.05774599E-004", "+9.057745e-04", SevenDigits.CHANGED));
        assertFalse(SevenDigits.agree("+9.05774591E-004", "+9.057700e-04", SevenDigits.CHANGED));
        assertFalse(SevenDigits.agree("+9.05774591E-004", "0", SevenDigits.CHANGED));
        assertTrue(SevenDigits.agree("0", "0", SevenDigits.CHANGED));
        assertFalse(SevenDigits.agree("abc", "0", SevenDigits.CHANGED));
    }

    @Test
    void aChangedLastDigitIsSent() {
        assertFalse(SevenDigits.agree("+9.069457e-04", "+9.069456e-04", SevenDigits.CHANGED));
        assertFalse(SevenDigits.agree("+9.069470e-04", "+9.069456e-04", SevenDigits.CHANGED));
        assertFalse(SevenDigits.agree("+1.000001e-04", "+1.000000e-04", SevenDigits.CHANGED));
    }

    /** A real XQ2 reported 2.429178 after being sent the 2.429179 it had reported. */
    @Test
    void aWrittenCoefficientMayComeBackALastDigitLower() {
        assertTrue(SevenDigits.agree("+2.429179e-07", "+2.429178e-07", SevenDigits.WRITTEN));
        assertTrue(SevenDigits.agree("+9.05774599E-004", "+9.057744e-04", SevenDigits.WRITTEN));
        assertFalse(SevenDigits.agree("+2.429179e-07", "+2.429170e-07", SevenDigits.WRITTEN));
    }
}
