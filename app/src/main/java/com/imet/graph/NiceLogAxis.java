package com.imet.graph;

import org.jfree.chart.axis.AxisState;
import org.jfree.chart.axis.LogAxis;
import org.jfree.chart.axis.NumberTick;
import org.jfree.chart.axis.TickType;
import org.jfree.chart.ui.RectangleEdge;
import org.jfree.chart.ui.TextAnchor;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * A logarithmic axis whose labelled tick marks are chosen by
 * {@link NiceScale#logTicks}. JFreeChart's own labels only the powers of
 * ten, which leaves an axis from 500 to 2000 with one label, and one
 * from 600 to 900 with none.
 */
final class NiceLogAxis extends LogAxis {

    NiceLogAxis() {
        super(null);
    }

    @Override
    public List refreshTicks(Graphics2D g2, AxisState state, Rectangle2D dataArea,
                             RectangleEdge edge) {
        TextAnchor anchor;
        if (RectangleEdge.isTopOrBottom(edge)) {
            anchor = (edge == RectangleEdge.TOP) ? TextAnchor.BOTTOM_CENTER : TextAnchor.TOP_CENTER;
        } else {
            anchor = (edge == RectangleEdge.RIGHT) ? TextAnchor.CENTER_LEFT : TextAnchor.CENTER_RIGHT;
        }
        double lower = getRange().getLowerBound();
        double upper = getRange().getUpperBound();
        List<NumberTick> ticks = new ArrayList<>();
        double[] labelled = NiceScale.logTicks(lower, upper);
        for (double value : labelled) {
            ticks.add(new NumberTick(TickType.MAJOR, value, NiceScale.logLabel(value),
                    anchor, anchor, 0.0));
        }
        // Over a decade or more, short unlabelled marks at 2 to 9 show
        // that the scale is logarithmic.
        if (lower > 0 && upper / lower >= 10) {
            int first = (int) Math.floor(Math.log10(lower));
            int last = (int) Math.ceil(Math.log10(upper));
            for (int exponent = first; exponent <= last; exponent++) {
                for (int mantissa = 2; mantissa <= 9; mantissa++) {
                    double value = mantissa * Math.pow(10, exponent);
                    if (value > lower && value < upper && !contains(labelled, value)) {
                        ticks.add(new NumberTick(TickType.MINOR, value, "", anchor, anchor, 0.0));
                    }
                }
            }
        }
        return ticks;
    }

    private static boolean contains(double[] values, double value) {
        for (double v : values) {
            if (Math.abs(v - value) <= Math.abs(value) * 1e-9) {
                return true;
            }
        }
        return false;
    }
}
