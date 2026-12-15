import com.imet.graph.DataFeed;
import com.imet.graph.DataFeeds;
import com.imet.graph.GraphPanel;
import com.imet.graph.GraphSeries;

import javax.swing.*;
import java.awt.*;
import java.util.*;

/* The Graph tab end to end: an X4 in one tab and an XQ2 in another (the
   two fakes), graphed together, and what happens when one's cable is
   pulled out. Uses Harness's and TwoTabs's helpers.
   args: <X4 port> <XQ2 port> <output folder>; FAKEPID is the fake XQ2. */
public class GraphDevices {
    static String feeds() {
        StringBuilder sb = new StringBuilder();
        for (DataFeed f : DataFeeds.all()) sb.append('[').append(f.name()).append(": ").append(f.channels()).append("] ");
        return sb.toString();
    }
    static String last(GraphSeries s) {
        int n = s.buffer().size();
        return s.name() + ": " + n + " points" + (n > 0 ? ", last " + s.buffer().value(n - 1) : "");
    }
    public static void main(String[] a) throws Exception {
        com.imet.App.main(new String[0]);
        JFrame frame = null;
        for (int i = 0; i < 100 && frame == null; i++) {
            Thread.sleep(100);
            for (Frame f : Frame.getFrames()) if (f instanceof JFrame j && f.isVisible()) frame = j;
        }
        for (int i = 0; i < 100 && com.imet.plugin.Loader.GetPluginX4() == null; i++) Thread.sleep(100);
        final JFrame fr = frame;
        JTabbedPane pane = Harness.find(frame.getContentPane(), JTabbedPane.class);
        SwingUtilities.invokeAndWait(() -> { try {
            fr.setSize(1500, 950);
            java.lang.reflect.Method add = fr.getClass().getDeclaredMethod("addNewTab"); add.setAccessible(true); add.invoke(fr);
        } catch (Exception e) { throw new RuntimeException(e); } });
        com.imet.ui.TabContentPanel[] t = TwoTabs.tabs(pane);

        TwoTabs.connect(t[0], a[0]);
        Object hw = TwoTabs.hw(t[1]);
        JButton connect = (JButton) Harness.get(hw, "xq2ConnectButton");
        SwingUtilities.invokeAndWait(() -> { try {
            ButtonGroup g = (ButtonGroup) Harness.get(hw, "productGroup");
            for (AbstractButton b : Collections.list(g.getElements())) if (b.getText().equals("iMet-XQ2")) b.doClick();
            @SuppressWarnings("unchecked") JComboBox<String> combo = (JComboBox<String>) Harness.get(hw, "xq2ComPortCombo");
            combo.addItem(a[1]); combo.setSelectedItem(a[1]);
            connect.doClick();
        } catch (Exception e) { throw new RuntimeException(e); } });
        Thread.sleep(100);
        Harness.waitFor(connect::isEnabled, 30000);
        Thread.sleep(500);
        Harness.dialogs();
        System.out.println("HARNESS feeds " + feeds());

        // The Graph tab comes from the three-dots menu.
        SwingUtilities.invokeAndWait(() -> fr.getClass().cast(fr).repaint());
        JPopupMenu[] menu = new JPopupMenu[1];
        SwingUtilities.invokeAndWait(() -> { try {
            java.lang.reflect.Method m = fr.getClass().getMethod("showAppMenu", Component.class); m.invoke(fr, pane);
            menu[0] = (JPopupMenu) MenuSelectionManager.defaultManager().getSelectedPath()[0];
        } catch (Exception e) { throw new RuntimeException(e); } });
        StringBuilder items = new StringBuilder();
        JMenuItem graphItem = null;
        for (Component c : menu[0].getComponents()) if (c instanceof JMenuItem i) { items.append('[').append(i.getText()).append("] "); if (i.getText().equals("Graph")) graphItem = i; }
        System.out.println("HARNESS menu items " + items);
        final JMenuItem gi = graphItem;
        SwingUtilities.invokeAndWait(() -> { gi.doClick(); menu[0].setVisible(false); });
        GraphPanel graph = Harness.find(fr.getContentPane(), GraphPanel.class);
        System.out.println("HARNESS tabs: " + pane.getTabCount() + ", selected=[" + pane.getTitleAt(pane.getSelectedIndex()) + "]");

        String x4 = null, xq2 = null;
        for (DataFeed f : DataFeeds.all()) { if (f.name().startsWith("X4")) x4 = f.name(); else xq2 = f.name(); }
        final String fx4 = x4, fxq2 = xq2;
        GraphSeries[] s = new GraphSeries[4];
        SwingUtilities.invokeAndWait(() -> {
            s[0] = graph.addSeries(fx4, "board.10");
            s[1] = graph.addSeries(fxq2, "temperature");
            s[2] = graph.addSeries(fx4, "J8.1");
            s[3] = graph.addSeries(fx4, "board.19");   // tracking angle: the fake sends 9999
            ((JComboBox<?>) get(graph, "windowCombo")).setSelectedItem("Last minute");
        });
        Thread.sleep(12000);
        for (GraphSeries x : s) System.out.println("HARNESS " + last(x));
        Object xdp = Harness.find(t[0], com.imet.ui.views.X4DataPanel.class);
        Object qdp = Harness.find(t[1], com.imet.ui.views.XQ2DataPanel.class);
        System.out.println("HARNESS X4 Data screen: Pressure Temp=" + ((JTextField[]) Harness.get(xdp, "boardFields"))[10].getText()
                + " Tracking Angle=" + ((JTextField[]) Harness.get(xdp, "boardFields"))[19].getText()
                + "; XQ2 Data screen: Air Temp=" + ((JTextField[]) Harness.get(qdp, "dataFields"))[1].getText());
        Harness.shot(fr.getContentPane(), a[2] + "/graph-devices.png");

        // The XQ2's cable is pulled out: its series stays, marked; the X4's carries on.
        new ProcessBuilder("kill", System.getenv("FAKEPID")).start().waitFor();
        Thread.sleep(3000);
        Harness.dialogs();
        int before = s[0].buffer().size(), beforeQ = s[1].buffer().size();
        Thread.sleep(3000);
        System.out.println("HARNESS XQ2 unplugged: feeds " + feeds());
        System.out.println("HARNESS XQ2 series device menu=[" + ((JComboBox<?>) Harness.get(((Map<?, ?>) get(graph, "rows")).get(s[1]), "deviceCombo")).getSelectedItem()
                + "] its points " + beforeQ + " -> " + s[1].buffer().size() + " (last is a gap: " + Double.isNaN(s[1].buffer().value(s[1].buffer().size() - 1)) + ")"
                + "; X4 points " + before + " -> " + s[0].buffer().size());
        // Closing the X4's tab withdraws its feed too.
        int index = pane.indexOfComponent(t[0]);
        JButton x = Harness.find((Container) pane.getTabComponentAt(index), JButton.class);
        SwingUtilities.invokeAndWait(x::doClick);
        Thread.sleep(500);
        System.out.println("HARNESS X4 tab closed: feeds [" + feeds() + "] add enabled=" + ((JButton) get(graph, "addSeriesButton")).isEnabled());
        System.exit(0);
    }
    static Object get(Object o, String field) { try { return Harness.get(o, field); } catch (Exception e) { throw new RuntimeException(e); } }
}
