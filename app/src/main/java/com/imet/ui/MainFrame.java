package com.imet.ui;

import com.imet.AppInfo;
import com.imet.AppPaths;
import com.imet.AppSettings;
import com.imet.discovery.ResourceScanner;
import com.imet.discovery.ResourceScannerListener;
import com.imet.error.ErrorHandler;
import com.imet.graph.GraphPanel;
import com.imet.ui.views.HardwarePanel;
import com.imet.plugin.Loader;

import javax.swing.*;
import java.awt.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.Set;

/**
 * Top-level application window. Hosts a tabbed pane where each tab
 * represents an independent session (mirroring the original iMet-XS
 * "New Tab" / "+" behaviour).
 * <p>
 * SoW requirements addressed here:
 * <ul>
 *   <li>#1 — Title in top left: "iMet-XI [version]"</li>
 *   <li>#2 — Menu: the three-dot {@link MenuButton} at the top right of each tab's content</li>
 *   <li>#3 — Contact info in menu: website, email, phone</li>
 *   <li>#4 — Part number and version in menu</li>
 *   <li>#5 — Manufacturing features toggle in menu</li>
 * </ul>
 */
public class MainFrame extends JFrame implements ResourceScannerListener {

    /** The window's size at startup, where the screen allows it. */
    private static final int DEFAULT_WIDTH = 1500;
    private static final int DEFAULT_HEIGHT = 950;

    private final JTabbedPane tabbedPane;
    private int tabCounter = 0;

    /** Global flag for manufacturing feature visibility (SoW req #5). */
    private boolean manufacturingEnabled = false;

    /** Shows what the selected tab is sending to its device. */
    private final ActivityBar activityBar = new ActivityBar();

    /** Turns the indicator to "Idle" once nothing has been sent for a while. */
    private final Timer activityTimer = new Timer(500, e -> refreshActivity());

    private final ResourceScanner resourceScanner;

    /** The window's size when not maximized, to be remembered for the next run. */
    private Dimension normalSize;

