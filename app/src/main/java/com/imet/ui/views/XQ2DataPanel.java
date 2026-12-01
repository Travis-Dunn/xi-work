package com.imet.ui.views;

import com.imet.device.ThermistorCalibration;
import com.imet.device.XQ2Connection;
import com.imet.device.XQ2Packet;
import com.imet.device.XQ2Settings;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Path;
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
 * <p>So far the screen shows: the settings as read when the XQ2
 * connected, the live data and the memory figures.  Load Coefficients
 * From File fills in its fields.  Configure XQ2, Restart XQ2 and Get From
 * Memory are not built yet.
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

    /** /CHB (#52). */
    private JTextField humidityOffsetField;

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

    /** When the last data line arrived, in {@link System#nanoTime} terms; 0 if none. */
    private long lastDataNs;

    /** Hands received bytes from the reader thread to the EDT. */
    private final Consumer<byte[]> receiver =
            data -> SwingUtilities.invokeLater(() -> received(data));

    private final Timer memoryTimer = new Timer(MEMORY_REFRESH_MS, e -> refreshMemory());

    /** For Load Coefficients From File; kept so it reopens where it was. */
    private JFileChooser calibrationChooser;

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
        connection = conn;
        lineBuffer.setLength(0);
        lastDataNs = 0;
        memoryTimer.stop();

        if (conn == null) {
            serialDisplay.setText("");
            for (JTextField field : dataFields) {
                field.setText("");
            }
            memoryUsageField.setText("");
            packetCountField.setText("");
            showStatus("Not connected", STATUS_GREY);
            return;
        }

        conn.addReceiveListener(receiver);
        XQ2Settings settings = conn.getSettings();
        if (settings != null) {
            applySettings(settings);
        }
        refreshMemory();
        memoryTimer.start();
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
            humidityOffsetField.setText(settings.humidityOffset());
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
        if (conn == null) {
            return;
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
                    showStatus("Could not read the memory usage: " + e, ERROR_RED);
                }
            }
        }.execute();
    }

    /**
     * /MEM?'s answer as a percentage.  A full XQ2 answers 0999, so the
     * figure is taken to be tenths of a percent (99.9), not the whole
     * percent the manual gives.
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
        showStatus("Loaded " + name + ". Not yet written to the XQ2.", STATUS_GREY);
    }

    private void showStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Layout
    // ────────────────────────────────────────────────────────────────────────

    /** Serial number, data interval, logging mode, humidity offset, data stream. */
    private JPanel createSettingsRow() {
        JPanel row = createRow();

        serialField = new JTextField(10);
        row.add(createColumn("Serial Number", serialField));

        // Whole seconds only (#51); the XQ2 reports four digits.
        intervalSpinner = new JSpinner(new SpinnerNumberModel(1, 1, 9999, 1));
        intervalSpinner.setEditor(new JSpinner.NumberEditor(intervalSpinner, "0"));
        intervalSpinner.setPreferredSize(new Dimension(80, 28));
        row.add(createColumn("Seconds Between Data Points", intervalSpinner));

        loggingCombo = new JComboBox<>(LOGGING_MODES);
        loggingCombo.setSelectedIndex(1); // the XQ2's default
        row.add(createColumn("Logging Mode", loggingCombo));

        humidityOffsetField = new JTextField(6);
        row.add(createColumn("Humidity Offset", humidityOffsetField));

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
        left.add(createUnavailableButton("Restart XQ2"));   // #47
        bar.add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        right.setBackground(CARD_BG);
        right.add(createUnavailableButton("Configure XQ2")); // #44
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
        row.add(createColumn(" ", createUnavailableButton("Get From Memory"))); // #54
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

    /** A button for something not built yet: shown, but off. */
    private JButton createUnavailableButton(String text) {
        JButton button = createStyledButton(text);
        button.setEnabled(false);
        button.setToolTipText("Not available yet");
        return button;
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
