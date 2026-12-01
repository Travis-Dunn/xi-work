package com.imet.ui.views;

import com.imet.device.XQ2Connection;
import com.imet.device.XQ2Settings;

import javax.swing.*;
import java.awt.*;

/**
 * The XQ2's screen (SoW section 4.4). Not built yet: for now it only says
 * whether an XQ2 is connected and what its settings read as, so that the
 * connection can be seen to work.
 */
public class XQ2DataPanel extends JPanel {

    private final JLabel label = new JLabel("", SwingConstants.CENTER);

    /** The XQ2 connection; null when disconnected. */
    private XQ2Connection connection;

    public XQ2DataPanel() {
        setLayout(new BorderLayout());
        setBackground(new Color(228, 230, 235));
        label.setFont(label.getFont().deriveFont(Font.ITALIC, 14f));
        label.setForeground(Color.GRAY);
        add(label, BorderLayout.CENTER);
        setConnection(null);
    }

    /**
     * Called by the parent when the XQ2 connection is established or
     * dropped.
     *
     * @param conn the active connection, or {@code null} once it closes
     */
    public void setConnection(XQ2Connection conn) {
        connection = conn;
        XQ2Settings settings = (conn != null) ? conn.getSettings() : null;
        if (settings == null) {
            label.setText("XQ2 Data View (coming soon). Not connected.");
        } else {
            label.setText("<html><center>XQ2 Data View (coming soon)<br><br>Serial number "
                    + settings.serialNumber() + ", data interval " + settings.dataRate()
                    + " s, logging mode " + settings.loggingMode() + ", humidity offset "
                    + settings.humidityOffset() + "<br>Coefficients "
                    + String.join(", ", settings.coefficients().stream()
                            .map(String::valueOf).toList())
                    + "</center></html>");
        }
    }
}