    public MainFrame() {
        super(AppInfo.WINDOW_TITLE);
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                exit();
            }
        });
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getMaximumWindowBounds();
        setMinimumSize(new Dimension(800, 500));
        setSize(Math.min(AppSettings.getInt(AppSettings.WINDOW_WIDTH, DEFAULT_WIDTH), screen.width),
                Math.min(AppSettings.getInt(AppSettings.WINDOW_HEIGHT, DEFAULT_HEIGHT), screen.height));
        normalSize = getSize();
        setLocationRelativeTo(null);
        if (AppSettings.getBoolean(AppSettings.WINDOW_MAXIMIZED)) {
            setExtendedState(JFrame.MAXIMIZED_BOTH);
        }
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                if ((getExtendedState() & JFrame.MAXIMIZED_BOTH) == 0) {
                    normalSize = getSize();
                }
            }
        });

        int loaded = Loader.LoadLexiconsAndPlugins();
        if (loaded != Loader.SUCCESS) {
            String missing = (loaded == Loader.NO_PLUGIN_DIR) ? "plugins"
                    : (loaded == Loader.NO_LEXICONS_DIR) ? "lexicons" : null;
            ErrorHandler.ShowDialog("Error", "Error", (missing == null)
                    ? "The device plugins could not be loaded."
                    : "The " + missing + " folder was not found. No devices are"
                    + " available.<br><br>Expected location: "
                    + AppPaths.home());
        }


        tabbedPane = new JTabbedPane(JTabbedPane.TOP);
        tabbedPane.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);

        Path lexpath = AppPaths.lexiconsDir();

        resourceScanner = new ResourceScanner(
                lexpath , AppPaths.pluginsDir());
        resourceScanner.addListener(this);
        resourceScanner.start();

        addNewTab();
        addPlusTab();

        // Selecting the "+" tab opens a new tab instead.
        tabbedPane.addChangeListener(e -> {
            if (Boolean.TRUE.equals(tabbedPane.getClientProperty("suppressNewTab"))) {
                return;
            }
            int selected = tabbedPane.getSelectedIndex();
            if (selected >= 0 && isPlusTab(selected)) {
                SwingUtilities.invokeLater(() -> {
                    tabbedPane.removeTabAt(tabbedPane.getTabCount() - 1);
                    addNewTab();
                    addPlusTab();
                    tabbedPane.setSelectedIndex(tabbedPane.getTabCount() - 2);
                });
            }
        });

        setLayout(new BorderLayout());
        add(tabbedPane, BorderLayout.CENTER);

        activityBar.setVisible(false);
        add(activityBar, BorderLayout.SOUTH);
        tabbedPane.addChangeListener(e -> refreshActivity());


    }

    /**
     * Builds and shows the application popup menu below the given component.
     */
    public void showAppMenu(Component anchor) {
        JPopupMenu menu = new JPopupMenu();

        JMenuItem graphItem = createMenuItem("Graph");
        graphItem.setToolTipText("Graph data from connected devices");
        graphItem.addActionListener(e -> addGraphTab());
        menu.add(graphItem);

        menu.addSeparator();

        JLabel contactHeader = new JLabel("  Contact InterMet");
        contactHeader.setFont(contactHeader.getFont().deriveFont(Font.BOLD, 12f));
        contactHeader.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        menu.add(contactHeader);

        menu.add(createLinkItem("Website: intermetsystems.com",
                AppInfo.CONTACT_WEBSITE));
        menu.add(createLinkItem("Email: " + AppInfo.CONTACT_EMAIL,
                "mailto:" + AppInfo.CONTACT_EMAIL));
        JLabel phone = new JLabel("Phone: " + AppInfo.CONTACT_PHONE);
        phone.setFont(phone.getFont().deriveFont(Font.PLAIN, 12f));
        phone.setBorder(createMenuItem("").getBorder());
        menu.add(phone);

        menu.addSeparator();

        JMenuItem versionItem = createMenuItem(AppInfo.FULL_PART_NUMBER);
        versionItem.setEnabled(false);
        menu.add(versionItem);

        menu.addSeparator();

        JCheckBoxMenuItem mfgToggle = new JCheckBoxMenuItem(
                "Enable Manufacturing Features");
        mfgToggle.setSelected(manufacturingEnabled);
        mfgToggle.addActionListener(e -> {
            manufacturingEnabled = mfgToggle.isSelected();
            onManufacturingToggled();
        });
        menu.add(mfgToggle);

        menu.show(anchor, 0, anchor.getHeight());
    }

    /**
     * Creates a plain, non-actionable menu item (used for display-only text).
     */
    private JMenuItem createMenuItem(String text) {
        JMenuItem item = new JMenuItem(text);
        item.setFont(item.getFont().deriveFont(Font.PLAIN, 12f));
        return item;
    }

    /**
     * Creates a menu item that opens a URI in the default browser/mail client
     * when clicked. Falls back gracefully if Desktop is not supported.
     */
    private JMenuItem createLinkItem(String text, String uri) {
        JMenuItem item = new JMenuItem(text);
        item.setFont(item.getFont().deriveFont(Font.PLAIN, 12f));
        item.setForeground(new Color(122, 162, 214));
        item.addActionListener(e -> {
            if (Desktop.isDesktopSupported()) {
                try {
                    Desktop.getDesktop().browse(new URI(uri));
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(this,
                            "Could not open " + uri + ".",
                            "Error",
                            JOptionPane.ERROR_MESSAGE);
                }
            }
        });
        return item;
    }

    /**
     * Called when the manufacturing-features checkbox is toggled
     * (SoW req #5): shows or hides the activity indicator and passes the
     * setting to every tab.
     */
    private void onManufacturingToggled() {
        activityBar.setVisible(manufacturingEnabled);
        if (manufacturingEnabled) {
            refreshActivity();
            activityTimer.start();
        } else {
            activityTimer.stop();
        }

        for (int i = 0; i < tabbedPane.getTabCount(); i++) {
            Component comp = tabbedPane.getComponentAt(i);
            if (comp instanceof TabContentPanel tcp) {
                tcp.setManufacturingEnabled(manufacturingEnabled);
            }
        }
    }

    /**
     * Closes the application: asks first if a tab is in the middle of
     * something with its device, then disconnects every tab, so that
     * files being written are finished and ports released.
     */
    private void exit() {
        for (int i = 0; i < tabbedPane.getTabCount(); i++) {
            if (tabbedPane.getComponentAt(i) instanceof TabContentPanel tab
                    && tab.activity() != null) {
                tabbedPane.setSelectedIndex(i);
                if (!tab.confirmInterrupt("Exit")) {
                    return;
                }
            }
        }
        for (int i = 0; i < tabbedPane.getTabCount(); i++) {
            if (tabbedPane.getComponentAt(i) instanceof TabContentPanel tab) {
                tab.close();
            }
        }
        AppSettings.rememberWindow(normalSize.width, normalSize.height,
                (getExtendedState() & JFrame.MAXIMIZED_BOTH) != 0);
        dispose();
        System.exit(0);
    }

    /** Shows the selected tab's activity in the activity indicator. */
    private void refreshActivity() {
        if (!manufacturingEnabled) {
            return;
        }
        TabContentPanel.Sent sent =
                (tabbedPane.getSelectedComponent() instanceof TabContentPanel tab)
                        ? tab.getLastSent() : null;
        activityBar.show(sent, System.currentTimeMillis());
    }

    private static final String[] ALL_PRODUCTS =
            {"iMet-X4", "iMet-XQ2", "iMet-XF", "iMet-4RSB"};

    @Override
    public void onResourcesChanged(Set<String> lexiconDevices,
                                   Set<String> pluginDevices) {
        // Kept for tabs opened later: the scanner only reports changes.
        knownLexiconDevices = lexiconDevices;
        knownPluginDevices = pluginDevices;
        for (int i = 0; i < tabbedPane.getTabCount(); i++) {
            Component comp = tabbedPane.getComponentAt(i);
            if (comp instanceof TabContentPanel tcp) {
                showResources(tcp.GetHardwarePanel());
            }
        }
    }

    /** The lexicons and plugins found by the last scan, by product. */
    private Set<String> knownLexiconDevices = Set.of();
    private Set<String> knownPluginDevices = Set.of();

    /** Tells a tab's Hardware screen which products can be used. */
    private void showResources(HardwarePanel hp) {
        for (String product : ALL_PRODUCTS) {
            hp.setLexiconAvailable(product, knownLexiconDevices.contains(product));
            hp.setPluginAvailable(product, knownPluginDevices.contains(product));
        }
    }

    private void addNewTab() {
        tabCounter++;
        String title = (tabCounter == 1) ? "New Tab" : "New Tab " + tabCounter;
        TabContentPanel content = new TabContentPanel();
        // Or the tab takes every product's lexicon and plugin to be missing.
        showResources(content.GetHardwarePanel());
        content.setManufacturingEnabled(manufacturingEnabled);
        content.setActivityListener(this::refreshActivity);
        tabbedPane.addTab(title, content);

        int index = tabbedPane.indexOfComponent(content);
        tabbedPane.setTabComponentAt(index, new ClosableTabHeader(tabbedPane, title));
    }

    /** How many Graph tabs have been opened, for their titles. */
    private int graphCounter = 0;

    /**
     * Opens a Graph tab, to the left of the "+" tab, and shows it. There
     * can be several, each with its own choice of what to plot.
     */
    public void addGraphTab() {
        graphCounter++;
        String title = (graphCounter == 1) ? "Graph" : "Graph " + graphCounter;
        GraphPanel graph = new GraphPanel();
        int index = tabbedPane.getTabCount();
        for (int i = 0; i < tabbedPane.getTabCount(); i++) {
            if (isPlusTab(i)) {
                index = i;
            }
        }
        tabbedPane.insertTab(title, null, graph, null, index);
        tabbedPane.setTabComponentAt(index, new ClosableTabHeader(tabbedPane, title));
        tabbedPane.setSelectedIndex(index);
    }

    private void addPlusTab() {
        JPanel placeholder = new JPanel();
        tabbedPane.addTab("+", placeholder);

        JLabel plusLabel = new JLabel("+");
        plusLabel.setFont(plusLabel.getFont().deriveFont(Font.BOLD, 16f));
        plusLabel.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        tabbedPane.setTabComponentAt(tabbedPane.getTabCount() - 1, plusLabel);
    }

    private boolean isPlusTab(int index) {
        Component comp = tabbedPane.getTabComponentAt(index);
        return comp instanceof JLabel label && "+".equals(label.getText());
    }
}