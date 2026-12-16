package com.imet.ui;

import com.imet.ui.views.ConfigurationPanel;
import com.imet.ui.views.HardwarePanel;
import com.imet.ui.views.X4DataPanel;
import com.imet.ui.views.XQ2DataPanel;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * The content area inside each tab. Contains a breadcrumb navigation bar
 * across the top and a card-layout body that swaps between the Hardware,
 * Configuration, and Data views.
 */
public class TabContentPanel extends JPanel {

    public static final String VIEW_HARDWARE = "Hardware";
    public static final String VIEW_CONFIGURATION = "Configuration";
    public static final String VIEW_DATA = "Data";

    private final CardLayout cardLayout;
    private final JPanel bodyPanel;
    private final BreadcrumbBar breadcrumbBar;
    private final HardwarePanel hardwarePanel;

    /**
     * Something this tab sent to its device.
     *
     * @param text   what was sent, without its line ending
     * @param timeMs when, as {@link System#currentTimeMillis()}
     */
    public record Sent(String text, long timeMs) { }

    /** The last thing this tab sent; null if nothing, or since disconnecting. */
    private Sent lastSent;

    /** Run on the EDT each time {@link #getLastSent()} changes. */
    private Runnable activityListener;

    public TabContentPanel() {
        setLayout(new BorderLayout());

        hardwarePanel = new HardwarePanel();

        breadcrumbBar = new BreadcrumbBar(this);
        add(breadcrumbBar, BorderLayout.NORTH);

        cardLayout = new CardLayout();
        bodyPanel = new JPanel(cardLayout);
        bodyPanel.setBackground(new Color(228, 230, 235));

        // Hardware is always present
        bodyPanel.add(hardwarePanel, VIEW_HARDWARE);

        add(bodyPanel, BorderLayout.CENTER);

        // Listen for device selection
        hardwarePanel.setDeviceSelectionListener(this::onDeviceSelected);
        hardwarePanel.setInterruptCheck(() -> confirmInterrupt("Disconnect"));

        // Forward J1 connect/disconnect events to the Configuration panel,
        // which shows the settings read at connect, and to the X4 Data
        // panel for those settings and its J1 terminal.
        hardwarePanel.setConnectionListener(conn -> {
            if (conn == null) {
                setLastSent(null); // disconnected: nothing is going on
            }
            for (Component c : bodyPanel.getComponents()) {
                if (c instanceof ConfigurationPanel cp) {
                    cp.setConnection(conn);
                } else if (c instanceof X4DataPanel dp) {
                    dp.setConnection(conn);
                }
            }
        });

        // The same for the XQ2's connection and its Data panel.
        hardwarePanel.setXQ2ConnectionListener(conn -> {
            if (conn == null) {
                setLastSent(null);
            }
            for (Component c : bodyPanel.getComponents()) {
                if (c instanceof XQ2DataPanel dp) {
                    dp.setConnection(conn);
                }
            }
        });

        // Everything sent to the device, for the activity indicator. This
        // arrives on the sending thread.
        hardwarePanel.setSendListener(data -> {
            Sent sent = new Sent(describe(data), System.currentTimeMillis());
            SwingUtilities.invokeLater(() -> setLastSent(sent));
        });

        // Same for J3, which feeds the X4 Data panel's J3 terminal.
        hardwarePanel.setJ3ConnectionListener(conn -> {
            for (Component c : bodyPanel.getComponents()) {
                if (c instanceof X4DataPanel dp) {
                    dp.setJ3Connection(conn);
                }
            }
        });

        // Initial state: just Hardware
        breadcrumbBar.setViews(List.of(VIEW_HARDWARE));
        showView(VIEW_HARDWARE);

    }

