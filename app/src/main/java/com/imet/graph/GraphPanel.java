package com.imet.graph;

import com.imet.AppPaths;
import com.imet.Console;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The Graph tab: plots values from the devices connected in the other
 * tabs, against time or against one another. Not in the SoW.
 * <p>
 * It is the app's own: it takes its numbers from the devices' Data
 * screens through {@link DataFeeds}, and plugins and lexicons know
 * nothing of it.
 * <p>
 * On the left is the graph; on the right, what is on it and how it is
 * drawn. The graph itself carries as little as it can: no tooltips, no
 * markers unless asked for, and where the pointer is reads out in a line
 * underneath.
 */
public class GraphPanel extends JPanel {

    private static final Color BACKGROUND   = new Color(228, 230, 235);
    private static final Color CARD_BG      = Color.WHITE;
    private static final Color BUTTON_COLOR = new Color(122, 162, 214);
    private static final Color LABEL_TEXT   = new Color(0x666666);
    private static final Color ERROR_RED    = new Color(255, 25, 25);
    private static final Color STATUS_GREY  = new Color(0x999999);

    /**
     * Series colors, given out in this order and kept by a series for as
     * long as it is on the graph. Eight hues that stay apart for
     * color-blind readers too; a ninth would not, so eight is the most a
     * graph takes.
     */
    private static final Color[] PALETTE = {
            new Color(0x257DE0), new Color(0xF47230), new Color(0x00B894), new Color(0xF2A600),
            new Color(0xEE7FAC), new Color(0x008A17), new Color(0x6A4CE2), new Color(0xEC4647),
    };

    /** How many points a series keeps unless told otherwise: a day at one a second. */
    private static final int DEFAULT_CAPACITY = 100_000;
    private static final int MIN_CAPACITY = 1_000;
    private static final int MAX_CAPACITY = 100_000_000;

    /** How often the graph is redrawn while it is on show. */
    private static final int REFRESH_MS = 250;

    /** The stretches of time the graph can follow; 0 means everything kept. */
    private static final Map<String, Long> WINDOWS = new LinkedHashMap<>();
    static {
        WINDOWS.put("Last minute", 60_000L);
        WINDOWS.put("Last 5 minutes", 5 * 60_000L);
        WINDOWS.put("Last 15 minutes", 15 * 60_000L);
        WINDOWS.put("Last hour", 3_600_000L);
        WINDOWS.put("Last 6 hours", 6 * 3_600_000L);
        WINDOWS.put("Last 24 hours", 24 * 3_600_000L);
        WINDOWS.put("Last 48 hours", 48 * 3_600_000L);
        WINDOWS.put("Everything", 0L);
    }

    private static final String X_TIME = "Time";

    // ── State ────────────────────────────────────────────────────────────────

    private final List<GraphSeries> series = new ArrayList<>();
    private final Map<GraphSeries, SeriesRow> rows = new LinkedHashMap<>();

    /** The series the others are plotted against; null for time. */
    private GraphSeries xSeries;

    /** Points kept per series. */
    private int capacity = DEFAULT_CAPACITY;

    /**
     * A buffer set aside when the size was set while the graph had no
     * series, for the first one added: so that setting a size always
     * shows whether there is the memory for it.
     */
    private SampleBuffer spare;

    /** The stretch of time followed, in ms; 0 for everything. */
    private long windowMs = 15 * 60_000L;

    /** False once the user has zoomed or moved the time axis; the graph then stays put. */
    private boolean following = true;
    private double chosenFromMs;
    private double chosenToMs;

    private boolean paused;
    private long pausedAtMs;

    /** How far apart in time two points may be to be paired in a scatter. */
    private double toleranceMs = 2000;

    private int imageScale = 2;

    /** The timer doesn't redraw before this {@link System#nanoTime}; see {@link #refresh}. */
    private long nextRefreshNs;

    /** Set when something changed that the next tick of the timer must draw. */
    private boolean dirty = true;

    /** True while the controls are being filled in by the program, not the user. */
    private boolean updating;

    private final Set<DataFeed> listening = new HashSet<>();
    private final DataFeed.Listener feedListener = this::samples;
    private final Runnable feedsListener = this::feedsChanged;
    private final Timer timer = new Timer(REFRESH_MS, e -> tick());

    // ── Controls ─────────────────────────────────────────────────────────────

    private final GraphChart chart;
    private JLabel statusLabel;
    private JLabel cursorLabel;
    private JButton pauseButton;
    private JButton addSeriesButton;
    private JLabel seriesHint;
    private JPanel seriesPanel;
    private JComboBox<Object> xCombo;
    private JComboBox<String> windowCombo;
    private JLabel zoomedLabel;
    private JCheckBox utcBox;
    private JPanel xScalePanel;
    private JSpinner toleranceSpinner;
    private AxisControls xControls;
    private AxisControls leftControls;
    private AxisControls rightControls;
    private JSpinner capacitySpinner;
    private JLabel memoryNote;

