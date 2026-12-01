package com.imet.device;

import java.util.List;

/**
 * The XQ2's configuration as read from the device (SoW #43).
 * <p>
 * Values are kept as text, exactly as the plugin returned them, so they
 * keep the device's own formatting ({@code 00067909}, {@code 0001},
 * {@code +9.069456e-04}). A value that could not be read is {@code null}
 * and is named in {@link #missing()}.
 *
 * @param serialNumber   /SRN
 * @param dataRate       /DRR: whole seconds between data points
 * @param loggingMode    /FMO: 0 disabled, 1 only with valid GPS, 2 always
 * @param humidityOffset /CHB
 * @param coefficients   /ST0 to /ST3, the thermistor's calibration; four
 *                       entries, each of which may be null
 * @param missing        names of the settings that could not be read, in
 *                       the order they were asked for
 */
public record XQ2Settings(String serialNumber, String dataRate, String loggingMode,
                          String humidityOffset, List<String> coefficients,
                          List<String> missing) {

    /** Returns {@code true} if every setting was read. */
    public boolean isComplete() {
        return missing.isEmpty();
    }
}
