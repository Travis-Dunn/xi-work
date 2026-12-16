package com.imet.graph;

import org.jfree.chart.ChartPanel;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.axis.AxisLocation;
import org.jfree.chart.axis.DateAxis;
import org.jfree.chart.axis.DateTickUnit;
import org.jfree.chart.axis.DateTickUnitType;
import org.jfree.chart.axis.NumberAxis;
import org.jfree.chart.axis.NumberTickUnit;
import org.jfree.chart.axis.ValueAxis;
import org.jfree.chart.block.BlockBorder;
import org.jfree.chart.plot.XYPlot;
import org.jfree.chart.renderer.xy.XYLineAndShapeRenderer;
import org.jfree.chart.title.LegendTitle;
import org.jfree.chart.ui.RectangleEdge;
import org.jfree.chart.ui.RectangleInsets;
import org.jfree.data.Range;
import org.jfree.data.xy.DefaultXYDataset;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

/**
 * The drawing of a graph, done by JFreeChart. This class decides what
 * JFreeChart is given: the points (already thinned to what the width can
 * show), the limits of each axis (round numbers, from {@link NiceScale})
 * and how little else is drawn.
 * <p>
 * Dragging a box zooms in on it, Ctrl-drag moves the view, and the wheel
 * zooms about the pointer. Each of those leaves the axes it changed with
 * fixed limits, recorded in their {@link AxisSettings}.
 */
final class GraphChart {

    /** Told what the user did to the view with the mouse. */
    interface ViewListener {
        /** The time axis was zoomed or moved to these times. */
        void timeWindowChosen(double fromMs, double toMs);

        /** A value axis was zoomed or moved; its settings hold the new limits. */
        void axesChanged();

        /** The user asked for the whole graph again (dragged up and left). */
        void resetView();

        /** Where the pointer is, in the axes' units; empty when it is off the graph. */
        void cursor(String text);
    }

    private static final Color TEXT = new Color(0x444444);
    private static final Color AXIS_LINE = new Color(0xB0B0B0);
    private static final Color GRID = new Color(0xE4E4E4);
    private static final Font TICK_FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
    private static final Font LABEL_FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
    private static final Font TITLE_FONT = new Font(Font.SANS_SERIF, Font.BOLD, 14);

    /** In a scatter, no more points than this are drawn per series. */
    private static final int MAX_SCATTER_POINTS = 20_000;

    // ── What to draw; set by the owner, then refresh() ──────────────────────

    /** The X axis when one series is plotted against another. */
    final AxisSettings xAxis = new AxisSettings();
    final AxisSettings leftAxis = new AxisSettings();
    final AxisSettings rightAxis = new AxisSettings();
    boolean grid = true;
    boolean legend = true;
    boolean utc;
    String title = "";
    float lineWidth = 2f;

    // ── JFreeChart ──────────────────────────────────────────────────────────

    private final XYPlot plot = new XYPlot();
    private final JFreeChart chart;
    private final Panel panel;
    private final XYLineAndShapeRenderer[] renderers = {
            new XYLineAndShapeRenderer(), new XYLineAndShapeRenderer()};
    private final ViewListener listener;

    /** The limits last given to the X, left and right axes, to notice the user changing them. */
    private final Range[] given = new Range[3];

    /** True if the X axis is time. */
    private boolean timeAxis = true;

    /** True while a mouse button is down on the graph; nothing is redrawn under it. */
    private boolean interacting;

    private enum Gesture { BOX, OTHER }

    /** The ChartPanel, with the gestures that would bypass this class redirected. */
    private final class Panel extends ChartPanel {
        Gesture gesture = Gesture.OTHER;

        Panel(JFreeChart chart) {
            super(chart, false);
        }

        @Override
        public void zoom(Rectangle2D selection) {
            gesture = Gesture.BOX;
            super.zoom(selection);
        }

        @Override
        public void restoreAutoBounds() {
            // JFreeChart's own auto-range is the kind with 8.9 to 61 on it.
            interacting = false;
            listener.resetView();
        }
    }

