package com.imet.graph;

/**
 * The points of one graph series: a fixed amount of memory, set aside in
 * full when the buffer is made, holding the newest points. Once it is
 * full, each new point replaces the oldest.
 * <p>
 * Making one can fail with {@link OutOfMemoryError} if the size asked for
 * is more than the app has; the caller reports that and keeps what it
 * had. Nothing is allocated after that, however long a graph runs.
 */
public final class SampleBuffer {

    /** A point is a time and a value, both doubles. */
    public static final int BYTES_PER_POINT = 2 * Double.BYTES;

    private final double[] times;
    private final double[] values;

    /** Position of the oldest point. */
    private int start;
    private int size;

    /**
     * @param capacity how many points to keep, at least 1
     * @throws OutOfMemoryError if there isn't the memory for that many
     */
    public SampleBuffer(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity " + capacity);
        }
        times = new double[capacity];
        values = new double[capacity];
    }

    public int capacity() {
        return times.length;
    }

    public int size() {
        return size;
    }

    /**
     * Adds a point as the newest.
     *
     * @param timeMs when it was taken. Times never run backwards here: if
     *               the PC's clock was set back, the point is given the
     *               time of the one before it.
     * @param value  NaN for a gap
     */
    public void add(double timeMs, double value) {
        if (size > 0) {
            timeMs = Math.max(timeMs, time(size - 1));
        }
        int at = (start + size) % times.length;
        times[at] = timeMs;
        values[at] = value;
        if (size < times.length) {
            size++;
        } else {
            start = (start + 1) % times.length;
        }
    }

    /** The time of point {@code i}, counting from the oldest at 0. */
    public double time(int i) {
        return times[(start + i) % times.length];
    }

    /** The value of point {@code i}, counting from the oldest at 0. */
    public double value(int i) {
        return values[(start + i) % times.length];
    }

    public void clear() {
        start = 0;
        size = 0;
    }

    /**
     * A buffer of another capacity holding this one's newest points.
     *
     * @throws OutOfMemoryError if there isn't the memory for it; this
     *                          buffer is untouched
     */
    public SampleBuffer resized(int capacity) {
        SampleBuffer copy = new SampleBuffer(capacity);
        for (int i = Math.max(0, size - capacity); i < size; i++) {
            copy.add(time(i), value(i));
        }
        return copy;
    }

    /** The first point at or after {@code timeMs}; {@link #size} if none is. */
    public int firstAtOrAfter(double timeMs) {
        int low = 0;
        int high = size;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (time(middle) < timeMs) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    /**
     * The points between two times, thinned for drawing: where many
     * points fall within one of {@code buckets} equal stretches of time
     * (a pixel column, say), only that stretch's first, lowest, highest
     * and last are kept, which draws the same line. A gap is kept as a
     * NaN. One point either side of the times is included, so the line
     * runs to the edges.
     *
     * @return the times and the values, as two arrays of equal length
     */
    public double[][] window(double fromMs, double toMs, int buckets) {
        int first = Math.max(0, firstAtOrAfter(fromMs) - 1);
        int end = Math.min(size, firstAtOrAfter(toMs) + 1);
        int count = Math.max(0, end - first);
        buckets = Math.max(1, buckets);

        double[] xs = new double[Math.min(count, 5 * (buckets + 2))];
        double[] ys = new double[xs.length];
        if (count <= 4 * buckets || !(toMs > fromMs)) {
            for (int i = 0; i < count && i < xs.length; i++) {
                xs[i] = time(first + i);
                ys[i] = value(first + i);
            }
            return trimmed(xs, ys, Math.min(count, xs.length));
        }

        double width = (toMs - fromMs) / buckets;
        int n = 0;
        int i = first;
        int[] keep = new int[5];
        while (i < end) {
            long bucket = (long) Math.floor((time(i) - fromMs) / width);
            int firstIn = i;
            int lowest = -1;
            int highest = -1;
            int gap = -1;
            for (; i < end && (long) Math.floor((time(i) - fromMs) / width) == bucket; i++) {
                double v = value(i);
                if (Double.isNaN(v)) {
                    gap = i;
                } else {
                    if (lowest < 0 || v < value(lowest)) {
                        lowest = i;
                    }
                    if (highest < 0 || v > value(highest)) {
                        highest = i;
                    }
                }
            }
            keep[0] = firstIn;
            keep[1] = lowest;
            keep[2] = highest;
            keep[3] = gap;
            keep[4] = i - 1;
            java.util.Arrays.sort(keep);
            int previous = -1;
            for (int index : keep) {
                if (index >= 0 && index != previous) {
                    xs[n] = time(index);
                    ys[n] = value(index);
                    n++;
                    previous = index;
                }
            }
        }
        return trimmed(xs, ys, n);
    }

    /**
     * Pairs two series for plotting one against the other. Each point of
     * {@code y} between the two times is paired with the point of
     * {@code x} nearest to it in time, if that is within
     * {@code toleranceMs}; two devices never sample at the same instant.
     * Points with no partner, and gaps, are left out.
     *
     * @param maxPoints if more pairs than this are found, they are
     *                  thinned evenly to about this many
     * @return the x values and the y values, as two arrays of equal length
     */
    public static double[][] paired(SampleBuffer x, SampleBuffer y, double fromMs,
                                    double toMs, double toleranceMs, int maxPoints) {
        int first = y.firstAtOrAfter(fromMs);
        int end = y.firstAtOrAfter(Math.nextUp(toMs));
        int count = Math.max(0, end - first);
        int stride = Math.max(1, (int) Math.ceil(count / (double) Math.max(1, maxPoints)));

        double[] xs = new double[count / stride + 1];
        double[] ys = new double[xs.length];
        int n = 0;
        int j = 0;
        for (int i = first; i < end; i += stride) {
            double time = y.time(i);
            double value = y.value(i);
            if (Double.isNaN(value)) {
                continue;
            }
            // j: the first x point at or after this time; it or the one
            // before it is the nearest.
            while (j < x.size() && x.time(j) < time) {
                j++;
            }
            int nearest = -1;
            if (j < x.size()) {
                nearest = j;
            }
            if (j > 0 && (nearest < 0 || time - x.time(j - 1) < x.time(j) - time)) {
                nearest = j - 1;
            }
            if (nearest < 0 || Math.abs(x.time(nearest) - time) > toleranceMs
                    || Double.isNaN(x.value(nearest))) {
                continue;
            }
            xs[n] = x.value(nearest);
            ys[n] = value;
            n++;
        }
        return trimmed(xs, ys, n);
    }

    private static double[][] trimmed(double[] xs, double[] ys, int n) {
        return new double[][] {java.util.Arrays.copyOf(xs, n), java.util.Arrays.copyOf(ys, n)};
    }
}
