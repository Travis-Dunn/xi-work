package com.imet.device;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The X4's configuration as read from the device (SoW #14): when J1
 * connects, and again by every Configure X4 and Restore Data Defaults.
 * The latest read is shared by the Hardware, Configuration and Data
 * screens.
 * <p>
 * Values are kept as text, exactly as the plugin returned them. A value
 * that could not be read is {@code null} and is named in
 * {@link #missing()}.
 * <p>
 * The same class holds settings to write to the device
 * ({@link #toWrite}) and settings loaded from a file
 * ({@link X4SettingsFile}), where {@code null} means the file leaves that
 * setting out.
 */
public final class X4Settings {

    public static final int FIRST_PORT = 4;
    public static final int LAST_PORT  = 9;

    /** Sensor IDs used with /CJ4–/CJ9 (X4 manual section 4.3). */
    public static final int SENSOR_NONE           = 0;
    public static final int SENSOR_TEMPERATURE    = 3;
    public static final int SENSOR_HUMIDITY       = 4;
    public static final int SENSOR_SERIAL_FORWARD = 6;

    /**
     * The port answered, but it is set to a sensor the plugin has no
     * message for (a reserved ID, manual section 4.3.5).
     */
    public static final int SENSOR_UNKNOWN = -1;

    /**
     * What a port is configured for.
     *
     * @param sensorId one of the SENSOR_ constants
     * @param values   the sensor's settings as the lexicon lists them,
     *                 comma separated: serial number and four
     *                 coefficients for the temperature sensor, the I2C
     *                 address for the humidity sensor, baud rate and
     *                 column count for serial forward; empty otherwise
     */
    public record Port(int sensorId, String values) { }

    private final String serialNumber;
    private final String dataPublishingFrequency;
    private final String pressureBias;
    private final String j3BaudRate;
    private final Boolean dataPublishing;
    private final String boardDataFormat;
    private final Map<Integer, Port> ports;
    private final List<String> missing;

    X4Settings(String serialNumber, String dataPublishingFrequency,
               String pressureBias, String j3BaudRate, Boolean dataPublishing,
               String boardDataFormat, Map<Integer, Port> ports,
               List<String> missing) {
        this.serialNumber = serialNumber;
        this.dataPublishingFrequency = dataPublishingFrequency;
        this.pressureBias = pressureBias;
        this.j3BaudRate = j3BaudRate;
        this.dataPublishing = dataPublishing;
        this.boardDataFormat = boardDataFormat;
        this.ports = Collections.unmodifiableMap(new LinkedHashMap<>(ports));
        this.missing = List.copyOf(missing);
    }

    /**
     * The settings to write to a device (SoW #26). Every value must be
     * given. A port left out of {@code ports} is not written, so the
     * device keeps whatever it has there. The board data format is always
     * {@code 0,0}: comma delimited, every column (SoW #16).
     */
    public static X4Settings toWrite(String serialNumber,
                                     String dataPublishingFrequency,
                                     String pressureBias, String j3BaudRate,
                                     boolean dataPublishing,
                                     Map<Integer, Port> ports) {
        return new X4Settings(serialNumber, dataPublishingFrequency,
                pressureBias, j3BaudRate, dataPublishing, "0,0", ports,
                List.of());
    }

    /**
     * The settings Restore Data Defaults writes (SoW #22): J3 at 115200
     * baud, no sensor on J4 to J9, publishing at 1 Hz, every board column,
     * data on. The serial number and pressure bias are not defaults; give
     * the device's own so that they stay as they are.
     */
    public static X4Settings dataDefaults(String serialNumber, String pressureBias) {
        Map<Integer, Port> ports = new LinkedHashMap<>();
        for (int port = FIRST_PORT; port <= LAST_PORT; port++) {
            ports.put(port, new Port(SENSOR_NONE, ""));
        }
        return toWrite(serialNumber, "1", pressureBias, "115200", true, ports);
    }

    /** /SRN */
    public String serialNumber() { return serialNumber; }

    /** /DPF, in Hz. */
    public String dataPublishingFrequency() { return dataPublishingFrequency; }

    /** /CPB */
    public String pressureBias() { return pressureBias; }

    /** /CJ3 */
    public String j3BaudRate() { return j3BaudRate; }

    /** /TDP: TRUE for ON, FALSE for OFF. */
    public Boolean dataPublishing() { return dataPublishing; }

    /**
     * /CBD as the device reports it, e.g. {@code 0,30720}: the format
     * character, the delimiter character, then the bitmask of board
     * columns left out of the data stream.
     */
    public String boardDataFormat() { return boardDataFormat; }

    /**
     * @param port port number, 4–9
     * @return what the port is configured for, or {@code null} if it
     *         could not be read
     */
    public Port port(int port) { return ports.get(port); }

    /**
     * Names of the settings that could not be read, in the order they
     * were asked for; empty if everything was read.
     */
    public List<String> missing() { return missing; }

    /** Returns {@code true} if every setting was read. */
    public boolean isComplete() { return missing.isEmpty(); }
}