    GraphChart(ViewListener listener) {
        this.listener = listener;

        plot.setBackgroundPaint(Color.WHITE);
        plot.setOutlineVisible(false);
        plot.setAxisOffset(new RectangleInsets(4, 4, 4, 4));
        plot.setDomainGridlinePaint(GRID);
        plot.setRangeGridlinePaint(GRID);
        plot.setDomainGridlineStroke(new BasicStroke(1f));
        plot.setRangeGridlineStroke(new BasicStroke(1f));
        plot.setDomainPannable(true);
        plot.setRangePannable(true);
        plot.setRangeAxisLocation(GraphSeries.LEFT, AxisLocation.BOTTOM_OR_LEFT);
        plot.setRangeAxisLocation(GraphSeries.RIGHT, AxisLocation.BOTTOM_OR_RIGHT);
        for (int i = 0; i < renderers.length; i++) {
            plot.setDataset(i, new DefaultXYDataset());
            plot.setRenderer(i, renderers[i]);
            renderers[i].setDefaultToolTipGenerator(null);
        }
        plot.setDomainAxis(styled(new DateAxis()));
        plot.setRangeAxis(GraphSeries.LEFT, styled(new NumberAxis()));
        plot.setRangeAxis(GraphSeries.RIGHT, styled(new NumberAxis()));
        plot.mapDatasetToRangeAxis(GraphSeries.LEFT, GraphSeries.LEFT);
        plot.mapDatasetToRangeAxis(GraphSeries.RIGHT, GraphSeries.RIGHT);

        chart = new JFreeChart(null, TITLE_FONT, plot, true);
        chart.setBackgroundPaint(Color.WHITE);
        chart.setPadding(new RectangleInsets(8, 8, 8, 12));
        LegendTitle legendTitle = chart.getLegend();
        legendTitle.setFrame(BlockBorder.NONE);
        legendTitle.setItemFont(LABEL_FONT);
        legendTitle.setItemPaint(TEXT);
        legendTitle.setPosition(RectangleEdge.BOTTOM);

        panel = new Panel(chart);
        panel.setPopupMenu(null);
        panel.setDisplayToolTips(false);
        // Draw at the panel's own size: no stretching of a fixed-size picture.
        panel.setMinimumDrawWidth(0);
        panel.setMinimumDrawHeight(0);
        panel.setMaximumDrawWidth(20_000);
        panel.setMaximumDrawHeight(20_000);
        panel.setMouseZoomable(true);
        panel.setMouseWheelEnabled(true);
        panel.setZoomAroundAnchor(true);

        // After ChartPanel's own listeners, so the axes have already moved.
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                interacting = true;
                panel.gesture = Gesture.OTHER;
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                interacting = false;
                adopt(panel.gesture);
            }

