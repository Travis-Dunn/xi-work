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
    void aCoefficientIsTheSameToSevenDigits() {
        assertTrue(XQ2Settings.sameCoefficient("+9.05774591E-004", "+9.057745e-04"));
        // What the device made of the value it had itself reported
        assertTrue(XQ2Settings.sameCoefficient("+2.429179e-07", "+2.429178e-07"));
        assertFalse(XQ2Settings.sameCoefficient("+9.05774591E-004", "+9.057700e-04"));
        assertFalse(XQ2Settings.sameCoefficient("+9.05774591E-004", "0"));
        assertTrue(XQ2Settings.sameCoefficient("0", "0"));
        assertFalse(XQ2Settings.sameCoefficient("abc", "0"));
    }
}
