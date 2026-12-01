import javax.swing.*;
import java.awt.*;
import java.util.*;

/* Connects a tab to an XQ2 (tools/fake_xq2.py) and prints what the
   screens show. Uses Harness's helpers. args: <port> <output dir> */
public class XQ2Tab {
    public static void main(String[] a) throws Exception {
        String port = a[0], out = a[1];
        com.imet.App.main(new String[0]);
        JFrame frame = null;
        for (int i = 0; i < 100 && frame == null; i++) {
            Thread.sleep(100);
            for (Frame f : Frame.getFrames()) if (f instanceof JFrame j && f.isVisible()) frame = j;
        }
        for (int i = 0; i < 100 && com.imet.plugin.Loader.GetPluginX4() == null; i++) Thread.sleep(100);
        final JFrame fr = frame;
        com.imet.ui.views.HardwarePanel hw = Harness.find(frame.getContentPane(), com.imet.ui.views.HardwarePanel.class);
        com.imet.ui.TabContentPanel tab = (com.imet.ui.TabContentPanel) SwingUtilities.getAncestorOfClass(com.imet.ui.TabContentPanel.class, hw);
        JLabel activity = (JLabel) Harness.get(Harness.get(fr, "activityBar"), "label");
        Set<String> sent = Collections.synchronizedSet(new LinkedHashSet<>());
        Thread watcher = new Thread(() -> { while (true) { sent.add(activity.getText()); try { Thread.sleep(3); } catch (InterruptedException e) { return; } } });
        watcher.setDaemon(true); watcher.start();
        JButton connect = (JButton) Harness.get(hw, "xq2ConnectButton");
        SwingUtilities.invokeAndWait(() -> { try {
            fr.setSize(1500, 950);
            java.lang.reflect.Field m = fr.getClass().getDeclaredField("manufacturingEnabled"); m.setAccessible(true); m.set(fr, true);
            Harness.call(fr, "onManufacturingToggled");
            ButtonGroup g = (ButtonGroup) Harness.get(hw, "productGroup");
            for (AbstractButton b : Collections.list(g.getElements())) if (b.getText().equals("IMet-XQ2")) b.doClick();
            @SuppressWarnings("unchecked") JComboBox<String> combo = (JComboBox<String>) Harness.get(hw, "xq2ComPortCombo");
            combo.addItem(port); combo.setSelectedItem(port);
            connect.doClick();
        } catch (Exception e) { throw new RuntimeException(e); } });
        long t0 = System.currentTimeMillis();
        Thread.sleep(100);
        Harness.waitFor(connect::isEnabled, 30000);
        Thread.sleep(300);
        System.out.println("HARNESS XQ2 connect took ~" + (System.currentTimeMillis() - t0) + " ms; button=[" + connect.getText() + "]");
        Harness.dialogs();
        Harness.shot(fr.getContentPane(), out + "/xq2-hardware.png");
        SwingUtilities.invokeAndWait(() -> tab.showView("Data"));
        Thread.sleep(300);
        java.util.List<String> texts = new ArrayList<>();
        Harness.texts(Harness.find(tab, com.imet.ui.views.XQ2DataPanel.class), texts);
        System.out.println("HARNESS XQ2 data screen " + texts);
        System.out.println("HARNESS XQ2 activity " + sent);
        Harness.shot(fr.getContentPane(), out + "/xq2-data.png");
        SwingUtilities.invokeAndWait(connect::doClick);
        texts.clear();
        Harness.texts(Harness.find(tab, com.imet.ui.views.XQ2DataPanel.class), texts);
        System.out.println("HARNESS XQ2 after disconnect button=[" + connect.getText() + "] data screen " + texts);
        // A port with nothing on it that answers must be refused.
        SwingUtilities.invokeAndWait(() -> { try {
            @SuppressWarnings("unchecked") JComboBox<String> combo = (JComboBox<String>) Harness.get(hw, "xq2ComPortCombo");
            combo.addItem("/dev/null"); combo.setSelectedItem("/dev/null");
            connect.doClick();
        } catch (Exception e) { throw new RuntimeException(e); } });
        Thread.sleep(100);
        Harness.waitFor(connect::isEnabled, 30000);
        Thread.sleep(300);
        System.out.println("HARNESS XQ2 bad port button=[" + connect.getText() + "]");
        Harness.dialogs();
        System.exit(0);
    }
}