            @Override
            public void mouseWheelMoved(java.awt.event.MouseWheelEvent e) {
                adopt(Gesture.OTHER);
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                listener.cursor(describe(e.getPoint()));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                listener.cursor("");
            }
        };
        panel.addMouseListener(mouse);
        panel.addMouseMotionListener(mouse);
        panel.addMouseWheelListener(mouse);
    }

    ChartPanel panel() {
        return panel;
    }

    /** True while the user is dragging on the graph. */
    boolean isInteracting() {
        return interacting;
    }

    /** The width, in pixels, there is to draw points across. */
    int plotWidth() {
        Rectangle2D area = panel.getScreenDataArea();
        return (area == null || area.getWidth() < 50) ? 800 : (int) area.getWidth();
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Drawing
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Draws the series over a stretch of time.
     *
     * @param series      every series of the graph
     * @param xSeries     the series the others are plotted against, or
     *                    {@code null} to plot them against time
     * @param fromMs      the start of the stretch
     * @param toMs        its end
     * @param toleranceMs how far apart in time two points may be and still
     *                    be paired, when plotting against {@code xSeries}
     * @param width       the pixels the points are spread across
     */
    void refresh(List<GraphSeries> series, GraphSeries xSeries, double fromMs, double toMs,
                 double toleranceMs, int width) {
        if (!(toMs > fromMs)) {
            toMs = fromMs + 1000;
        }
        boolean time = xSeries == null;
        chart.setNotify(false);
        try {
            setAxisKinds(time);

            DefaultXYDataset[] datasets = {new DefaultXYDataset(), new DefaultXYDataset()};
            AxisSettings[] ySettings = {leftAxis, rightAxis};
            double[] min = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
            double[] max = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
            int[] onAxis = new int[2];
            Set<String> names = new HashSet<>();
            String[] axisNames = new String[2];
            Set<String>[] axisUnits = new Set[] {new HashSet<String>(), new HashSet<String>()};

            for (GraphSeries s : series) {
                if (s == xSeries || s.channel == null) {
                    continue;
                }
                double[][] data = time
                        ? s.buffer.window(fromMs, toMs, width)
                        : SampleBuffer.paired(xSeries.buffer, s.buffer, fromMs, toMs,
                                toleranceMs, MAX_SCATTER_POINTS);
                boolean logY = ySettings[s.axis].log;
                boolean logX = !time && xAxis.log;
                for (int i = 0; i < data[0].length; i++) {
                    double x = data[0][i];
                    double y = data[1][i];
                    // A logarithmic axis has no place for zero or less.
                    if ((logY && y <= 0) || (logX && x <= 0)) {
                        data[1][i] = Double.NaN;
                        continue;
                    }
                    if (Double.isNaN(y) || (time && (x < fromMs || x > toMs))) {
                        continue;
                    }
                    min[s.axis + 1] = Math.min(min[s.axis + 1], y);
                    max[s.axis + 1] = Math.max(max[s.axis + 1], y);
                    if (!time) {
                        min[0] = Math.min(min[0], x);
                        max[0] = Math.max(max[0], x);
                    }
                }
                String name = s.name();
                for (int n = 2; !names.add(name); n++) {
                    name = s.name() + " (" + n + ")";
                }
                datasets[s.axis].addSeries(name, data);
                int index = datasets[s.axis].getSeriesCount() - 1;
                XYLineAndShapeRenderer renderer = renderers[s.axis];
                renderer.setSeriesPaint(index, s.color, false);
                renderer.setSeriesStroke(index, new BasicStroke(lineWidth,
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND), false);
                double dot = Math.max(5, lineWidth * 2.5);
                renderer.setSeriesShape(index,
                        new Ellipse2D.Double(-dot / 2, -dot / 2, dot, dot), false);
                renderer.setSeriesLinesVisible(index, s.style != GraphSeries.Style.POINTS);
                renderer.setSeriesShapesVisible(index, s.style != GraphSeries.Style.LINE);
                onAxis[s.axis]++;
                axisNames[s.axis] = s.nameWithUnit();
                axisUnits[s.axis].add(s.channel.unit());
            }
            for (int i = 0; i < datasets.length; i++) {
                plot.setDataset(i, datasets[i]);
            }

            // The limits.
            ValueAxis domain = plot.getDomainAxis();
            if (time) {
                domain.setRange(fromMs, toMs);
                ((DateAxis) domain).setTimeZone(zone());
                setTimeTicks((DateAxis) domain, toMs - fromMs, width);
                domain.setLabel(dateLabel(fromMs, toMs));
            } else {
                apply(domain, xAxis, min[0], max[0]);
                domain.setLabel(xAxis.title.isEmpty() ? xSeries.nameWithUnit() : xAxis.title);
            }
            for (int a = 0; a < 2; a++) {
                ValueAxis axis = plot.getRangeAxis(a);
                apply(axis, ySettings[a], min[a + 1], max[a + 1]);
                // The right axis is there only when something is on it.
                axis.setVisible(a == GraphSeries.LEFT || onAxis[a] > 0);
                String label = ySettings[a].title;
                if (label.isEmpty() && onAxis[a] == 1) {
                    label = axisNames[a];
                } else if (label.isEmpty() && axisUnits[a].size() == 1) {
                    label = axisUnits[a].iterator().next();
                }
                axis.setLabel(label.isEmpty() ? null : label);
            }
            given[0] = domain.getRange();
            given[1] = plot.getRangeAxis(0).getRange();
            given[2] = plot.getRangeAxis(1).getRange();

            plot.setDomainGridlinesVisible(grid);
            plot.setRangeGridlinesVisible(grid);
            // With one series the axis title already names it.
            chart.getLegend().setVisible(legend && onAxis[0] + onAxis[1] > 1);
            chart.setTitle(title.isEmpty() ? null : title);
            if (chart.getTitle() != null) {
                chart.getTitle().setPaint(TEXT);
            }
        } finally {
            chart.setNotify(true);
        }
    }

    /** Gives each axis the kind its settings ask for: time, linear or logarithmic. */
    private void setAxisKinds(boolean time) {
        ValueAxis domain = plot.getDomainAxis();
        if (time != timeAxis || (!time && (domain instanceof NiceLogAxis) != xAxis.log)) {
            timeAxis = time;
            plot.setDomainAxis(styled(time ? new DateAxis()
                    : xAxis.log ? new NiceLogAxis() : new NumberAxis()));
        }
        AxisSettings[] ySettings = {leftAxis, rightAxis};
        for (int a = 0; a < 2; a++) {
            if ((plot.getRangeAxis(a) instanceof NiceLogAxis) != ySettings[a].log) {
                plot.setRangeAxis(a, styled(ySettings[a].log ? new NiceLogAxis() : new NumberAxis()));
            }
        }
    }

    private static ValueAxis styled(ValueAxis axis) {
        axis.setAutoRange(false);
        axis.setTickLabelFont(TICK_FONT);
        axis.setTickLabelPaint(TEXT);
        axis.setLabelFont(LABEL_FONT);
        axis.setLabelPaint(TEXT);
        axis.setAxisLinePaint(AXIS_LINE);
        axis.setTickMarkPaint(AXIS_LINE);
        axis.setLowerMargin(0);
        axis.setUpperMargin(0);
        return axis;
    }

    /**
     * Sets a value axis's limits: round numbers around the data if its
     * settings say to follow the data, else the limits the settings hold.
     */
    private static void apply(ValueAxis axis, AxisSettings settings, double min, double max) {
        boolean usable = settings.max > settings.min && (!settings.log || settings.min > 0);
        double step;
        if (settings.auto || !usable) {
            NiceScale.Scale scale = settings.log ? NiceScale.log(min, max) : NiceScale.linear(min, max);
            settings.min = scale.lower();
            settings.max = scale.upper();
            step = scale.step();
        } else {
            step = NiceScale.stepFor(settings.min, settings.max);
        }
        if (axis instanceof NumberAxis number) {
            // The last argument stops JFreeChart choosing a spacing of its own.
            double largest = Math.max(Math.abs(settings.min), Math.abs(settings.max));
            number.setTickUnit(new NumberTickUnit(step, NiceScale.format(step, largest)),
                    false, true);
        }
        axis.setInverted(settings.inverted);
        axis.setRange(settings.min, settings.max);
    }

    /** Tick spacings for a time axis, in seconds: round amounts of time. */
    private static final int[] TIME_STEPS = {
            1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800,
            3600, 2 * 3600, 3 * 3600, 6 * 3600, 12 * 3600, 86_400, 2 * 86_400, 7 * 86_400};

    /**
     * Spaces the time axis's ticks a round amount of time apart, few
     * enough to read: about one for every 110 pixels. Left to itself,
     * JFreeChart fits in as many as it can.
     */
    private static void setTimeTicks(DateAxis axis, double spanMs, int width) {
        double most = Math.max(3, width / 110.0);
        int step = TIME_STEPS[TIME_STEPS.length - 1];
        for (int candidate : TIME_STEPS) {
            if (spanMs / 1000 / candidate <= most) {
                step = candidate;
                break;
            }
        }
        // Times of day, with the seconds only when ticks are less than a
        // minute apart; the day is in the axis's title. Ticks a day or
        // more apart are days.
        String pattern = (step < 60) ? "HH:mm:ss" : (step < 86_400) ? "HH:mm" : "d MMM";
        SimpleDateFormat format = new SimpleDateFormat(pattern);
        format.setTimeZone(axis.getTimeZone());
        DateTickUnit unit = (step >= 86_400)
                ? new DateTickUnit(DateTickUnitType.DAY, step / 86_400, format)
                : (step >= 3600) ? new DateTickUnit(DateTickUnitType.HOUR, step / 3600, format)
                : (step >= 60) ? new DateTickUnit(DateTickUnitType.MINUTE, step / 60, format)
                : new DateTickUnit(DateTickUnitType.SECOND, step, format);
        axis.setTickUnit(unit, false, true);
    }

    private TimeZone zone() {
        return utc ? TimeZone.getTimeZone("UTC") : TimeZone.getDefault();
    }

    /** The day or days on show, which the tick labels (times of day) leave out. */
    private String dateLabel(double fromMs, double toMs) {
        SimpleDateFormat day = new SimpleDateFormat("d MMM yyyy");
        day.setTimeZone(zone());
        String from = day.format(new Date((long) fromMs));
        String to = day.format(new Date((long) toMs));
        return (from.equals(to) ? from : from + " to " + to) + (utc ? " (UTC)" : "");
    }

    // ────────────────────────────────────────────────────────────────────────
    //  The mouse
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Takes up whatever limits the user has just dragged or scrolled the
     * axes to, moved to round numbers, as those axes' fixed limits.
     */
    private void adopt(Gesture gesture) {
        ValueAxis[] axes = {plot.getDomainAxis(), plot.getRangeAxis(0), plot.getRangeAxis(1)};
        AxisSettings[] settings = {xAxis, leftAxis, rightAxis};
        boolean changed = false;
        Range time = null;
        for (int i = 0; i < axes.length; i++) {
            Range now = axes[i].getRange();
            if (given[i] == null || same(now, given[i])) {
                continue;
            }
            if (i == 0 && timeAxis) {
                time = now;
                continue;
            }
            if (!axes[i].isVisible()) {
                continue; // the unused right axis moves with the rest; let it
            }
            AxisSettings s = settings[i];
            double lower = now.getLowerBound();
            double upper = now.getUpperBound();
            if (s.log) {
                if (lower > 0) {
                    NiceScale.Scale scale = (gesture == Gesture.BOX)
                            ? NiceScale.log(lower, upper) : NiceScale.snappedLog(lower, upper);
                    lower = scale.lower();
                    upper = scale.upper();
                }
            } else {
                // A box is opened out to whole tick steps; a drag or a
                // scroll is rounded to the nearest small step, so that
                // each one takes effect.
                NiceScale.Scale scale = (gesture == Gesture.BOX)
                        ? NiceScale.linear(lower, upper) : NiceScale.snapped(lower, upper);
                lower = scale.lower();
                upper = scale.upper();
            }
            s.auto = false;
            s.min = lower;
            s.max = upper;
            changed = true;
        }
        // Told last: the listener redraws, which puts every axis back
        // to what its settings say.
        if (time != null) {
            listener.timeWindowChosen(time.getLowerBound(), time.getUpperBound());
        } else if (changed) {
            listener.axesChanged();
        }
    }

    private static boolean same(Range a, Range b) {
        double tolerance = Math.abs(b.getLength()) * 1e-9;
        return Math.abs(a.getLowerBound() - b.getLowerBound()) <= tolerance
                && Math.abs(a.getUpperBound() - b.getUpperBound()) <= tolerance;
    }

    /** What the axes read at a point of the panel; empty if it is off the plot. */
    private String describe(Point point) {
        Rectangle2D area = panel.getScreenDataArea();
        if (area == null || !area.contains(point)) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        ValueAxis domain = plot.getDomainAxis();
        double x = domain.java2DToValue(point.getX(), area, plot.getDomainAxisEdge());
        if (timeAxis) {
            SimpleDateFormat format = new SimpleDateFormat("HH:mm:ss");
            format.setTimeZone(zone());
            text.append(format.format(new Date((long) x)));
        } else {
            text.append("X ").append(readout(x, domain));
        }
        String[] sides = {"Left", "Right"};
        for (int a = 0; a < 2; a++) {
            ValueAxis axis = plot.getRangeAxis(a);
            if (axis.isVisible()) {
                double y = axis.java2DToValue(point.getY(), area, plot.getRangeAxisEdge(a));
                text.append("     ").append(sides[a]).append(' ').append(readout(y, axis));
            }
        }
        return text.toString();
    }

    /** A value to two more digits than the axis's tick labels show. */
    private static String readout(double value, ValueAxis axis) {
        double span = axis.getRange().getLength();
        double largest = Math.max(Math.abs(axis.getLowerBound()), Math.abs(axis.getUpperBound()));
        return NiceScale.format(NiceScale.stepFor(0, span) / 100, largest).format(value);
    }

    // ────────────────────────────────────────────────────────────────────────
    //  A picture of it
    // ────────────────────────────────────────────────────────────────────────

    /**
     * The graph as shown, as an image.
     *
     * @param scale how many image pixels to each screen pixel; 2 gives a
     *              sharper picture of the same layout
     */
    BufferedImage image(int scale) {
        int width = panel.getWidth() > 0 ? panel.getWidth() : 1000;
        int height = panel.getHeight() > 0 ? panel.getHeight() : 600;
        BufferedImage drawn = chart.createBufferedImage(width * scale, height * scale,
                width, height, null);
        // JPEG has no transparency: flatten onto white.
        BufferedImage image = new BufferedImage(drawn.getWidth(), drawn.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.drawImage(drawn, 0, 0, null);
        g.dispose();
        return image;
    }
}
