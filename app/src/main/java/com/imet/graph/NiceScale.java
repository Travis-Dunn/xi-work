package com.imet.graph;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Picks axis limits a person would have picked: 10 to 60 for data that
 * runs from 11 to 59, not 8.9 to 61. The limits are whole multiples of a
 * step taken from 1, 2 or 5 times a power of ten, sized to the data, so
 * large values get large steps and small values small ones.
 */
public final class NiceScale {

    private NiceScale() { }

    /** About how many steps an axis is divided into. */
    private static final int TARGET_STEPS = 5;

    /**
     * An axis's limits.
     *
     * @param step the distance between tick marks; both limits are
     *             multiples of it. 0 for a logarithmic scale, whose ticks
     *             come from {@link #logTicks}
     */
    public record Scale(double lower, double upper, double step) { }

    /**
     * The limits for a linear axis showing data from {@code min} to
     * {@code max}: the nearest multiples of the step that take all of it
     * in. With no data to go by, 0 to 1.
     */
    public static Scale linear(double min, double max) {
        if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) {
            return new Scale(0, 1, 0.2);
        }
        if (min == max) {
            // One value, or a flat line: give it room either side.
            double room = (min == 0) ? 1 : Math.abs(min) * 0.01;
            min -= room;
            max += room;
        }
        int[] step = niceStep((max - min) / TARGET_STEPS);
        long lower = (long) Math.floor(ratio(min, step) + 1e-9);
        long upper = (long) Math.ceil(ratio(max, step) - 1e-9);
        if (upper <= lower) {
            upper = lower + 1;
        }
        return new Scale(multiple(lower, step), multiple(upper, step), multiple(1, step));
    }

    /**
     * The limits for a logarithmic axis showing data from {@code min} to
     * {@code max}: the nearest values of 1, 2 or 5 times a power of ten
     * that take all of it in. Values that aren't above zero can't be
     * shown on such an axis; with none that are, 1 to 10.
     */
    public static Scale log(double min, double max) {
        if (!Double.isFinite(min) || !Double.isFinite(max) || max <= 0 || min > max) {
            return new Scale(1, 10, 0);
        }
        if (min <= 0) {
            min = max / 1000;
        }
        double lower = logFloor(min);
        double upper = logCeil(max);
        if (upper <= lower) {
            upper = logCeil(lower * 1.5);
        }
        return new Scale(lower, upper, 0);
    }

    /**
     * Where a logarithmic axis from {@code lower} to {@code upper} gets
     * its labelled tick marks: powers of ten over a wide range, 1-2-5
     * over a middling one, and evenly spaced round numbers when the range
     * is too narrow for either to give at least three.
     */
    public static double[] logTicks(double lower, double upper) {
        if (!(lower > 0) || !(upper > lower)) {
            return new double[0];
        }
        double decades = Math.log10(upper / lower);
        int[][] choices = (decades >= 3) ? new int[][] {{1}} : new int[][] {{1, 2, 5}, {1}};
        for (int[] mantissas : choices) {
            List<Double> ticks = new ArrayList<>();
            int first = (int) Math.floor(Math.log10(lower)) - 1;
            int last = (int) Math.ceil(Math.log10(upper)) + 1;
            for (int exponent = first; exponent <= last; exponent++) {
                for (int mantissa : mantissas) {
                    double value = multiple(1, new int[] {mantissa, exponent});
                    if (value >= lower * (1 - 1e-12) && value <= upper * (1 + 1e-12)) {
                        ticks.add(value);
                    }
                }
            }
            if (ticks.size() >= 3 && (ticks.size() <= 10 || mantissas.length == 1)) {
                return ticks.stream().mapToDouble(Double::doubleValue).toArray();
            }
        }
        // Less than a 1-2-5 step wide: round numbers, evenly spaced.
        int[] step = niceStep((upper - lower) / TARGET_STEPS);
        List<Double> ticks = new ArrayList<>();
        long k = (long) Math.ceil(ratio(lower, step) - 1e-9);
        for (; multiple(k, step) <= upper * (1 + 1e-12); k++) {
            ticks.add(multiple(k, step));
        }
        return ticks.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** The tick spacing for an axis whose limits were chosen by the user. */
    public static double stepFor(double lower, double upper) {
        return multiple(1, niceStep((upper - lower) / TARGET_STEPS));
    }

    /**
     * Limits that the user arrived at by dragging or scrolling the graph,
     * moved to the nearest round numbers: multiples of a fifth of the
     * tick spacing. Rounding to the nearest, not outwards, lets each
     * small move or zoom take effect.
     */
    public static Scale snapped(double lower, double upper) {
        if (!Double.isFinite(lower) || !Double.isFinite(upper) || !(upper > lower)) {
            return linear(lower, upper);
        }
        int[] step = niceStep((upper - lower) / TARGET_STEPS);
        int[] unit = (step[0] == 5) ? new int[] {1, step[1]}
                : new int[] {step[0] * 2, step[1] - 1};
        long low = Math.round(ratio(lower, unit));
        long width = Math.max(1, Math.round(ratio(upper - lower, unit)));
        return new Scale(multiple(low, unit), multiple(low + width, unit), multiple(1, step));
    }

    /**
     * A format for the tick labels of an axis with this step: as many
     * decimal places as the step needs and no more, so 10, 20, 30 or
     * 0.05, 0.10, 0.15, and never 30.000000000000004.
     */
    public static NumberFormat format(double step) {
        return format(step, 1);
    }

    /**
     * As {@link #format(double)}, for an axis whose values reach
     * {@code largest} either side of zero. Very large and very small
     * values are written with an exponent, to as many digits as it takes
     * to tell one step from the next.
     */
    public static NumberFormat format(double step, double largest) {
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.ROOT);
        if (!(step > 0) || !Double.isFinite(step)) {
            return new DecimalFormat("0.######", symbols);
        }
        int exponent = (int) Math.floor(Math.log10(step) + 1e-9);
        int top = (Math.abs(largest) > 0 && Double.isFinite(largest))
                ? (int) Math.floor(Math.log10(Math.abs(largest)) + 1e-9) : exponent;
        if (top >= 9 || top <= -5) {
            int digits = Math.max(0, top - exponent);
            return new DecimalFormat(digits == 0 ? "0E0" : "0." + "0".repeat(digits) + "E0", symbols);
        }
        int decimals = Math.max(0, -exponent);
        // 2.5 is not a step here, so one digit of the step is enough.
        return new DecimalFormat(decimals == 0 ? "0" : "0." + "0".repeat(decimals), symbols);
    }

    /**
     * A label for one tick of a logarithmic axis, written out in full:
     * 0.002, 10.5, 50, 1E9. The ticks are round numbers, so this is short.
     */
    public static String logLabel(double value) {
        double size = Math.abs(value);
        if (size != 0 && (size >= 1e9 || size < 1e-5)) {
            return new DecimalFormat("0.###E0", DecimalFormatSymbols.getInstance(Locale.ROOT))
                    .format(value);
        }
        return new java.math.BigDecimal(Double.toString(value)).stripTrailingZeros()
                .toPlainString();
    }

    /**
     * Logarithmic limits that the user arrived at by dragging or
     * scrolling, rounded to two digits: near enough for each small move
     * to take effect, and still numbers a person would type.
     */
    public static Scale snappedLog(double lower, double upper) {
        double low = twoDigits(lower);
        double high = twoDigits(upper);
        return (low > 0 && high > low) ? new Scale(low, high, 0) : new Scale(lower, upper, 0);
    }

    private static double twoDigits(double value) {
        if (!(value > 0) || !Double.isFinite(value)) {
            return value;
        }
        return new java.math.BigDecimal(value)
                .round(new java.math.MathContext(2)).doubleValue();
    }

    // ── 1-2-5 arithmetic ────────────────────────────────────────────────────
    // A step is kept as {mantissa, exponent}, meaning mantissa × 10^exponent,
    // so that multiples of it come out exact (0.3, not 0.30000000000000004).

    /** The smallest of 1, 2, 5 × 10^n that is at least {@code rough}. */
    static int[] niceStep(double rough) {
        if (!(rough > 0) || !Double.isFinite(rough)) {
            return new int[] {1, 0};
        }
        int exponent = (int) Math.floor(Math.log10(rough));
        double fraction = rough / Math.pow(10, exponent);
        if (fraction <= 1 + 1e-9) {
            return new int[] {1, exponent};
        } else if (fraction <= 2 + 1e-9) {
            return new int[] {2, exponent};
        } else if (fraction <= 5 + 1e-9) {
            return new int[] {5, exponent};
        }
        return new int[] {1, exponent + 1};
    }

    /** {@code value} in steps. */
    private static double ratio(double value, int[] step) {
        return (step[1] >= 0)
                ? value / (step[0] * Math.pow(10, step[1]))
                : value * Math.pow(10, -step[1]) / step[0];
    }

    /** {@code k} steps. Dividing by a power of ten rounds correctly; multiplying by 0.1 doesn't. */
    private static double multiple(long k, int[] step) {
        double whole = (double) k * step[0];
        return (step[1] >= 0) ? whole * Math.pow(10, step[1]) : whole / Math.pow(10, -step[1]);
    }

    /** The largest of 1, 2, 5 × 10^n that is at most {@code value}. */
    private static double logFloor(double value) {
        int exponent = (int) Math.floor(Math.log10(value) + 1e-12);
        double best = multiple(1, new int[] {1, exponent});
        for (int mantissa : new int[] {2, 5}) {
            double candidate = multiple(1, new int[] {mantissa, exponent});
            if (candidate <= value * (1 + 1e-12)) {
                best = candidate;
            }
        }
        return best;
    }

    /** The smallest of 1, 2, 5 × 10^n that is at least {@code value}. */
    private static double logCeil(double value) {
        int exponent = (int) Math.floor(Math.log10(value) + 1e-12);
        for (int mantissa : new int[] {1, 2, 5}) {
            double candidate = multiple(1, new int[] {mantissa, exponent});
            if (candidate >= value * (1 - 1e-12)) {
                return candidate;
            }
        }
        return multiple(1, new int[] {1, exponent + 1});
    }
}