    public GraphPanel() {
        chart = new GraphChart(new GraphChart.ViewListener() {
            @Override
            public void timeWindowChosen(double fromMs, double toMs) {
                following = false;
                chosenFromMs = fromMs;
                chosenToMs = toMs;
                viewChanged();
            }

            @Override
            public void axesChanged() {
                viewChanged();
            }

            @Override
            public void resetView() {
                GraphPanel.this.resetView();
            }

            @Override
            public void cursor(String text) {
                cursorLabel.setText(text.isEmpty() ? " " : text);
            }
        });

        setLayout(new BorderLayout());
        setBackground(BACKGROUND);
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        JPanel card = new JPanel(new BorderLayout(12, 8));
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));
        card.add(createToolbar(), BorderLayout.NORTH);
        card.add(createGraphArea(), BorderLayout.CENTER);
        card.add(createSidePanel(), BorderLayout.EAST);
        add(card, BorderLayout.CENTER);

        DataFeeds.addListener(feedsListener);
        feedsChanged();
        updateMemoryNote();
        timer.start();
    }

    /** Called when the tab is closed: lets go of the devices' feeds. */
    public void close() {
        timer.stop();
        DataFeeds.removeListener(feedsListener);
        for (DataFeed feed : listening) {
            feed.removeListener(feedListener);
        }
        listening.clear();
        series.clear();
        spare = null;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Data arriving
    // ────────────────────────────────────────────────────────────────────────

    /** A device's data line: each series of that device takes its value. */
    private void samples(DataFeed feed, long timeMs, double[] values) {
        for (GraphSeries s : series) {
            if (s.feed == feed && s.channelIndex >= 0 && s.channelIndex < values.length) {
                s.buffer.add(timeMs, values[s.channelIndex]);
                dirty = true;
            }
        }
    }

    /**
     * A device connected or disconnected. Each series is tied to the feed
     * of the device it names, if that device is connected: a series whose
     * device comes back carries on where it left off, after a gap.
     */
    private void feedsChanged() {
        Set<DataFeed> used = new HashSet<>();
        for (GraphSeries s : series) {
            DataFeed feed = DataFeeds.named(s.deviceName);
            if (s.feed != null && feed != s.feed && s.buffer.size() > 0) {
                // Nothing arrives until it is back: break the line here.
                s.buffer.add(System.currentTimeMillis(), Double.NaN);
            }
            s.feed = feed;
            s.channelIndex = (feed != null && s.channel != null) ? feed.indexOf(s.channel.id()) : -1;
            if (feed != null) {
                used.add(feed);
            }
        }
        for (DataFeed feed : new ArrayList<>(listening)) {
            if (!used.contains(feed)) {
                feed.removeListener(feedListener);
                listening.remove(feed);
            }
        }
        for (DataFeed feed : used) {
            if (listening.add(feed)) {
                feed.addListener(feedListener);
            }
        }
        for (SeriesRow row : rows.values()) {
            row.fill();
        }
        updateSeriesControls();
        dirty = true;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Series
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Adds a series for a connected device's value.
     *
     * @param deviceName the device, as its feed names it
     * @param channelId  which value, or {@code null} for the device's
     *                   first that isn't on the graph yet
     * @return the series, or {@code null} if it couldn't be added (the
     *         status line says why)
     */
    public GraphSeries addSeries(String deviceName, String channelId) {
        if (series.size() >= PALETTE.length) {
            showStatus("Maximum of " + PALETTE.length + " series per graph.", ERROR_RED);
            return null;
        }
        DataFeed feed = DataFeeds.named(deviceName);
        if (feed == null || feed.channels().isEmpty()) {
            showStatus(deviceName + " is not connected.", ERROR_RED);
            return null;
        }
        DataFeed.Channel channel = null;
        for (DataFeed.Channel c : feed.channels()) {
            if (channelId != null ? c.id().equals(channelId) : !isPlotted(deviceName, c)) {
                channel = c;
                break;
            }
        }
        if (channel == null) {
            channel = feed.channels().get(0);
        }
        SampleBuffer buffer;
        if (spare != null && spare.capacity() == capacity) {
            buffer = spare;
        } else {
            try {
                buffer = new SampleBuffer(capacity);
            } catch (OutOfMemoryError e) {
                showStatus("Insufficient memory for another series of "
                        + grouped(capacity) + " points. Reduce Points per series.", ERROR_RED);
                return null;
            }
        }
        spare = null;

        GraphSeries added = new GraphSeries(deviceName, channel, freeColor(), buffer);
        series.add(added);
        SeriesRow row = new SeriesRow(added);
        rows.put(added, row);
        seriesPanel.add(row.panel);
        feedsChanged();
        fillXCombo();
        updateMemoryNote();
        showStatus("", STATUS_GREY);
        seriesPanel.revalidate();
        return added;
    }

    private boolean isPlotted(String deviceName, DataFeed.Channel channel) {
        for (GraphSeries s : series) {
            if (s.deviceName.equals(deviceName) && s.channel != null
                    && s.channel.id().equals(channel.id())) {
                return true;
            }
        }
        return false;
    }

    /** The first palette color no series has. A color belongs to its series, not its position. */
    private Color freeColor() {
        for (Color color : PALETTE) {
            boolean taken = false;
            for (GraphSeries s : series) {
                taken |= s.color.equals(color);
            }
            if (!taken) {
                return color;
            }
        }
        return PALETTE[series.size() % PALETTE.length];
    }

    private void removeSeries(GraphSeries removed) {
        series.remove(removed);
        SeriesRow row = rows.remove(removed);
        if (row != null) {
            seriesPanel.remove(row.panel);
        }
        if (xSeries == removed) {
            xSeries = null;
        }
        feedsChanged();
        fillXCombo();
        updateMemoryNote();
        seriesPanel.revalidate();
        seriesPanel.repaint();
    }

    /** Plots the other series against this one; {@code null} for against time. */
    public void setXSeries(GraphSeries x) {
        xSeries = series.contains(x) ? x : null;
        fillXCombo();
        dirty = true;
    }

    public List<GraphSeries> series() {
        return List.copyOf(series);
    }

    private void updateSeriesControls() {
        boolean devices = !DataFeeds.all().isEmpty();
        addSeriesButton.setEnabled(devices && series.size() < PALETTE.length);
        if (!devices) {
            seriesHint.setText("<html>Connect a device in another tab to add series.</html>");
        } else if (series.isEmpty()) {
            seriesHint.setText("<html>Add a series to begin.</html>");
        } else {
            seriesHint.setText("");
        }
        seriesHint.setVisible(!seriesHint.getText().isEmpty());
    }

    /** The controls of one series, two lines in the side panel. */
    private final class SeriesRow {
        final GraphSeries s;
        final JPanel panel = new JPanel(new GridBagLayout());
        final JButton swatch = new JButton() {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(s.color);
                g.fillRect(0, 0, getWidth(), getHeight());
            }
        };
        final JComboBox<String> deviceCombo = new JComboBox<>();
        final JComboBox<DataFeed.Channel> channelCombo = new JComboBox<>();
        final JComboBox<String> axisCombo = new JComboBox<>(new String[] {"Left axis", "Right axis"});
        final JComboBox<GraphSeries.Style> styleCombo = new JComboBox<>(GraphSeries.Style.values());

        private static final String NOT_CONNECTED = " (not connected)";

        SeriesRow(GraphSeries s) {
            this.s = s;
            panel.setBackground(CARD_BG);
            panel.setBorder(BorderFactory.createEmptyBorder(0, 0, 10, 0));
            panel.setAlignmentX(Component.LEFT_ALIGNMENT);

            swatch.setPreferredSize(new Dimension(18, 18));
            swatch.setMinimumSize(new Dimension(18, 18));
            swatch.setBorder(BorderFactory.createEmptyBorder());
            swatch.setFocusPainted(false);
            swatch.setToolTipText("Color");
            swatch.addActionListener(e -> {
                Color chosen = JColorChooser.showDialog(GraphPanel.this, "Series Color", s.color);
                if (chosen != null) {
                    s.color = chosen;
                    swatch.repaint();
                    dirty = true;
                }
            });

            JButton remove = new JButton("×");
            remove.setMargin(new Insets(0, 4, 0, 4));
            remove.setContentAreaFilled(false);
            remove.setBorderPainted(false);
            remove.setFocusable(false);
            remove.setToolTipText("Remove series");
            remove.addActionListener(e -> removeSeries(s));

            // Three lines: color, device and remove; then the value; then
            // axis and style. The last two are indented under the device.
            JPanel first = new JPanel(new BorderLayout(6, 0));
            first.setBackground(CARD_BG);
            JPanel swatchHolder = new JPanel(new GridBagLayout());
            swatchHolder.setBackground(CARD_BG);
            swatchHolder.add(swatch);
            first.add(swatchHolder, BorderLayout.WEST);
            first.add(deviceCombo, BorderLayout.CENTER);
            first.add(remove, BorderLayout.EAST);
            JPanel third = new JPanel(new GridLayout(1, 2, 6, 0));
            third.setBackground(CARD_BG);
            third.add(axisCombo);
            third.add(styleCombo);

            GridBagConstraints c = new GridBagConstraints();
            c.gridx = 0;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(0, 0, 3, 0);
            panel.add(first, c);
            c.insets = new Insets(0, 24, 3, 0);
            panel.add(channelCombo, c);
            panel.add(third, c);

            deviceCombo.addActionListener(e -> {
                if (!updating && deviceCombo.getSelectedItem() != null) {
                    String name = ((String) deviceCombo.getSelectedItem()).replace(NOT_CONNECTED, "");
                    if (!name.equals(s.deviceName)) {
                        changeDevice(name);
                    }
                }
            });
            channelCombo.addActionListener(e -> {
                DataFeed.Channel chosen = (DataFeed.Channel) channelCombo.getSelectedItem();
                if (!updating && chosen != null && !chosen.equals(s.channel)) {
                    s.channel = chosen;
                    s.buffer.clear(); // what it holds is another value's
                    feedsChanged();
                    fillXCombo();
                }
            });
            axisCombo.addActionListener(e -> {
                s.axis = axisCombo.getSelectedIndex();
                dirty = true;
            });
            styleCombo.addActionListener(e -> {
                s.style = (GraphSeries.Style) styleCombo.getSelectedItem();
                dirty = true;
            });
            fill();
        }

        private void changeDevice(String name) {
            DataFeed feed = DataFeeds.named(name);
            s.deviceName = name;
            s.buffer.clear();
            if (feed != null && !feed.channels().isEmpty()) {
                // The same value on the new device, if it has it.
                int same = (s.channel == null) ? -1 : feed.indexOf(s.channel.id());
                s.channel = feed.channels().get(Math.max(0, same));
            }
            feedsChanged();
            fillXCombo();
        }

        /** Fills the menus with what is connected now. */
        void fill() {
            updating = true;
            try {
                deviceCombo.removeAllItems();
                boolean connected = false;
                for (DataFeed feed : DataFeeds.all()) {
                    deviceCombo.addItem(feed.name());
                    connected |= feed.name().equals(s.deviceName);
                }
                if (!connected) {
                    deviceCombo.addItem(s.deviceName + NOT_CONNECTED);
                }
                deviceCombo.setSelectedItem(connected ? s.deviceName : s.deviceName + NOT_CONNECTED);

                channelCombo.removeAllItems();
                boolean listed = false;
                if (s.feed != null) {
                    for (DataFeed.Channel channel : s.feed.channels()) {
                        channelCombo.addItem(channel);
                        listed |= channel.equals(s.channel);
                    }
                }
                if (!listed && s.channel != null) {
                    channelCombo.addItem(s.channel); // the device no longer reports it
                }
                channelCombo.setSelectedItem(s.channel);
                axisCombo.setSelectedIndex(s.axis);
                styleCombo.setSelectedItem(s.style);
            } finally {
                updating = false;
            }
        }
    }

    // ────────────────────────────────────────────────────────────────────────
    //  The view
    // ────────────────────────────────────────────────────────────────────────

    private void tick() {
        if (!isShowing() || chart.isInteracting() || System.nanoTime() < nextRefreshNs) {
            return;
        }
        // While following, the time axis moves on even with no new points.
        if (dirty || (following && !paused)) {
            refresh();
        }
    }

    private void refresh() {
        long started = System.nanoTime();
        try {
            draw();
        } finally {
            // A graph that is slow to draw (days of data, many series) is
            // drawn less often, so that drawing takes a tenth of the time
            // at most and the rest of the app stays quick.
            long took = System.nanoTime() - started;
            nextRefreshNs = System.nanoTime() + 9 * took;
        }
    }

    private void draw() {
        dirty = false;
        double now = paused ? pausedAtMs : System.currentTimeMillis();
        double from;
        double to;
        if (!following) {
            from = chosenFromMs;
            to = chosenToMs;
        } else if (windowMs > 0) {
            from = now - windowMs;
            to = now;
        } else {
            from = now - 60_000;
            for (GraphSeries s : series) {
                if (s.buffer.size() > 0) {
                    from = Math.min(from, s.buffer.time(0));
                }
            }
            to = now;
        }
        chart.refresh(series, xSeries, from, to, toleranceMs, chart.plotWidth());

        zoomedLabel.setVisible(!following);
        xControls.show(chart.xAxis);
        leftControls.show(chart.leftAxis);
        rightControls.show(chart.rightAxis);
    }

    /** The user changed the view with the mouse, or a control did. */
    private void viewChanged() {
        dirty = true;
        refresh();
    }

    /** Back to following the data, with every axis sized to it. */
    public void resetView() {
        following = true;
        chart.xAxis.auto = true;
        chart.leftAxis.auto = true;
        chart.rightAxis.auto = true;
        viewChanged();
    }

    private void togglePause() {
        paused = !paused;
        pausedAtMs = System.currentTimeMillis();
        pauseButton.setText(paused ? "Resume" : "Pause");
        // Only the picture stops; points go on being collected.
        showStatus(paused ? "Paused. Data collection continues." : "", STATUS_GREY);
        viewChanged();
    }

    private void clear() {
        boolean any = false;
        for (GraphSeries s : series) {
            any |= s.buffer.size() > 0;
        }
        if (!any) {
            return;
        }
        int answer = JOptionPane.showConfirmDialog(this,
                "Discard all collected points for every series?",
                "Clear", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            return;
        }
        for (GraphSeries s : series) {
            s.buffer.clear();
        }
        viewChanged();
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Memory
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Sets how many points each series keeps, setting the memory aside
     * there and then, so that a size that is accepted is a size that
     * works. If there isn't the memory, nothing changes.
     *
     * @return whether the size was taken
     */
    public boolean setCapacity(int points) {
        points = Math.max(MIN_CAPACITY, Math.min(MAX_CAPACITY, points));
        List<SampleBuffer> resized = new ArrayList<>();
        SampleBuffer newSpare = null;
        try {
            for (GraphSeries s : series) {
                resized.add(s.buffer.resized(points));
            }
            if (series.isEmpty()) {
                newSpare = new SampleBuffer(points);
            }
        } catch (OutOfMemoryError e) {
            resized.clear();
            long needed = (long) points * SampleBuffer.BYTES_PER_POINT * Math.max(1, series.size());
            showStatus("Insufficient memory for " + grouped(points)
                    + " points per series (" + megabytes(needed) + " required, "
                    + megabytes(Runtime.getRuntime().maxMemory()) + " available)."
                    + " Enter a smaller value.", ERROR_RED);
            capacitySpinner.setValue(capacity);
            return false;
        }
        for (int i = 0; i < series.size(); i++) {
            series.get(i).buffer = resized.get(i);
        }
        spare = newSpare;
        capacity = points;
        capacitySpinner.setValue(points);
        updateMemoryNote();
        showStatus("Buffer set to " + grouped(points) + " points per series.", STATUS_GREY);
        dirty = true;
        return true;
    }

    private void updateMemoryNote() {
        int points = ((Number) capacitySpinner.getValue()).intValue();
        int count = Math.max(1, series.size());
        long bytes = (long) points * SampleBuffer.BYTES_PER_POINT * count;
        String applied = (points == capacity) ? "" : " Not yet applied.";
        memoryNote.setText("<html>" + grouped(points) + " points per series: "
                + duration(points) + " at 1 point/s, " + megabytes(bytes) + " for "
                + (count == 1 ? "1 series" : count + " series")
                + ". Memory is allocated on Apply; large values require substantial RAM."
                + applied + "</html>");
    }

    private static String grouped(long number) {
        return String.format("%,d", number);
    }

    private static String megabytes(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        return (mb >= 1024) ? String.format("%.1f GB", mb / 1024)
                : (mb >= 10) ? String.format("%.0f MB", mb) : String.format("%.1f MB", mb);
    }

    private static String duration(long seconds) {
        if (seconds >= 2 * 86_400) {
            return String.format("%.1f days", seconds / 86_400.0);
        } else if (seconds >= 2 * 3600) {
            return String.format("%.0f hours", seconds / 3600.0);
        }
        return String.format("%.0f minutes", seconds / 60.0);
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Saving
    // ────────────────────────────────────────────────────────────────────────

    private void saveImage() {
        Path file = chooseSaveFile("Save Image", "jpg",
                new FileNameExtensionFilter("JPEG image (*.jpg)", "jpg", "jpeg"),
                new FileNameExtensionFilter("PNG image (*.png)", "png"));
        if (file != null) {
            saveImage(file);
        }
    }

    /** Saves the graph as it is shown: a PNG if the name ends in .png, else a JPEG. */
    public void saveImage(Path file) {
        try {
            GraphExport.writeImage(chart.image(imageScale), file);
            showStatus("Saved " + file.getFileName(), STATUS_GREY);
            statusLabel.setToolTipText(file.toString());
        } catch (IOException | OutOfMemoryError e) {
            Console.log("Could not save " + file + ": " + e);
            showStatus("Could not save " + file.getFileName() + ": " + e.getMessage(), ERROR_RED);
        }
    }

    private void saveData() {
        if (series.isEmpty()) {
            showStatus("No data to save.", STATUS_GREY);
            return;
        }
        Path file = chooseSaveFile("Save Data", "csv",
                new FileNameExtensionFilter("CSV file (*.csv)", "csv"));
        if (file != null) {
            saveData(file);
        }
    }

    /** Saves every point the series hold, not only those on show, as CSV. */
    public void saveData(Path file) {
        if (series.isEmpty()) {
            showStatus("No data to save.", STATUS_GREY);
            return;
        }
        try {
            ZoneId zone = chart.utc ? ZoneOffset.UTC : ZoneId.systemDefault();
            int rows = GraphExport.writeCsv(series, zone, file);
            showStatus("Saved " + grouped(rows) + " rows to " + file.getFileName(), STATUS_GREY);
            statusLabel.setToolTipText(file.toString());
        } catch (IOException e) {
            Console.log("Could not save " + file + ": " + e);
            showStatus("Could not save " + file.getFileName() + ": " + e.getMessage(), ERROR_RED);
        }
    }

    /**
     * Asks where to save, starting in the app's Data folder, and checks
     * before replacing a file.
     *
     * @return the file, or {@code null} if the user cancelled
     */
    private Path chooseSaveFile(String title, String extension, FileNameExtensionFilter... filters) {
        Path dir = AppPaths.dataDir();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            Console.log("Could not create " + dir + ": " + e);
        }
        JFileChooser chooser = new JFileChooser(Files.isDirectory(dir) ? dir.toFile() : null);
        chooser.setDialogTitle(title);
        chooser.setAcceptAllFileFilterUsed(false);
        for (FileNameExtensionFilter filter : filters) {
            chooser.addChoosableFileFilter(filter);
        }
        chooser.setFileFilter(filters[0]);
        chooser.setSelectedFile(new java.io.File(chooser.getCurrentDirectory(), "Graph_"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"))
                + "." + extension));
        while (true) {
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
                return null;
            }
            Path file = chooser.getSelectedFile().toPath();
            // Typing a pattern such as *.png puts a filter of the chooser's own in place.
            String chosen = (chooser.getFileFilter() instanceof FileNameExtensionFilter filter)
                    ? filter.getExtensions()[0] : extension;
            String name = file.getFileName().toString();
            int dot = name.lastIndexOf('.');
            boolean known = false;
            for (FileNameExtensionFilter filter : filters) {
                for (String e : filter.getExtensions()) {
                    known |= dot >= 0 && name.substring(dot + 1).equalsIgnoreCase(e);
                }
            }
            if (!known) {
                file = file.resolveSibling(name + "." + chosen);
            }
            if (!Files.exists(file)) {
                return file;
            }
            int answer = JOptionPane.showConfirmDialog(this,
                    file.getFileName() + " already exists. Replace it?", title,
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer == JOptionPane.YES_OPTION) {
                return file;
            }
            chooser.setSelectedFile(file.toFile());
        }
    }

    private void showStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
        statusLabel.setToolTipText(null);
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Layout
    // ────────────────────────────────────────────────────────────────────────

    private JPanel createToolbar() {
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setBackground(CARD_BG);

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setBackground(CARD_BG);
        JLabel heading = new JLabel("Graph");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 18f));
        left.add(heading);
        statusLabel = new JLabel("");
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 12f));
        statusLabel.setForeground(STATUS_GREY);
        left.add(statusLabel);
        bar.add(left, BorderLayout.CENTER);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setBackground(CARD_BG);
        pauseButton = createStyledButton("Resume"); // sized for the longer text
        pauseButton.setText("Pause");
        pauseButton.addActionListener(e -> togglePause());
        right.add(pauseButton);
        JButton clearButton = createStyledButton("Clear");
        clearButton.addActionListener(e -> clear());
        right.add(clearButton);
        JButton resetButton = createStyledButton("Reset View");
        resetButton.addActionListener(e -> resetView());
        right.add(resetButton);
        JButton imageButton = createStyledButton("Save Image");
        imageButton.addActionListener(e -> saveImage());
        right.add(imageButton);
        JButton dataButton = createStyledButton("Save Data");
        dataButton.addActionListener(e -> saveData());
        right.add(dataButton);
        right.add(new com.imet.ui.MenuButton());
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private JPanel createGraphArea() {
        JPanel area = new JPanel(new BorderLayout(0, 2));
        area.setBackground(CARD_BG);
        area.add(chart.panel(), BorderLayout.CENTER);

        JPanel under = new JPanel(new BorderLayout());
        under.setBackground(CARD_BG);
        cursorLabel = new JLabel(" ");
        cursorLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        cursorLabel.setForeground(LABEL_TEXT);
        under.add(cursorLabel, BorderLayout.WEST);
        JLabel hint = new JLabel("Drag: zoom    Ctrl+drag: pan    Wheel: zoom");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        hint.setForeground(STATUS_GREY);
        under.add(hint, BorderLayout.EAST);
        area.add(under, BorderLayout.SOUTH);
        return area;
    }

    private JComponent createSidePanel() {
        JPanel side = new JPanel();
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBackground(CARD_BG);
        side.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 10));

        // ── Series ──
        side.add(sectionHeading("Series"));
        seriesHint = note("");
        side.add(seriesHint);
        seriesPanel = new JPanel();
        seriesPanel.setLayout(new BoxLayout(seriesPanel, BoxLayout.Y_AXIS));
        seriesPanel.setBackground(CARD_BG);
        seriesPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        side.add(seriesPanel);
        addSeriesButton = createStyledButton("Add Series");
        addSeriesButton.addActionListener(e -> {
            List<DataFeed> feeds = DataFeeds.all();
            if (!feeds.isEmpty()) {
                // The device of the last series, as the likeliest for the next.
                String device = series.isEmpty() ? feeds.get(0).name()
                        : series.get(series.size() - 1).deviceName;
                addSeries(DataFeeds.named(device) != null ? device : feeds.get(0).name(), null);
            }
        });
        side.add(leftAligned(addSeriesButton));

        // ── X axis ──
        side.add(sectionHeading("X Axis"));
        xCombo = new JComboBox<>();
        xCombo.addActionListener(e -> {
            if (!updating) {
                Object chosen = xCombo.getSelectedItem();
                xSeries = (chosen instanceof GraphSeries s) ? s : null;
                showXControls();
                viewChanged();
            }
        });
        side.add(labelled("Plot against", xCombo));
        windowCombo = new JComboBox<>(WINDOWS.keySet().toArray(new String[0]));
        windowCombo.setSelectedItem("Last 15 minutes");
        windowCombo.addActionListener(e -> {
            windowMs = WINDOWS.get((String) windowCombo.getSelectedItem());
            following = true;
            viewChanged();
        });
        zoomedLabel = new JLabel("zoomed");
        zoomedLabel.setFont(zoomedLabel.getFont().deriveFont(Font.ITALIC, 11f));
        zoomedLabel.setForeground(STATUS_GREY);
        zoomedLabel.setToolTipText("Time axis fixed by zoom. Reset View resumes following.");
        zoomedLabel.setVisible(false);
        JPanel windowRow = new JPanel(new BorderLayout(6, 0));
        windowRow.setBackground(CARD_BG);
        windowRow.add(windowCombo, BorderLayout.CENTER);
        windowRow.add(zoomedLabel, BorderLayout.EAST);
        side.add(labelled("Show", windowRow));
        utcBox = checkBox("Times in UTC");
        utcBox.addActionListener(e -> {
            chart.utc = utcBox.isSelected();
            viewChanged();
        });
        side.add(leftAligned(utcBox));

        // Shown only when plotting against a series.
        xScalePanel = new JPanel();
        xScalePanel.setLayout(new BoxLayout(xScalePanel, BoxLayout.Y_AXIS));
        xScalePanel.setBackground(CARD_BG);
        xScalePanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        xControls = new AxisControls(chart.xAxis, false);
        xScalePanel.add(xControls.panel);
        toleranceSpinner = new JSpinner(new SpinnerNumberModel(2.0, 0.1, 3600.0, 0.5));
        toleranceSpinner.setToolTipText(
                "Maximum time difference, in seconds, between paired points.");
        toleranceSpinner.addChangeListener(e -> {
            toleranceMs = ((Number) toleranceSpinner.getValue()).doubleValue() * 1000;
            dirty = true;
        });
        xScalePanel.add(labelled("Pair within (s)", toleranceSpinner));
        side.add(xScalePanel);

        // ── Y axes ──
        side.add(sectionHeading("Left Axis"));
        leftControls = new AxisControls(chart.leftAxis, true);
        side.add(leftControls.panel);
        side.add(sectionHeading("Right Axis"));
        rightControls = new AxisControls(chart.rightAxis, true);
        side.add(rightControls.panel);

        // ── Display ──
        side.add(sectionHeading("Display"));
        JCheckBox gridBox = checkBox("Grid lines");
        gridBox.setSelected(true);
        gridBox.addActionListener(e -> {
            chart.grid = gridBox.isSelected();
            dirty = true;
        });
        JCheckBox legendBox = checkBox("Legend");
        legendBox.setSelected(true);
        legendBox.addActionListener(e -> {
            chart.legend = legendBox.isSelected();
            dirty = true;
        });
        JPanel boxes = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        boxes.setBackground(CARD_BG);
        boxes.add(gridBox);
        boxes.add(Box.createHorizontalStrut(12));
        boxes.add(legendBox);
        side.add(leftAligned(boxes));
        JTextField titleField = new JTextField();
        onEdit(titleField, () -> {
            chart.title = titleField.getText().trim();
            dirty = true;
        });
        side.add(labelled("Title", titleField));
        JSpinner widthSpinner = new JSpinner(new SpinnerNumberModel(2.0, 0.5, 6.0, 0.5));
        widthSpinner.addChangeListener(e -> {
            chart.lineWidth = ((Number) widthSpinner.getValue()).floatValue();
            dirty = true;
        });
        side.add(labelled("Line width", widthSpinner));
        JComboBox<String> scaleCombo = new JComboBox<>(new String[] {
                "As shown", "2× as shown", "3× as shown", "4× as shown"});
        scaleCombo.setSelectedIndex(imageScale - 1);
        scaleCombo.setToolTipText("Saved image resolution relative to the screen.");
        scaleCombo.addActionListener(e -> imageScale = scaleCombo.getSelectedIndex() + 1);
        side.add(labelled("Saved image size", scaleCombo));

        // ── Memory ──
        side.add(sectionHeading("Memory"));
        capacitySpinner = new JSpinner(new SpinnerNumberModel(capacity, MIN_CAPACITY, MAX_CAPACITY, 50_000));
        capacitySpinner.setEditor(new JSpinner.NumberEditor(capacitySpinner, "#,##0"));
        capacitySpinner.addChangeListener(e -> updateMemoryNote());
        JButton applyButton = createStyledButton("Apply");
        applyButton.addActionListener(e -> {
            try {
                capacitySpinner.commitEdit();
            } catch (java.text.ParseException ex) {
                // the spinner keeps its last good value
            }
            setCapacity(((Number) capacitySpinner.getValue()).intValue());
        });
        JPanel capacityRow = new JPanel(new BorderLayout(6, 0));
        capacityRow.setBackground(CARD_BG);
        capacityRow.add(capacitySpinner, BorderLayout.CENTER);
        capacityRow.add(applyButton, BorderLayout.EAST);
        side.add(labelled("Points per series", capacityRow));
        memoryNote = note("");
        side.add(memoryNote);
        side.add(Box.createVerticalGlue());

        fillXCombo();

        // The panel is as wide as the space it is given; only its height scrolls.
        JPanel holder = new WidthTrackingPanel();
        holder.setBackground(CARD_BG);
        holder.add(side, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, new Color(0xE4E4E4)));
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setPreferredSize(new Dimension(330, 100));
        return scroll;
    }

    /** A panel that, in a scroll pane, takes the pane's width instead of scrolling sideways. */
    private static final class WidthTrackingPanel extends JPanel implements Scrollable {
        WidthTrackingPanel() {
            super(new BorderLayout());
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(16, visible.height - 16);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    /** Fills the "Plot against" menu: time, or any of the series. */
    private void fillXCombo() {
        if (xCombo == null) {
            return;
        }
        updating = true;
        try {
            xCombo.removeAllItems();
            xCombo.addItem(X_TIME);
            for (GraphSeries s : series) {
                xCombo.addItem(s);
            }
            xCombo.setSelectedItem(xSeries != null ? xSeries : X_TIME);
        } finally {
            updating = false;
        }
        showXControls();
        dirty = true;
    }

    private void showXControls() {
        xScalePanel.setVisible(xSeries != null);
        utcBox.setVisible(xSeries == null);
    }

    /** The limits, scale and title of one value axis. */
    private final class AxisControls {
        final AxisSettings settings;
        final JPanel panel = new JPanel();
        final JCheckBox autoBox = checkBox("Fit to data");
        final JTextField minField = new JTextField(7);
        final JTextField maxField = new JTextField(7);
        final JCheckBox logBox = checkBox("Logarithmic");
        final JCheckBox invertBox = checkBox("Inverted");
        final JTextField titleField = new JTextField();

        AxisControls(AxisSettings settings, boolean withTitle) {
            this.settings = settings;
            panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
            panel.setBackground(CARD_BG);
            panel.setAlignmentX(Component.LEFT_ALIGNMENT);

            autoBox.setSelected(true);
            autoBox.setToolTipText("Fit the axis limits to the data.");
            autoBox.addActionListener(e -> {
                settings.auto = autoBox.isSelected();
                viewChanged();
            });
            panel.add(leftAligned(autoBox));

            JPanel limits = new JPanel(new GridLayout(1, 2, 6, 0));
            limits.setBackground(CARD_BG);
            limits.add(minField);
            limits.add(maxField);
            panel.add(labelled("From / to", limits));
            onEdit(minField, this::limitsEdited);
            onEdit(maxField, this::limitsEdited);

            logBox.addActionListener(e -> {
                settings.log = logBox.isSelected();
                if (settings.log && settings.min <= 0) {
                    settings.auto = true; // limits at or below zero have no place on it
                }
                viewChanged();
            });
            invertBox.addActionListener(e -> {
                settings.inverted = invertBox.isSelected();
                viewChanged();
            });
            JPanel boxes = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            boxes.setBackground(CARD_BG);
            boxes.add(logBox);
            boxes.add(Box.createHorizontalStrut(12));
            boxes.add(invertBox);
            panel.add(leftAligned(boxes));

            titleField.setToolTipText("Leave empty for an automatic title.");
            onEdit(titleField, () -> {
                settings.title = titleField.getText().trim();
                dirty = true;
            });
            panel.add(labelled("Title", titleField));
            if (!withTitle) {
                panel.getComponent(panel.getComponentCount() - 1).setVisible(false);
            }
        }

        /** The limits as last put in the fields, to tell typing from focus passing through. */
        private String shownMin = "";
        private String shownMax = "";

        /** Takes limits the user typed, if they make an axis. */
        private void limitsEdited() {
            if (minField.getText().trim().equals(shownMin)
                    && maxField.getText().trim().equals(shownMax)) {
                // Focus passed through; nothing typed. The limits may have
                // moved with the data meanwhile.
                show(settings);
                return;
            }
            double min;
            double max;
            try {
                min = Double.parseDouble(minField.getText().trim());
                max = Double.parseDouble(maxField.getText().trim());
            } catch (NumberFormatException e) {
                showStatus("Axis limits must be numeric.", ERROR_RED);
                show(settings);
                return;
            }
            if (!(max > min) || !Double.isFinite(min) || !Double.isFinite(max)) {
                showStatus("The lower limit must be less than the upper limit.", ERROR_RED);
                show(settings);
                return;
            }
            if (settings.log && min <= 0) {
                showStatus("A logarithmic axis requires limits above zero.", ERROR_RED);
                show(settings);
                return;
            }
            showStatus("", STATUS_GREY);
            settings.auto = false;
            settings.min = min;
            settings.max = max;
            viewChanged();
        }

        /** Shows the settings; a field being typed in is left alone. */
        void show(AxisSettings s) {
            autoBox.setSelected(s.auto);
            logBox.setSelected(s.log);
            invertBox.setSelected(s.inverted);
            if (!minField.isFocusOwner() && !maxField.isFocusOwner()) {
                shownMin = number(s.min);
                shownMax = number(s.max);
                setText(minField, shownMin);
                setText(maxField, shownMax);
            }
        }
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Helpers
    // ────────────────────────────────────────────────────────────────────────

    private static void setText(JTextField field, String text) {
        if (!text.equals(field.getText())) {
            field.setText(text);
            field.setCaretPosition(0);
        }
    }

    /** 60 as "60", 0.05 as "0.05": a limit as a person would type it. */
    private static String number(double value) {
        if (!Double.isFinite(value)) {
            return "";
        }
        if (value == 0) {
            return "0";
        }
        BigDecimal rounded = new BigDecimal(value).round(new MathContext(10)).stripTrailingZeros();
        double magnitude = Math.abs(value);
        return (magnitude >= 1e9 || magnitude < 1e-6) ? rounded.toString() : rounded.toPlainString();
    }

    /** Runs {@code action} when the user finishes with a text field: Enter, or leaving it. */
    private static void onEdit(JTextField field, Runnable action) {
        field.addActionListener(e -> action.run());
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                action.run();
            }
        });
    }

    private static JLabel sectionHeading(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 13f));
        label.setBorder(BorderFactory.createEmptyBorder(12, 0, 6, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private static JLabel note(String html) {
        JLabel label = new JLabel(html);
        label.setFont(label.getFont().deriveFont(Font.PLAIN, 11f));
        label.setForeground(LABEL_TEXT);
        label.setBorder(BorderFactory.createEmptyBorder(2, 0, 6, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private static JCheckBox checkBox(String text) {
        JCheckBox box = new JCheckBox(text);
        box.setBackground(CARD_BG);
        box.setFont(box.getFont().deriveFont(Font.PLAIN, 12f));
        box.setFocusPainted(false);
        return box;
    }

    /** A control with its name to the left of it. */
    private static JPanel labelled(String text, JComponent control) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setBackground(CARD_BG);
        row.setBorder(BorderFactory.createEmptyBorder(0, 0, 5, 0));
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.PLAIN, 12f));
        label.setForeground(LABEL_TEXT);
        label.setPreferredSize(new Dimension(104, label.getPreferredSize().height));
        row.add(label, BorderLayout.WEST);
        row.add(control, BorderLayout.CENTER);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height + 6));
        return row;
    }

    private static JPanel leftAligned(JComponent component) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        row.setBackground(CARD_BG);
        row.setBorder(BorderFactory.createEmptyBorder(0, 0, 5, 0));
        row.add(component);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    /** A rounded button in the app's blue, as on the device screens. */
    private static JButton createStyledButton(String text) {
        JButton button = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                Color base = getBackground();
                Color bg;
                if (!isEnabled()) {
                    bg = new Color(180, 180, 180);
                } else if (getModel().isPressed()) {
                    bg = base.darker();
                } else if (getModel().isRollover()) {
                    bg = base.brighter();
                } else {
                    bg = base;
                }
                g2.setColor(bg);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 20, 20);
                g2.setColor(Color.WHITE);
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                int textX = (getWidth() - fm.stringWidth(getText())) / 2;
                int textY = (getHeight() + fm.getAscent() - fm.getDescent()) / 2;
                g2.drawString(getText(), textX, textY);
                g2.dispose();
            }
        };
        button.setBackground(BUTTON_COLOR);
        button.setFont(button.getFont().deriveFont(Font.PLAIN, 12f));
        button.setPreferredSize(new Dimension(
                button.getFontMetrics(button.getFont()).stringWidth(text) + 32, 30));
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setOpaque(false);
        return button;
    }
}
