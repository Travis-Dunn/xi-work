package com.imet.graph;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SampleBufferTest {

    @Test
    void keepsTheNewestPointsOnceFull() {
        SampleBuffer buffer = new SampleBuffer(3);
        for (int i = 1; i <= 5; i++) {
            buffer.add(i * 1000, i);
        }
        assertEquals(3, buffer.size());
        assertEquals(3000, buffer.time(0));
        assertEquals(5, buffer.value(2));
    }

    @Test
    void timesNeverRunBackwards() {
        SampleBuffer buffer = new SampleBuffer(4);
        buffer.add(5000, 1);
        buffer.add(4000, 2); // the PC's clock was set back
        assertEquals(5000, buffer.time(1));
    }

    @Test
    void resizingKeepsTheNewest() {
        SampleBuffer buffer = new SampleBuffer(4);
        for (int i = 1; i <= 6; i++) {
            buffer.add(i, i);
        }
        SampleBuffer smaller = buffer.resized(2);
        assertEquals(2, smaller.size());
        assertEquals(5, smaller.value(0));
        SampleBuffer larger = buffer.resized(10);
        assertEquals(4, larger.size());
        assertEquals(3, larger.value(0));
        assertEquals(10, larger.capacity());
    }

    @Test
    void findsAPointByTime() {
        SampleBuffer buffer = new SampleBuffer(3);
        for (int i = 1; i <= 5; i++) {
            buffer.add(i * 10, i); // holds 30, 40, 50
        }
        assertEquals(0, buffer.firstAtOrAfter(0));
        assertEquals(1, buffer.firstAtOrAfter(31));
        assertEquals(1, buffer.firstAtOrAfter(40));
        assertEquals(3, buffer.firstAtOrAfter(51));
    }

    @Test
    void aSmallWindowIsReturnedWhole() {
        SampleBuffer buffer = new SampleBuffer(100);
        for (int i = 0; i < 10; i++) {
            buffer.add(i, i * i);
        }
        double[][] window = buffer.window(3, 6, 50);
        // One point either side, so the line reaches the edges.
        assertArrayEquals(new double[] {2, 3, 4, 5, 6}, window[0]);
        assertArrayEquals(new double[] {4, 9, 16, 25, 36}, window[1]);
    }

    @Test
    void aLargeWindowIsThinnedButKeepsItsExtremesAndGaps() {
        SampleBuffer buffer = new SampleBuffer(200_000);
        for (int i = 0; i < 100_000; i++) {
            double value = Math.sin(i / 500.0);
            if (i == 40_000) {
                value = 50;         // a spike
            } else if (i == 70_000) {
                value = Double.NaN; // a gap
            }
            buffer.add(i, value);
        }
        double[][] window = buffer.window(0, 100_000, 1000);
        assertTrue(window[0].length <= 5 * 1002, "thinned to " + window[0].length);
        double highest = Double.NEGATIVE_INFINITY;
        boolean gap = false;
        for (int i = 0; i < window[0].length; i++) {
            if (i > 0) {
                assertTrue(window[0][i] > window[0][i - 1], "in time order");
            }
            gap |= Double.isNaN(window[1][i]);
            if (!Double.isNaN(window[1][i])) {
                highest = Math.max(highest, window[1][i]);
            }
        }
        assertEquals(50, highest);
        assertTrue(gap, "the gap is kept");
    }

    @Test
    void pairsEachPointWithTheNearestInTime() {
        SampleBuffer x = new SampleBuffer(10);
        SampleBuffer y = new SampleBuffer(10);
        x.add(1000, 10);
        x.add(2000, 20);
        x.add(3000, Double.NaN);
        x.add(9000, 90);
        y.add(1100, 1);   // nearest x is at 1000
        y.add(1900, 2);   // nearest x is at 2000
        y.add(3050, 3);   // nearest x is a gap
        y.add(6000, 4);   // nothing within the tolerance
        y.add(9000, Double.NaN);
        double[][] pairs = SampleBuffer.paired(x, y, 0, 10_000, 500, 1000);
        assertArrayEquals(new double[] {10, 20}, pairs[0]);
        assertArrayEquals(new double[] {1, 2}, pairs[1]);
    }
}
