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

    /* Setting names, as differencesFrom() reports them and the screen shows them. */
    public static final String SERIAL_NUMBER   = "Serial Number";
    public static final String DATA_INTERVAL   = "Seconds Between Data Points";
    public static final String LOGGING_MODE    = "Logging Mode";
    public static final String HUMIDITY_OFFSET = "Humidity Offset";

    /** The name of coefficient 0 to 3. */
    public static String coefficientName(int index) {
        return "Thermistor Coefficient " + index;
    }

    /**
     * Compares these settings, as wanted, with what a device holds.
     * Numbers are compared as numbers, since the device pads them
     * ({@code 1} is {@code 0001}), and a coefficient is the same if it
     * agrees to the seven digits the device keeps.
     *
     * @param device what the device reports
     * @return the name of each setting the device doesn't hold as wanted,
     *         or that couldn't be read
     */
    public List<String> differencesFrom(XQ2Settings device) {
        List<String> different = new java.util.ArrayList<>();
        if (!sameInteger(serialNumber, device.serialNumber)) {
            different.add(SERIAL_NUMBER);
        }
        if (!sameInteger(dataRate, device.dataRate)) {
            different.add(DATA_INTERVAL);
        }
        if (!sameInteger(loggingMode, device.loggingMode)) {
            different.add(LOGGING_MODE);
        }
        if (!sameInteger(humidityOffset, device.humidityOffset)) {
            different.add(HUMIDITY_OFFSET);
        }
        for (int i = 0; i < coefficients.size(); i++) {
            if (!sameCoefficient(coefficients.get(i), device.coefficients.get(i))) {
                different.add(coefficientName(i));
            }
        }
        return different;
    }

    private static boolean sameInteger(String wanted, String held) {
        if (wanted == null || held == null) {
            return false;
        }
        try {
            return Long.parseLong(wanted.trim().replaceFirst("^\\+", ""))
                    == Long.parseLong(held.trim().replaceFirst("^\\+", ""));
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Whether two coefficients are the same to the device. It keeps seven
     * significant digits, cut off rather than rounded, so the ninth-digit
     * value from a calibration file and what the device reports for it
     * can differ by one in the seventh digit.
     */
    static boolean sameCoefficient(String wanted, String held) {
        if (wanted == null || held == null) {
            return false;
        }
        try {
            double a = Double.parseDouble(wanted.trim());
            double b = Double.parseDouble(held.trim());
            return Math.abs(a - b) <= 2e-6 * Math.max(Math.abs(a), Math.abs(b));
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
