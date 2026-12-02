package com.imet.device;

/**
 * One data point from an XQ2: a line of its data stream, or a packet of
 * its binary memory dump (/RDB). The two carry the same numbers; see
 * {@code docs/xq2-device-notes.md}, which is from a real device and
 * differs from the manual (longitude and latitude are in units of 10⁻⁷
 * degrees, not 10⁻⁶).
 * <p>
 * The numbers are kept as the XQ2 sends them, as scaled integers, so that
 * showing one never rounds it.
 *
 * @param pressure            hPa (mB) × 100
 * @param temperature         °C × 100
 * @param humidity            % × 10
 * @param humidityTemperature °C × 100
 * @param longitude           degrees × 10⁷
 * @param latitude            degrees × 10⁷
 * @param altitude            m above sea level × 1000
 */
public record XQ2Packet(int year, int month, int day, int hour, int minute, int second,
                        int pressure, int temperature, int humidity,
                        int humidityTemperature, int longitude, int latitude,
                        int altitude, int satellites) {

    /** The size of a packet in the binary memory dump, in bytes. */
    public static final int BINARY_SIZE = 31;

    /**
     * Reads a line of the data stream, e.g.
     * {@code XQ,+099042,+2270,+0276,+2346,2026/12/01,22:04:17,-0852635365,+0428668582,+00269815,13}.
     *
     * @param line the line, without its line ending
     * @return the data point, or {@code null} if this isn't a data line
     */
    public static XQ2Packet parseLine(String line) {
        String[] f = line.trim().split(",");
        if (f.length != 11 || !f[0].equals("XQ")) {
            return null;
        }
        String[] date = f[5].split("/");
        String[] time = f[6].split(":");
        if (date.length != 3 || time.length != 3) {
            return null;
        }
        try {
            return new XQ2Packet(
                    Integer.parseInt(date[0]), Integer.parseInt(date[1]), Integer.parseInt(date[2]),
                    Integer.parseInt(time[0]), Integer.parseInt(time[1]), Integer.parseInt(time[2]),
                    Integer.parseInt(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3]),
                    Integer.parseInt(f[4]), Integer.parseInt(f[7]), Integer.parseInt(f[8]),
                    Integer.parseInt(f[9]), Integer.parseInt(f[10]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Reads a packet of the binary memory dump: {@value #BINARY_SIZE}
     * bytes, little-endian.
     *
     * @param data   the dump
     * @param offset where the packet starts
     */
    public static XQ2Packet fromBinary(byte[] data, int offset) {
        return new XQ2Packet(
                u16(data, offset), data[offset + 2] & 0xFF, data[offset + 3] & 0xFF,
                data[offset + 4] & 0xFF, data[offset + 5] & 0xFF, data[offset + 6] & 0xFF,
                i32(data, offset + 7), (short) u16(data, offset + 11),
                (short) u16(data, offset + 13), (short) u16(data, offset + 15),
                i32(data, offset + 17), i32(data, offset + 21), i32(data, offset + 25),
                u16(data, offset + 29));
    }

    private static int u16(byte[] d, int o) {
        return (d[o] & 0xFF) | (d[o + 1] & 0xFF) << 8;
    }

    private static int i32(byte[] d, int o) {
        return u16(d, o) | u16(d, o + 2) << 16;
    }

    /** Pressure in mB, e.g. 990.42. */
    public String pressureText() {
        return scaled(pressure, 2);
    }

    /** Air temperature in °C, e.g. 22.70. */
    public String temperatureText() {
        return scaled(temperature, 2);
    }

    /** Relative humidity in %, e.g. 27.6. */
    public String humidityText() {
        return scaled(humidity, 1);
    }

    /** The humidity sensor's temperature in °C. */
    public String humidityTemperatureText() {
        return scaled(humidityTemperature, 2);
    }

    /** Latitude in degrees, e.g. 42.8668582. */
    public String latitudeText() {
        return scaled(latitude, 7);
    }

    /** Longitude in degrees, e.g. -85.2635365. */
    public String longitudeText() {
        return scaled(longitude, 7);
    }

    /** Altitude above sea level in m, e.g. 269.815. */
    public String altitudeText() {
        return scaled(altitude, 3);
    }

    /** The UTC date as MM/DD/YYYY. */
    public String dateText() {
        return String.format("%02d/%02d/%04d", month, day, year);
    }

    /** The UTC time as HH:MM:SS. */
    public String timeText() {
        return String.format("%02d:%02d:%02d", hour, minute, second);
    }

    /** A scaled integer as a decimal: scaled(-17000, 3) is "-17.000". */
    static String scaled(int value, int decimals) {
        long magnitude = Math.abs((long) value);
        long unit = (long) Math.pow(10, decimals);
        return (value < 0 ? "-" : "") + magnitude / unit + "."
                + String.format("%0" + decimals + "d", magnitude % unit);
    }
}