    private void onDeviceSelected(String device) {
        // Remove all cards except Hardware
        for (Component c : bodyPanel.getComponents()) {
            if (c != hardwarePanel) {
                // Stop a discarded Data panel from listening to J1.
                if (c instanceof X4DataPanel dp) {
                    dp.setConnection(null);
                    dp.setJ3Connection(null);
                }
                if (c instanceof XQ2DataPanel dp) {
                    dp.setConnection(null);
                }
                bodyPanel.remove(c);
            }
        }

        // Build the view list and add panels based on device
        List<String> views = new ArrayList<>();
        views.add(VIEW_HARDWARE);

        switch (device == null ? "" : device) {
            case "iMet-X4" -> {
                views.add(VIEW_CONFIGURATION);
                views.add(VIEW_DATA);
                ConfigurationPanel configuration = new ConfigurationPanel();
                X4DataPanel data = new X4DataPanel();
                // If J1 is already connected (the product was picked
                // again), the new panels still need its settings.
                // After Configure X4, the other screens follow the device.
                configuration.setSettingsListener(settings -> {
                    data.settingsChanged(settings);
                    hardwarePanel.settingsChanged(settings);
                });
                // Only one of the two screens works the X4 at a time.
                configuration.setWritingListener(data::setConfiguring);
                data.setCardBusyListener(configuration::setCardBusy);
                configuration.setConnection(hardwarePanel.getJ1Connection());
                data.setConnection(hardwarePanel.getJ1Connection());
                data.setJ3Connection(hardwarePanel.getJ3Connection());
                bodyPanel.add(configuration, VIEW_CONFIGURATION);
                bodyPanel.add(data, VIEW_DATA);
            }
            case "iMet-XQ2" -> {
                views.add(VIEW_DATA);
                XQ2DataPanel data = new XQ2DataPanel();
                data.setManufacturingEnabled(manufacturingEnabled);
                data.setConnection(hardwarePanel.getXQ2Connection());
                bodyPanel.add(data, VIEW_DATA);
            }
            // IMet-XF, IMet-4RSB → just Hardware, no extra views
        }

        breadcrumbBar.setViews(views);
        hardwarePanel.renameParentTab(device == null ? "New Tab" : device);

        bodyPanel.revalidate();
        bodyPanel.repaint();
    }

    /** What was sent, as text on one line: "/DPF?" for "/DPF?\r\n". */
    private static String describe(byte[] data) {
        String text = new String(data, java.nio.charset.StandardCharsets.ISO_8859_1);
        while (text.endsWith("\r") || text.endsWith("\n")) {
            text = text.substring(0, text.length() - 1);
        }
        // Anything else unprintable is shown escaped, without the quotes.
        String escaped = com.imet.Console.escape(text);
        return escaped.substring(1, escaped.length() - 1);
    }

    private void setLastSent(Sent sent) {
        lastSent = sent;
        if (activityListener != null) {
            activityListener.run();
        }
    }

    /** The last thing this tab sent to its device, or null. */
    public Sent getLastSent() {
        return lastSent;
    }

    /** @param listener run on the EDT each time {@link #getLastSent()} changes */
    public void setActivityListener(Runnable listener) {
        this.activityListener = listener;
    }

    /** Whether manufacturing features are on (SoW #5). */
    private boolean manufacturingEnabled;

    /** Shows or hides this tab's manufacturing features. */
    public void setManufacturingEnabled(boolean enabled) {
        manufacturingEnabled = enabled;
        for (Component c : bodyPanel.getComponents()) {
            if (c instanceof XQ2DataPanel dp) {
                dp.setManufacturingEnabled(enabled);
            }
        }
    }

    /**
     * @return what this tab is doing with its device that should not be
     *         cut short, as a sentence; {@code null} if nothing is
     */
    public String activity() {
        for (Component c : bodyPanel.getComponents()) {
            String activity = (c instanceof ConfigurationPanel cp) ? cp.activity()
                    : (c instanceof X4DataPanel dp) ? dp.activity()
                    : (c instanceof XQ2DataPanel dp) ? dp.activity() : null;
            if (activity != null) {
                return activity;
            }
        }
        return null;
    }

    /**
     * Asks before something that would cut short what this tab is doing
     * with its device; doesn't ask if it is doing nothing.
     *
     * @param action what the user is about to do, as its button reads
     * @return true to go ahead
     */
    public boolean confirmInterrupt(String action) {
        return confirmInterrupt(this, activity(), action);
    }

    /**
     * @param activity what is going on, or {@code null} for nothing
     * @return true to go ahead with {@code action}
     */
    static boolean confirmInterrupt(Component parent, String activity, String action) {
        if (activity == null) {
            return true;
        }
        String[] options = {action, "Wait"};
        int answer = JOptionPane.showOptionDialog(parent,
                activity + "\nInterrupting may leave the device or the file incomplete.",
                "Operation in Progress", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        return answer == 0;
    }

    /** Called when this tab is closed: disconnects its device. */
    public void close() {
        hardwarePanel.close();
    }

    /** Switch the visible view by name. */
    public void showView(String viewName) {
        cardLayout.show(bodyPanel, viewName);
    }

    private static JPanel createPlaceholder(String name) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(new Color(228, 230, 235));
        JLabel label = new JLabel(name + " (coming soon)", SwingConstants.CENTER);
        label.setFont(label.getFont().deriveFont(Font.ITALIC, 14f));
        label.setForeground(Color.GRAY);
        panel.add(label, BorderLayout.CENTER);
        return panel;
    }

    HardwarePanel GetHardwarePanel() { return hardwarePanel; }
}