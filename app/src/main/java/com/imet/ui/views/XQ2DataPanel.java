package com.imet.ui.views;

import com.imet.AppPaths;
import com.imet.Console;
import com.imet.error.ErrorHandler;
import com.imet.device.ThermistorCalibration;
import com.imet.device.XQ2Connection;
import com.imet.device.XQ2MemoryDownload;
import com.imet.device.XQ2Packet;
import com.imet.device.XQ2Settings;
import com.imet.graph.DataFeed;
import com.imet.graph.DataFeeds;
import com.imet.ui.NumberInput;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The XQ2's screen (SoW section 4.4). Configuration and data fit on one
 * screen, so there is one (#42); the breadcrumb for the XQ2 is Hardware >
 * Data (#13).
 * <ul>
 *   <li>Configuration: the settings read from the device (#43), to be
 *       written back with Configure XQ2 (#44–#52)</li>
 *   <li>Data: the latest data point, live (#53), and the serial number
 *       (#56)</li>
 *   <li>Memory: how full it is (#55), and Get From Memory (#54)</li>
 * </ul>
 *
 * <p>Nothing in the Configuration section reaches the XQ2 until
 * Configure XQ2 is clicked (#44).  Restart XQ2 and Get From Memory act at
 * once.  Erase Memory is not in the SoW and is shown only while
 * manufacturing features are enabled.
 *
 * <p>What the XQ2 accepts and how it answers is in
 * {@code docs/xq2-device-notes.md}; it differs from the manual.
 */
public class XQ2DataPanel extends JPanel {

    private static final Color BACKGROUND   = new Color(228, 230, 235);
    private static final Color CARD_BG      = Color.WHITE;
    private static final Color BUTTON_COLOR = new Color(122, 162, 214);
    private static final Color BUTTON_TEXT  = Color.WHITE;
    private static final Color LABEL_TEXT   = new Color(0x666666);
    private static final Color ERROR_RED    = new Color(255, 25, 25);
    private static final Color STATUS_GREY  = new Color(0x999999);

    /* Logging modes as worded in SoW #46, in the order of /FMO's 0, 1, 2. */
    private static final String[] LOGGING_MODES = {"Disabled", "GPS Only", "Always"};

    /** How often the memory figures are asked for; #55 wants a minute at most. */
    private static final int MEMORY_REFRESH_MS = 30_000;

    /* Live data fields (#53), in the order and units of #54's header. */
    private static final String[][] DATA_LABELS = {
            {"Pressure", "mB"}, {"Air Temp", "C"}, {"Rel Hum", "%"}, {"Hum Temp", "C"},
            {"Latitude", "deg"}, {"Longitude", "deg"}, {"Altitude ASL", "m"},
            {"Satellites", ""},
    };

    // ── Configuration controls ───────────────────────────────────────────────

    /** /SRN: an unsigned 32-bit integer (#48). */
    private JTextField serialField;

    /** /DRR: whole seconds between data points (#51). */
    private JSpinner intervalSpinner;

    /** /FMO (#46). */
    private JComboBox<String> loggingCombo;

    /** /CHB (#52), in percent of humidity; the XQ2 counts it in tenths. */
    private JSpinner humidityOffsetSpinner;

    /** /ST0 to /ST3 (#49). Text, so that every digit typed or loaded is kept. */
    private final JTextField[] coefficientFields = new JTextField[4];

    /** /STA and /STP (#45). */
    private JToggleButton streamToggle;

    // ── Displays ─────────────────────────────────────────────────────────────

    /** The serial number as read from the device (#56). */
    private JTextField serialDisplay;

    private final JTextField[] dataFields = new JTextField[DATA_LABELS.length];

    private JTextField memoryUsageField;
    private JTextField packetCountField;

    /** Next to the heading: what the screen is showing, or what went wrong. */
    private JLabel statusLabel;

    // ── Connection ───────────────────────────────────────────────────────────

    /** The XQ2 connection; null when disconnected. */
    private XQ2Connection connection;

    /** Bytes of the line being received; complete lines are data points. */
    private final StringBuilder lineBuffer = new StringBuilder();

    /**
     * Shows what the XQ2 sends, as text, read-only: its data lines and
     * its replies to commands. The memory's packets are left out while
     * Get From Memory runs: they are binary. Not in the SoW.
     */
    private TerminalPane terminal;

    /** The terminal and its heading, shown with manufacturing features on. */
    private JPanel terminalSection;

    /** The terminal's height: about ten lines. */
    private static final int TERMINAL_HEIGHT = 180;

    /** The live data, for the Graph tab; null while no XQ2 is connected. */
    private DataFeed feed;

    /** What the XQ2 was called when {@link #feed} was made. */
    private String feedDevice;

    /** The live data's values, in the order {@link #show} lists them, in #54's units. */
    private static final List<DataFeed.Channel> FEED_CHANNELS = List.of(
            new DataFeed.Channel("pressure", "Pressure", "mB"),
            new DataFeed.Channel("temperature", "Air Temp", "\u00B0C"),
            new DataFeed.Channel("humidity", "Rel Hum", "%"),
            new DataFeed.Channel("humidityTemperature", "Hum Temp", "\u00B0C"),
            new DataFeed.Channel("latitude", "Latitude", "\u00B0"),
            new DataFeed.Channel("longitude", "Longitude", "\u00B0"),
            new DataFeed.Channel("altitude", "Altitude ASL", "m"),
            new DataFeed.Channel("satellites", "Satellites", ""));

    /** Offers the Graph tab this XQ2's live data, or withdraws it once disconnected. */
    private void updateFeed() {
        XQ2Connection conn = connection;
        String device = null;
        if (conn != null) {
            String serial = serialDisplay.getText().trim();
            device = "XQ2 " + (!serial.isEmpty() ? serial
                    : conn.getPortName() != null ? conn.getPortName() : "");
        }
        if (feed != null && device != null && device.equals(feedDevice)) {
            return; // as it was
        }
        if (feed != null) {
            DataFeeds.remove(feed);
            feed = null;
        }
        feedDevice = device;
        if (device != null) {
            feed = new DataFeed(DataFeeds.freeName(device), FEED_CHANNELS);
            DataFeeds.add(feed);
        }
    }

    /** When the last data line arrived, in {@link System#nanoTime} terms; 0 if none. */
    private long lastDataNs;

    /**
     * Since when a data line has been waited for with none arriving:
     * connecting, or the last thing that could have started or stopped
     * the stream.
     */
    private long watchStartNs;

    /**
     * Called on the reader thread with everything received.  While the
     * memory is being read out the bytes are its packets; otherwise they
     * go to the EDT as data lines.
     */
    private final Consumer<byte[]> receiver = data -> {
        XQ2MemoryDownload current = this.download;
        if (current != null) {
            try {
                current.receive(data);
            } catch (IOException e) {
                Console.log("Saving the XQ2's memory failed: " + e);
                current.stopSaving();
                SwingUtilities.invokeLater(() -> showStatus("Could not write "
                        + current.file().getFileName() + ": " + e.getMessage(), ERROR_RED));
            }
            return;
        }
        SwingUtilities.invokeLater(() -> received(data));
    };

    private final Timer memoryTimer = new Timer(MEMORY_REFRESH_MS, e -> refreshMemory());

    /** For Load Coefficients From File; kept so it reopens where it was. */
    private JFileChooser calibrationChooser;

    // ── Actions ──────────────────────────────────────────────────────────────

    private JButton configureButton;
    private JButton restartButton;
    private JButton getFromMemoryButton;
    private JButton eraseButton;
    private JProgressBar memoryProgress;

    /**
     * True while something is being done with the XQ2 that nothing else
     * may interrupt: configuring, restarting, reading or erasing the
     * memory.
     */
    private boolean busy;

    /** What {@link #busy} is for, if it should not be cut short; see {@link #activity}. */
    private String activity;

    /**
     * The memory being read out (#54); null when none is.  Fed on the
     * reader thread.
     */
    private volatile XQ2MemoryDownload download;

    /** Whether the stream was on before the memory read stopped it. */
    private boolean streamWasOn;

    /** Whether the memory read has been cancelled. */
    private boolean downloadCancelled;

    private final Timer downloadTimer = new Timer(250, e -> onDownloadTick());

    public XQ2DataPanel() {
        setLayout(new BorderLayout());
        setBackground(BACKGROUND);
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0xD0D0D0)),
                BorderFactory.createEmptyBorder(16, 20, 16, 20)));

        JPanel headingRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        headingRow.setBackground(CARD_BG);
        headingRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel heading = new JLabel("Data");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 18f));
        headingRow.add(heading);
        statusLabel = new JLabel("");
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 12f));
        headingRow.add(statusLabel);
        card.add(headingRow);
        card.add(Box.createVerticalStrut(14));

        card.add(createSectionLabel("Configuration"));
        card.add(createSettingsRow());
        card.add(Box.createVerticalStrut(8));
        card.add(createCoefficientsRow());
        card.add(Box.createVerticalStrut(10));
        card.add(createConfigurationButtons());
        card.add(Box.createVerticalStrut(18));

        card.add(createSectionLabel("Data"));
        card.add(createDataRow());
        card.add(Box.createVerticalStrut(18));

        card.add(createSectionLabel("Memory"));
        card.add(createMemoryRow());

        // Not in the SoW: everything the XQ2 sends, as on the X4's Data
        // screen. A manufacturing feature, so hidden until those are on.
        terminal = new TerminalPane();
        terminal.setAlignmentX(Component.LEFT_ALIGNMENT);
        terminal.setPreferredSize(new Dimension(100, TERMINAL_HEIGHT));
        terminal.setMaximumSize(new Dimension(Integer.MAX_VALUE, TERMINAL_HEIGHT));
        terminalSection = new JPanel();
        terminalSection.setLayout(new BoxLayout(terminalSection, BoxLayout.Y_AXIS));
        terminalSection.setBackground(CARD_BG);
        terminalSection.setAlignmentX(Component.LEFT_ALIGNMENT);
        terminalSection.add(Box.createVerticalStrut(18));
        terminalSection.add(createSectionLabel("Terminal"));
        terminalSection.add(terminal);
        terminalSection.setVisible(false);
        card.add(terminalSection);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setBackground(BACKGROUND);
        wrapper.add(card, BorderLayout.NORTH);
        add(wrapper, BorderLayout.CENTER);

        setConnection(null);
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Connection
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Called by the parent when the XQ2 connection is established or
     * dropped.  On connect the configuration is filled in from the
     * settings read at that moment (#43), and the data and memory
     * displays start.
     *
     * @param conn the active connection, or {@code null} once it closes
     */
    public void setConnection(XQ2Connection conn) {
        if (connection != null) {
            connection.removeReceiveListener(receiver);
        }
        boolean downloading = download != null;
        connection = conn;
        if (downloading) {
            finishDownload(); // nothing more will arrive
        }
        lineBuffer.setLength(0);
        watchStream();
        memoryTimer.stop();
        busy = false;
        activity = null;
        updateButtons();
        // Nothing of the last device's stays to be written to the next.
        clearErrorMarks();
        clearConfiguration();

        if (conn == null) {
            serialDisplay.setText("");
            for (JTextField field : dataFields) {
                field.setText("");
            }
            memoryUsageField.setText("");
            packetCountField.setText("");
            if (!downloading) {
                showStatus("Not connected", STATUS_GREY);
            }
            updateFeed();
            return;
        }

        conn.addReceiveListener(receiver);
        XQ2Settings settings = conn.getSettings();
        if (settings != null) {
            applySettings(settings);
        }
        updateFeed();
        refreshMemory();
        memoryTimer.start();
    }

    /** Empties the Configuration section. */
    private void clearConfiguration() {
        serialField.setText("");
        intervalSpinner.setValue(1);
        loggingCombo.setSelectedIndex(0);
        humidityOffsetSpinner.setValue(0.0);
        for (JTextField field : coefficientFields) {
            field.setText("");
        }
        streamToggle.setSelected(false);
    }

    /**
     * Shows the settings read from the XQ2.  One that could not be read
     * is left as it is, and the status says so.
     */
    private void applySettings(XQ2Settings settings) {
        if (settings.serialNumber() != null) {
            String serial = plainInteger(settings.serialNumber());
            serialField.setText(serial);
            serialDisplay.setText(serial);
            updateFeed(); // it is named by its serial number
        }
        if (settings.dataRate() != null) {
            try {
                intervalSpinner.setValue(Integer.parseInt(settings.dataRate().trim()));
            } catch (NumberFormatException ignored) {
                // left as it is
            }
        }
        if (settings.loggingMode() != null && settings.loggingMode().matches("[012]")) {
            loggingCombo.setSelectedIndex(Integer.parseInt(settings.loggingMode()));
        }
        if (settings.humidityOffset() != null) {
            try {
                // The XQ2 counts in tenths of a percent: +005 is 0.5 %.
                humidityOffsetSpinner.setValue(
                        Integer.parseInt(settings.humidityOffset().trim()
                                .replaceFirst("^\\+", "")) / 10.0);
            } catch (NumberFormatException ignored) {
                // left as it is
            }
        }
        for (int i = 0; i < coefficientFields.length; i++) {
            String coefficient = settings.coefficients().get(i);
            if (coefficient != null) {
                coefficientFields[i].setText(coefficient);
                coefficientFields[i].setCaretPosition(0);
            }
        }
        if (settings.isComplete()) {
            showStatus("Synced", STATUS_GREY);
        } else {
            showStatus("Could not read: " + String.join(", ", settings.missing()), ERROR_RED);
        }
    }

    /** "00067909" as "67909"; anything that isn't digits is returned as it is. */
    private static String plainInteger(String padded) {
        String digits = padded.trim();
        return digits.matches("\\d+") ? digits.replaceFirst("^0+(?=\\d)", "") : digits;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Live data (#53)
    // ────────────────────────────────────────────────────────────────────────

    /** Takes bytes as they arrive, and shows each complete data line. On the EDT. */
    private void received(byte[] data) {
        if (connection == null) {
            return; // bytes that were on their way when it disconnected
        }
        // Whether or not it is on show, so that it has a history when it is.
        terminal.append(data);
        for (byte b : data) {
            if (b == '\n') {
                XQ2Packet packet = XQ2Packet.parseLine(lineBuffer.toString());
                lineBuffer.setLength(0);
                if (packet != null) {
                    show(packet);
                }
            } else if (lineBuffer.length() < 200) {
                lineBuffer.append((char) (b & 0xFF));
            }
        }
    }

    private void show(XQ2Packet packet) {
        String[] values = {
                packet.pressureText(), packet.temperatureText(), packet.humidityText(),
                packet.humidityTemperatureText(), packet.latitudeText(),
                packet.longitudeText(), packet.altitudeText(),
                String.valueOf(packet.satellites()),
        };
        for (int i = 0; i < dataFields.length; i++) {
            if (!values[i].equals(dataFields[i].getText())) {
                dataFields[i].setText(values[i]);
                dataFields[i].setCaretPosition(0);
            }
        }
        // The same values, as numbers, for the Graph tab.
        if (feed != null) {
            double[] numbers = new double[values.length];
            for (int i = 0; i < numbers.length; i++) {
                numbers[i] = DataFeed.number(values[i]);
            }
            feed.publish(System.currentTimeMillis(), numbers);
        }
        // The XQ2 can't be asked whether it is streaming; a data line
        // arriving is how the screen knows it is.
        if (lastDataNs == 0) {
            streamToggle.setSelected(true);
        }
        lastDataNs = System.nanoTime();
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Memory (#55)
    // ────────────────────────────────────────────────────────────────────────

    /** Asks the XQ2 how full its memory is, off the EDT, and shows the answer. */
    private void refreshMemory() {
        XQ2Connection conn = connection;
        if (conn == null || busy) {
            return; // a question now would land in the middle of something
        }
        new SwingWorker<XQ2Connection.Memory, Void>() {
            @Override
            protected XQ2Connection.Memory doInBackground() {
                return conn.readMemory();
            }

            @Override
            protected void done() {
                if (connection != conn) {
                    return; // disconnected meanwhile
                }
                try {
                    XQ2Connection.Memory memory = get();
                    if (memory.usage() != null) {
                        memoryUsageField.setText(percent(memory.usage()));
                    }
                    if (memory.packets() != null) {
                        packetCountField.setText(plainInteger(memory.packets()));
                    }
                } catch (Exception e) {
                    showStatus("Could not read the memory usage: " + ErrorHandler.reason(e), ERROR_RED);
                }
            }
        }.execute();
    }

    /**
     * /MEM?'s answer as a percentage.  The XQ2 gives tenths of a percent
     * (0999 when full, 0001 from 70 packets), not the whole percent the
     * manual says.
     */
    static String percent(String usage) {
        String digits = usage.trim();
        if (!digits.matches("\\d+")) {
            return digits;
        }
        int tenths = Integer.parseInt(digits);
        return tenths / 10 + "." + tenths % 10;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Load Coefficients From File (#50)
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Fills in the serial number and the four coefficients from one of
     * InterMet's calibration files: the XQ2's serial number is its
     * thermistor's.  Nothing reaches the XQ2 until Configure XQ2.
     */
    private void onLoadCoefficients() {
        if (calibrationChooser == null) {
            calibrationChooser = new JFileChooser();
            calibrationChooser.setDialogTitle("Load Coefficients From File");
            calibrationChooser.setFileFilter(
                    new javax.swing.filechooser.FileNameExtensionFilter(
                            "Calibration files (*.tcal, *.txt)", "tcal", "txt"));
        }
        if (calibrationChooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path file = calibrationChooser.getSelectedFile().toPath();
        String name = file.getFileName().toString();

        ThermistorCalibration calibration;
        try {
            calibration = ThermistorCalibration.load(file);
        } catch (ThermistorCalibration.FormatException e) {
            showStatus(name + " was not loaded. " + e.getMessage(), ERROR_RED);
            return;
        } catch (IOException e) {
            showStatus("Could not read " + name + ": " + e.getMessage(), ERROR_RED);
            return;
        }

        serialField.setText(calibration.serialNumber());
        for (int i = 0; i < coefficientFields.length; i++) {
            coefficientFields[i].setText(calibration.coefficients().get(i));
            coefficientFields[i].setCaretPosition(0);
        }
        showStatus("Loaded " + name + ". Click Configure XQ2 to apply.", STATUS_GREY);
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Configure XQ2 (#44) and Restart XQ2 (#47)
    // ────────────────────────────────────────────────────────────────────────

    /** Data lines are about to stop for a while: graphs break their lines here. */
    private void breakGraphs() {
        if (feed != null) {
            feed.gap();
        }
    }

    /** Starts waiting afresh for a data line to say the stream is on. */
    private void watchStream() {
        lastDataNs = 0;
        watchStartNs = System.nanoTime();
    }

    /**
     * Whether the XQ2 is streaming, which it can't be asked: true while
     * data lines arrive, false once none has for longer than they are
     * apart, and null until then, when it is too soon to tell.
     */
    private Boolean streaming() {
        long intervalMs = ((Number) intervalSpinner.getValue()).longValue() * 1000;
        XQ2Settings held = (connection != null) ? connection.getSettings() : null;
        if (held != null && held.dataRate() != null) {
            try {
                intervalMs = Long.parseLong(held.dataRate().trim()) * 1000;
            } catch (NumberFormatException ignored) {
                // use the screen's
            }
        }
        long windowMs = intervalMs + 2500;
        long now = System.nanoTime();
        if (lastDataNs != 0 && (now - lastDataNs) / 1_000_000 < windowMs) {
            return true;
        }
        return (now - watchStartNs) / 1_000_000 < windowMs ? null : false;
    }

    /**
     * Writes the Configuration section to the XQ2: the settings that
     * differ from what it holds, then /SAV, then the data stream if the
     * switch disagrees with what the XQ2 is doing.  The settings are read
     * back, and any the XQ2 doesn't hold as asked are named in red.
     */
    private void onConfigure() {
        XQ2Connection conn = connection;
        if (conn == null || busy) {
            return;
        }
        clearErrorMarks();
        List<String> errors = new ArrayList<>();
        XQ2Settings wanted = readForm(errors);
        if (!errors.isEmpty()) {
            showStatus(errors.get(0), ERROR_RED);
            return;
        }
        boolean streamWanted = streamToggle.isSelected();
        Boolean streamNow = streaming();
        boolean sendStream = streamNow == null || streamNow != streamWanted;

        setBusy(true);
        activity = "Settings are being written to the XQ2.";
        showStatus("Configuring\u2026", BUTTON_COLOR);
        new SwingWorker<List<String>, Void>() {
            @Override
            protected List<String> doInBackground() {
                List<String> refused = conn.configure(wanted);
                if (sendStream) {
                    conn.setDataStream(streamWanted);
                }
                return refused;
            }

            @Override
            protected void done() {
                if (connection != conn) {
                    return; // disconnected meanwhile
                }
                setBusy(false);
                List<String> refused;
                try {
                    refused = get();
                } catch (Exception e) {
                    showStatus("Configuring failed: " + ErrorHandler.reason(e), ERROR_RED);
                    return;
                }
                if (sendStream) {
                    watchStream();
                    if (!streamWanted) {
                        breakGraphs();
                    }
                }
                XQ2Settings held = conn.getSettings();
                if (refused.isEmpty()) {
                    applySettings(held);
                    streamToggle.setSelected(streamWanted);
                    if (conn.isSaveOwed()) {
                        showStatus("Not saved: the XQ2 did not confirm the save. Settings"
                                + " are lost at restart. Click Configure XQ2 to retry.", ERROR_RED);
                    }
                } else if (held != null && !held.isComplete()) {
                    showStatus("Could not read: " + String.join(", ", held.missing())
                            + ". Nothing was sent. Click Configure XQ2 to retry.", ERROR_RED);
                } else {
                    // What was entered stays, to be corrected or sent again;
                    // the serial number shown as data is the device's.
                    if (held != null && held.serialNumber() != null) {
                        serialDisplay.setText(plainInteger(held.serialNumber()));
                        updateFeed();
                    }
                    showStatus("The XQ2 did not accept: " + String.join(", ", refused)
                            + ". Click Configure XQ2 to retry.", ERROR_RED);
                }
                refreshMemory();
            }
        }.execute();
    }

    /**
     * Reads and checks the Configuration section.  A field the XQ2 can't
     * take is outlined and described in {@code errors}.  The checks
     * matter: the XQ2 stores some bad values as zero instead of refusing
     * them.
     */
    private XQ2Settings readForm(List<String> errors) {
        // 1 to 99999999: the XQ2 refuses zero and more than 8 digits (#48)
        String serial = serialField.getText().trim();
        if (!serial.matches("\\d{1,8}") || Long.parseLong(serial) == 0) {
            markError(serialField, errors, "Serial Number must be a whole number from 1 to 99999999.");
        }
        int interval = 1;
        double offset = 0;
        try {
            intervalSpinner.commitEdit();
            interval = ((Number) intervalSpinner.getValue()).intValue();
        } catch (java.text.ParseException e) {
            markError(intervalSpinner, errors, INTERVAL_RULE);
        }
        try {
            humidityOffsetSpinner.commitEdit();
            offset = ((Number) humidityOffsetSpinner.getValue()).doubleValue();
        } catch (java.text.ParseException e) {
            markError(humidityOffsetSpinner, errors, OFFSET_RULE);
        }
        List<String> coefficients = new ArrayList<>();
        for (int i = 0; i < coefficientFields.length; i++) {
            String text = coefficientFields[i].getText().trim();
            boolean number;
            try {
                new java.math.BigDecimal(text);
                number = true;
            } catch (NumberFormatException e) {
                number = false;
            }
            if (!number) {
                markError(coefficientFields[i], errors,
                        XQ2Settings.coefficientName(i) + " must be a number.");
            }
            coefficients.add(text);
        }
        return new XQ2Settings(serial, String.valueOf(interval),
                String.valueOf(loggingCombo.getSelectedIndex()),
                String.valueOf(Math.round(offset * 10)), coefficients, List.of());
    }

    /** Fields currently outlined in red. */
    private final List<JComponent> errorMarks = new ArrayList<>();

    private void markError(JComponent field, List<String> errors, String message) {
        field.putClientProperty("JComponent.outline", ERROR_RED);
        errorMarks.add(field);
        errors.add(message);
    }

    private void clearErrorMarks() {
        for (JComponent field : errorMarks) {
            field.putClientProperty("JComponent.outline", null);
        }
        errorMarks.clear();
    }

    /**
     * Restarts the XQ2 and reads its settings again.  Configure XQ2 saves
     * what it writes, so a restart loses nothing; it does turn the data
     * stream back on, which the XQ2 does at every start.
     */
    private void onRestart() {
        XQ2Connection conn = connection;
        if (conn == null || busy) {
            return;
        }
        setBusy(true);
        showStatus("Restarting\u2026", BUTTON_COLOR);
        new SwingWorker<XQ2Settings, Void>() {
            @Override
            protected XQ2Settings doInBackground() {
                return conn.restart();
            }

            @Override
            protected void done() {
                if (connection != conn) {
                    return;
                }
                setBusy(false);
                try {
                    clearErrorMarks();
                    applySettings(get());
                    streamToggle.setSelected(true);
                    watchStream();
                } catch (Exception e) {
                    showStatus("Restarting failed: " + ErrorHandler.reason(e), ERROR_RED);
                }
                refreshMemory();
            }
        }.execute();
    }

    private void setBusy(boolean nowBusy) {
        busy = nowBusy;
        if (!nowBusy) {
            activity = null;
        }
        updateButtons();
    }

    /**
     * @return what is being done with the XQ2 that should not be cut
     *         short, as a sentence; {@code null} if nothing is
     */
    public String activity() {
        return activity;
    }

    /** Enables the buttons for what is going on. */
    private void updateButtons() {
        boolean free = connection != null && !busy;
        configureButton.setEnabled(free);
        restartButton.setEnabled(free);
        eraseButton.setEnabled(free);
        // While the memory is being read the button cancels it.
        getFromMemoryButton.setEnabled(free || (download != null && !downloadCancelled));
        getFromMemoryButton.setText(download != null ? "Cancel" : "Get From Memory");
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Get From Memory (#54) and Erase Memory
    // ────────────────────────────────────────────────────────────────────────

    private static final DateTimeFormatter FILE_NAME_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    /**
     * Get From Memory: asks the XQ2 how many packets it holds, asks where
     * to save them, stops the data stream (its lines would otherwise run
     * on from the last packet), has the XQ2 send its memory, and saves it
     * as CSV while it arrives.  While that runs the button reads Cancel.
     */
    private void onGetFromMemory() {
        if (download != null) {
            // The XQ2 can't be told to stop; stop saving and wait it out.
            downloadCancelled = true;
            download.stopSaving();
            activity = "The XQ2 is sending its memory, with the data stream stopped.";
            updateButtons();
            showStatus("Canceled. Waiting for the XQ2 to finish sending\u2026", STATUS_GREY);
            return;
        }
        XQ2Connection conn = connection;
        if (conn == null || busy) {
            return;
        }
        setBusy(true);
        showStatus("Checking the memory\u2026", BUTTON_COLOR);
        new SwingWorker<XQ2Connection.Memory, Void>() {
            @Override
            protected XQ2Connection.Memory doInBackground() {
                return conn.readMemory();
            }

            @Override
            protected void done() {
                if (connection != conn) {
                    return;
                }
                long packets = -1;
                try {
                    packets = Long.parseLong(get().packets().trim());
                } catch (Exception e) {
                    // reported below
                }
                if (packets < 0) {
                    setBusy(false);
                    showStatus("The XQ2 did not report its packet count.", ERROR_RED);
                } else if (packets == 0) {
                    setBusy(false);
                    showStatus("The memory is empty.", STATUS_GREY);
                } else {
                    Path file = chooseMemoryFile();
                    if (file == null || connection != conn) {
                        setBusy(false);
                        showStatus("", STATUS_GREY);
                    } else {
                        startDownload(conn, file, packets);
                    }
                }
            }
        }.execute();
    }

    /**
     * Asks where to save the memory: a .csv file, by default in the Data
     * folder under the install directory, as the X4's logs are.
     *
     * @return the file, or {@code null} if the user cancelled
     */
    private Path chooseMemoryFile() {
        Path dir = AppPaths.dataDir();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            Console.log("Could not create " + dir + ": " + e);
        }
        JFileChooser chooser = new JFileChooser(Files.isDirectory(dir) ? dir.toFile() : null);
        chooser.setDialogTitle("Get From Memory");
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter(
                "CSV files (*.csv)", "csv"));
        chooser.setSelectedFile(new java.io.File(chooser.getCurrentDirectory(),
                "XQ2_" + serialDisplay.getText() + "_memory_"
                        + LocalDateTime.now().format(FILE_NAME_TIME) + ".csv"));
        while (true) {
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
                return null;
            }
            Path file = chooser.getSelectedFile().toPath();
            if (!file.getFileName().toString().contains(".")) {
                file = file.resolveSibling(file.getFileName() + ".csv");
            }
            if (!Files.exists(file)) {
                return file;
            }
            int answer = JOptionPane.showConfirmDialog(this,
                    file.getFileName() + " already exists. Replace it?",
                    "Get From Memory", JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE);
            if (answer == JOptionPane.YES_OPTION) {
                return file;
            }
            chooser.setSelectedFile(file.toFile());
        }
    }

    /** Stops the stream, then has the XQ2 send its memory into {@code file}. */
    private void startDownload(XQ2Connection conn, Path file, long packets) {
        // Put back afterwards unless it is known to be off.
        streamWasOn = !Boolean.FALSE.equals(streaming());
        downloadCancelled = false;
        activity = "Memory data is being saved, with the data stream stopped.";
        breakGraphs();
        // At 144 packets a second; a full memory takes about eight minutes.
        long seconds = packets / 144 + 1;
        showStatus("Getting " + packets + " packets into " + file.getFileName()
                + (seconds > 20 ? " (about " + (seconds + 59) / 60 + " min)" : ""), STATUS_GREY);
        memoryProgress.setValue(0);
        memoryProgress.setString("0%");
        memoryProgress.setVisible(true);

        new SwingWorker<XQ2MemoryDownload, Void>() {
            @Override
            protected XQ2MemoryDownload doInBackground() throws Exception {
                // First, so that a file that can't be made leaves the XQ2 alone.
                XQ2MemoryDownload created = new XQ2MemoryDownload(file, packets);
                // Always: a data line in among the packets would spoil them
                // all, and it may be too soon to know whether any are coming.
                conn.setDataStream(false);
                Thread.sleep(300); // let a data line already on its way pass
                // In place before the XQ2 is asked, so that nothing is missed.
                download = created;
                conn.startMemoryData();
                return created;
            }

            @Override
            protected void done() {
                try {
                    get();
                } catch (Exception e) {
                    Console.log("Could not start reading the memory: " + e);
                    memoryProgress.setVisible(false);
                    setBusy(false);
                    showStatus("Could not create " + file.getFileName() + ": "
                            + ErrorHandler.reason(e), ERROR_RED);
                    return;
                }
                updateButtons();
                downloadTimer.start();
            }
        }.execute();
    }

    /** Shows how far the memory read has got, and ends it when the XQ2 stops. */
    private void onDownloadTick() {
        XQ2MemoryDownload current = download;
        if (current == null) {
            downloadTimer.stop();
            return;
        }
        int percent = (int) Math.min(100, current.packets() * 100 / current.expected());
        memoryProgress.setValue(percent);
        memoryProgress.setString(percent + "%");
        memoryProgress.setToolTipText(current.packets() + " of " + current.expected() + " packets");
        if (current.state() != XQ2MemoryDownload.State.RECEIVING) {
            finishDownload();
        }
    }

    /** Closes the file, says how it went, and turns the stream back on if it was. */
    private void finishDownload() {
        XQ2MemoryDownload current = download;
        if (current == null) {
            return;
        }
        download = null;
        downloadTimer.stop();
        memoryProgress.setVisible(false);
        lineBuffer.setLength(0);

        String name = current.file().getFileName().toString();
        long packets = current.packets();
        Console.log("XQ2 memory read ended: " + packets + " of " + current.expected()
                + " packets in " + current.file() + ", " + current.leftoverBytes()
                + " bytes over" + (downloadCancelled ? ", canceled" : ""));
        try {
            current.close();
            if (current.state() == XQ2MemoryDownload.State.NOTHING_RECEIVED) {
                showStatus("The XQ2 sent no memory data.", ERROR_RED);
            } else if (downloadCancelled) {
                showStatus("Canceled. " + packets + " packets saved to " + name + ".",
                        STATUS_GREY);
            } else if (packets < current.expected() || current.leftoverBytes() != 0) {
                showStatus("Stopped at " + packets + " of " + current.expected()
                    + " packets. Partial data saved to " + name + ".", ERROR_RED);
            } else {
                showStatus("Saved " + packets + " packets to " + name, STATUS_GREY);
            }
        } catch (IOException e) {
            showStatus("Could not finish " + name + ": " + e.getMessage(), ERROR_RED);
        }

        // Put the stream back, then the memory figures, off the EDT.
        XQ2Connection conn = connection;
        if (conn == null) {
            setBusy(false);
            return;
        }
        boolean resume = streamWasOn;
        updateButtons();
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() {
                if (resume) {
                    conn.setDataStream(true);
                }
                return null;
            }

            @Override
            protected void done() {
                if (connection == conn) {
                    watchStream();
                    setBusy(false);
                    refreshMemory();
                }
            }
        }.execute();
    }

    /**
     * Erase Memory: asks first, since it can't be undone, then has the
     * XQ2 erase its memory.  That takes about a minute from full, during
     * which the XQ2 sends nothing.  Not in the SoW; a manufacturing
     * feature.
     */
    private void onErase() {
        XQ2Connection conn = connection;
        if (conn == null || busy) {
            return;
        }
        int answer = JOptionPane.showConfirmDialog(this,
                "Erase Memory permanently deletes the data stored on the XQ2.\n"
                + "The erase takes about a minute. The XQ2 sends no data meanwhile.",
                "Erase Memory", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.OK_OPTION || connection != conn || busy) {
            return;
        }
        setBusy(true);
        activity = "The XQ2's memory is being erased.";
        breakGraphs();
        showStatus("Erasing the memory (about a minute)\u2026", BUTTON_COLOR);
        new SwingWorker<XQ2Connection.Memory, Void>() {
            @Override
            protected XQ2Connection.Memory doInBackground() {
                conn.eraseMemory();
                return conn.readMemory();
            }

            @Override
            protected void done() {
                if (connection != conn) {
                    return;
                }
                setBusy(false);
                String packets = null;
                try {
                    packets = get().packets();
                } catch (Exception e) {
                    // reported below
                }
                // Logging starts again at once, so a few packets may be there already.
                if (packets != null && packets.trim().matches("\\d+")
                        && Long.parseLong(packets.trim()) < 30) {
                    showStatus("Memory erased", STATUS_GREY);
                } else {
                    showStatus("The XQ2 did not confirm the erase.", ERROR_RED);
                }
                refreshMemory();
            }
        }.execute();
    }

    /**
     * Shows or hides what isn't in the SoW (Erase Memory and the
     * terminal), which goes with the manufacturing features.
     */
    public void setManufacturingEnabled(boolean enabled) {
        eraseButton.setVisible(enabled);
        terminalSection.setVisible(enabled);
        revalidate();
    }

    private void showStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Layout
    // ────────────────────────────────────────────────────────────────────────

    private static final String INTERVAL_RULE =
            "Seconds Between Data Points must be a whole number from 1 to 9999.";
    private static final String OFFSET_RULE =
            "Humidity Offset must be a number from -99.9 to 99.9, to one decimal place.";

    /** Serial number, data interval, logging mode, humidity offset, data stream. */
    private JPanel createSettingsRow() {
        JPanel row = createRow();

        serialField = new JTextField(10);
        row.add(createColumn("Serial Number", serialField));

        // Whole seconds only (#51); the XQ2 reports four digits.
        intervalSpinner = new JSpinner(new SpinnerNumberModel(1, 1, 9999, 1));
        NumberInput.restrict(intervalSpinner, 0, INTERVAL_RULE);
        intervalSpinner.setPreferredSize(new Dimension(80, 28));
        row.add(createColumn("Seconds Between Data Points", intervalSpinner));

        loggingCombo = new JComboBox<>(LOGGING_MODES);
        loggingCombo.setSelectedIndex(1); // the XQ2's default
        row.add(createColumn("Logging Mode", loggingCombo));

        // The XQ2 takes -999 to 999 tenths of a percent.
        humidityOffsetSpinner = new JSpinner(new SpinnerNumberModel(0.0, -99.9, 99.9, 0.1));
        NumberInput.restrict(humidityOffsetSpinner, 1, OFFSET_RULE);
        humidityOffsetSpinner.setPreferredSize(new Dimension(80, 28));
        row.add(createColumn("Humidity Offset (%)", humidityOffsetSpinner));

        streamToggle = createToggleSwitch();
        row.add(createColumn("Data Stream", streamToggle));
        return row;
    }

    /** The four thermistor coefficients and Load Coefficients From File. */
    private JPanel createCoefficientsRow() {
        JPanel row = createRow();
        for (int i = 0; i < coefficientFields.length; i++) {
            coefficientFields[i] = new JTextField(12);
            row.add(createColumn("Thermistor Coefficient " + i, coefficientFields[i]));
        }
        JButton load = createStyledButton("Load Coefficients From File");
        load.addActionListener(e -> onLoadCoefficients());
        row.add(createColumn(" ", load));
        return row;
    }

    private JPanel createConfigurationButtons() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBackground(CARD_BG);
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.setBackground(CARD_BG);
        restartButton = createStyledButton("Restart XQ2");   // #47
        restartButton.addActionListener(e -> onRestart());
        left.add(restartButton);
        bar.add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        right.setBackground(CARD_BG);
        configureButton = createStyledButton("Configure XQ2"); // #44
        configureButton.addActionListener(e -> onConfigure());
        right.add(configureButton);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    /** The serial number (#56) and the latest data point (#53). */
    private JPanel createDataRow() {
        JPanel row = createRow();
        serialDisplay = createValueField(8);
        row.add(createColumn("Serial Number", serialDisplay));
        int[] widths = {7, 6, 5, 6, 10, 10, 8, 4};
        for (int i = 0; i < DATA_LABELS.length; i++) {
            dataFields[i] = createValueField(widths[i]);
            String unit = DATA_LABELS[i][1];
            row.add(createColumn(DATA_LABELS[i][0] + (unit.isEmpty() ? "" : " (" + unit + ")"),
                    dataFields[i]));
        }
        return row;
    }

    /** Memory usage and packet count (#55), and Get From Memory (#54). */
    private JPanel createMemoryRow() {
        JPanel row = createRow();
        memoryUsageField = createValueField(5);
        row.add(createColumn("Memory Used (%)", memoryUsageField));
        packetCountField = createValueField(7);
        row.add(createColumn("Packets Stored", packetCountField));
        getFromMemoryButton = createStyledButton("Get From Memory"); // #54; or "Cancel"
        getFromMemoryButton.addActionListener(e -> onGetFromMemory());
        row.add(createColumn(" ", getFromMemoryButton));

        memoryProgress = new JProgressBar(0, 100);
        memoryProgress.setStringPainted(true);
        memoryProgress.setPreferredSize(new Dimension(160, 22));
        memoryProgress.setVisible(false);
        row.add(createColumn(" ", memoryProgress));

        eraseButton = createStyledButton("Erase Memory"); // not in the SoW
        eraseButton.addActionListener(e -> onErase());
        eraseButton.setVisible(false);
        row.add(createColumn(" ", eraseButton));
        return row;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Helpers
    // ────────────────────────────────────────────────────────────────────────

    private JPanel createRow() {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 2));
        row.setBackground(CARD_BG);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    private JLabel createSectionLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 13f));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(0, 12, 4, 0));
        return label;
    }

    /** A control with its name above it. */
    private JPanel createColumn(String labelText, JComponent field) {
        JPanel col = new JPanel();
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setBackground(CARD_BG);

        JLabel label = new JLabel(labelText);
        label.setFont(label.getFont().deriveFont(Font.PLAIN, 12f));
        label.setForeground(LABEL_TEXT);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(label);
        col.add(Box.createVerticalStrut(4));

        field.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(field);
        return col;
    }

    /** A read-only field for a value from the device. */
    private JTextField createValueField(int columns) {
        JTextField field = new JTextField(columns);
        field.setEditable(false);
        field.setBackground(new Color(0xF4F5F7));
        return field;
    }

    /** The green/red switch used for the X4's Data toggle. */
    private JToggleButton createToggleSwitch() {
        JToggleButton toggle = new JToggleButton() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth(), h = getHeight();
                g2.setColor(isSelected() ? new Color(50, 220, 20) : new Color(255, 25, 25));
                g2.fillRoundRect(0, 0, w, h, h, h);
                int thumb = h - 4;
                g2.setColor(Color.WHITE);
                g2.fillOval(isSelected() ? w - thumb - 2 : 2, 2, thumb, thumb);
                g2.dispose();
            }
        };
        Dimension size = new Dimension(44, 22);
        toggle.setPreferredSize(size);
        toggle.setMinimumSize(size);
        toggle.setMaximumSize(size);
        toggle.setContentAreaFilled(false);
        toggle.setBorderPainted(false);
        toggle.setFocusPainted(false);
        toggle.setOpaque(false);
        return toggle;
    }

    /** The rounded button used on the other screens. */
    private JButton createStyledButton(String text) {
        JButton button = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                Color base = getBackground();
                Color bg = !isEnabled() ? new Color(180, 180, 180)
                        : getModel().isPressed() ? base.darker()
                        : getModel().isRollover() ? base.brighter() : base;
                g2.setColor(bg);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 20, 20);
                g2.setColor(BUTTON_TEXT);
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(getText(), (getWidth() - fm.stringWidth(getText())) / 2,
                        (getHeight() + fm.getAscent() - fm.getDescent()) / 2);
                g2.dispose();
            }
        };
        button.setBackground(BUTTON_COLOR);
        button.setFont(button.getFont().deriveFont(Font.PLAIN, 12f));
        button.setPreferredSize(new Dimension(
                button.getFontMetrics(button.getFont()).stringWidth(text) + 32, 28));
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setOpaque(false);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return button;
    }
}
