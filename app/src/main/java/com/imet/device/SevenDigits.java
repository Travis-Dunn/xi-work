package com.imet.device;

import java.math.BigDecimal;

/**
 * Compares a value asked for with the one a device reports. Both devices
 * keep seven significant digits of a number, so a value agrees when it is
 * within some count of units in the seventh digit of the other.
 */
final class SevenDigits {

    /**
     * Closest two different seven-digit values can be. Used to decide what
     * to send: nine digits from a calibration file are under one unit from
     * the seven the device kept of them, and a changed last digit is not.
     */
    static final int CHANGED = 1;

    /**
     * Furthest a device has been seen to land from what it was sent: it
     * cuts a value off at seven digits, and an XQ2 can then report the
     * last digit one lower. Used to check a value just written.
     */
    static final int WRITTEN = 2;

    private SevenDigits() { }

    /**
     * @param units {@link #CHANGED}: the values must be under one unit
     *              apart; {@link #WRITTEN}: at most two units apart
     * @return false if either is not a plain decimal number
     */
    static boolean agree(String asked, String held, int units) {
        if (asked == null || held == null) {
            return false;
        }
        BigDecimal a;
        BigDecimal h;
        try {
            a = new BigDecimal(asked.trim());
            h = new BigDecimal(held.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        BigDecimal larger = a.abs().max(h.abs());
        if (larger.signum() == 0) {
            return true;
        }
        int exponent = larger.precision() - larger.scale() - 1;
        BigDecimal limit = BigDecimal.valueOf(units).scaleByPowerOfTen(exponent - 6);
        int compared = a.subtract(h).abs().compareTo(limit);
        return (units == CHANGED) ? compared < 0 : compared <= 0;
    }
}
