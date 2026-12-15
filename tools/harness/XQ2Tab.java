import javax.swing.*;
import java.awt.*;
import java.util.*;

/* Connects a tab to an XQ2 (tools/fake_xq2.py) and prints what the
   screens show. Uses Harness's helpers. args: <port> <output dir> */
public class XQ2Tab {
    static String text(Object dp, String field) throws Exception {
        return ((javax.swing.text.JTextComponent) Harness.get(dp, field)).getText();
    }
    static String screen(Object dp) throws Exception {
        StringBuilder sb = new StringBuilder("status=[" + ((JLabel) Harness.get(dp, "statusLabel")).getText() + "]");
        sb.append(" config: srn=").append(text(dp, "serialField")).append(" interval=").append(((JSpinner) Harness.get(dp, "intervalSpinner")).getValue())
          .append(" logging=").append(((JComboBox<?>) Harness.get(dp, "loggingCombo")).getSelectedItem()).append(" chb=").append(((JSpinner) Harness.get(dp, "humidityOffsetSpinner")).getValue())
          .append(" stream=").append(((JToggleButton) Harness.get(dp, "streamToggle")).isSelected()).append(" st=[");
        for (JTextField f : (JTextField[]) Harness.get(dp, "coefficientFields")) sb.append(f.getText()).append(' ');
        sb.append("] data: serial=").append(text(dp, "serialDisplay")).append(" [");
        for (JTextField f : (JTextField[]) Harness.get(dp, "dataFields")) sb.append(f.getText()).append('|');
        sb.append("] memory: ").append(text(dp, "memoryUsageField")).append("% ").append(text(dp, "packetCountField")).append(" packets");
        return sb.toString();
    }
    static void click(Object dp, String button) throws Exception {
        JButton b = (JButton) Harness.get(dp, button);
        JButton configure = (JButton) Harness.get(dp, "configureButton");
        SwingUtilities.invokeAndWait(b::doClick);
        Thread.sleep(150);
        Harness.waitFor(configure::isEnabled, 150000);
        Thread.sleep(200);
    }
    /* Configure XQ2, Restart XQ2, Get From Memory and Erase Memory. */
    static void actions(Object dp, String out) throws Exception {
        JLabel status = (JLabel) Harness.get(dp, "statusLabel");
        // A mistake first: nothing may be sent.
        SwingUtilities.invokeAndWait(() -> { try {
            ((JTextField) Harness.get(dp, "serialField")).setText("123456789");
        } catch (Exception e) { throw new RuntimeException(e); } });
        click(dp, "configureButton");
        System.out.println("HARNESS XQ2 configure with a 9 digit serial: status=[" + status.getText() + "]");
        SwingUtilities.invokeAndWait(() -> { try {
            ((JTextField) Harness.get(dp, "serialField")).setText("112804");
            ((JSpinner) Harness.get(dp, "intervalSpinner")).setValue(2);
            ((JComboBox<?>) Harness.get(dp, "loggingCombo")).setSelectedItem("GPS Only");
            ((JSpinner) Harness.get(dp, "humidityOffsetSpinner")).setValue(-1.5);
            ((JTextField[]) Harness.get(dp, "coefficientFields"))[0].setText("+9.05774591E-004");
        } catch (Exception e) { throw new RuntimeException(e); } });
        click(dp, "configureButton");
        System.out.println("HARNESS XQ2 after configure " + screen(dp));
        // Back to no offset: the XQ2 takes zero only as "0".
        SwingUtilities.invokeAndWait(() -> { try {
            ((JSpinner) Harness.get(dp, "humidityOffsetSpinner")).setValue(0.0);
            ((JSpinner) Harness.get(dp, "intervalSpinner")).setValue(1);
            ((JToggleButton) Harness.get(dp, "streamToggle")).setSelected(false);
        } catch (Exception e) { throw new RuntimeException(e); } });
        click(dp, "configureButton");
        Thread.sleep(2500);
        System.out.println("HARNESS XQ2 after zero offset and stream off " + screen(dp));
        // Configuring again with nothing changed must send nothing.
        click(dp, "configureButton");
        click(dp, "restartButton");
        Thread.sleep(1500);
        System.out.println("HARNESS XQ2 after restart " + screen(dp));

        JButton get = (JButton) Harness.get(dp, "getFromMemoryButton");
        JProgressBar bar = (JProgressBar) Harness.get(dp, "memoryProgress");
        java.io.File file = new java.io.File(out, "xq2-memory.csv");
        file.delete();
        Harness.clickAndChoose(get, file);
        Thread.sleep(300);
        boolean shown = bar.isVisible(); String during = get.getText();
        Harness.waitFor(() -> get.getText().equals("Get From Memory") && ((JButton) Harness.get(dp, "configureButton")).isEnabled(), 120000);
        Thread.sleep(1500);
        java.util.List<String> rows = file.exists() ? java.nio.file.Files.readAllLines(file.toPath()) : java.util.List.of();
        System.out.println("HARNESS XQ2 memory read: button during=[" + during + "] bar shown=" + shown + " status=[" + status.getText() + "] rows=" + rows.size());
        for (int i = 0; i < Math.min(3, rows.size()); i++) System.out.println("HARNESS XQ2 csv | " + rows.get(i));
        if (!rows.isEmpty()) System.out.println("HARNESS XQ2 csv | ... " + rows.get(rows.size() - 1));
        System.out.println("HARNESS XQ2 after memory read " + screen(dp));

        JButton erase = (JButton) Harness.get(dp, "eraseButton");
        System.out.println("HARNESS XQ2 erase button visible=" + erase.isVisible());
        SwingUtilities.invokeLater(erase::doClick);
        JOptionPane pane = Harness.inDialog(JOptionPane.class);
        if (pane != null) {
            System.out.println("HARNESS XQ2 erase asks [" + pane.getMessage() + "]");
            SwingUtilities.invokeAndWait(() -> pane.setValue(JOptionPane.OK_OPTION));
            Thread.sleep(300);
            Harness.waitFor(() -> ((JButton) Harness.get(dp, "configureButton")).isEnabled(), 150000);
            Thread.sleep(800);
            System.out.println("HARNESS XQ2 after erase " + screen(dp));
        }
    }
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
            for (AbstractButton b : Collections.list(g.getElements())) if (b.getText().equals("iMet-XQ2")) b.doClick();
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
        Object dp = Harness.find(tab, com.imet.ui.views.XQ2DataPanel.class);
        Thread.sleep(2500);   // a data line or two, and the memory figures
        System.out.println("HARNESS XQ2 screen " + screen(dp));
        String term = ((javax.swing.JTextArea) Harness.get(Harness.get(dp, "terminal"), "area")).getText();
        String[] termLines = term.split("\n");
        System.out.println("HARNESS XQ2 terminal shown=" + ((JComponent) Harness.get(dp, "terminalSection")).isVisible() + " lines=" + termLines.length + " last=[" + termLines[termLines.length - 1] + "]");
        SwingUtilities.invokeAndWait(() -> { try { java.lang.reflect.Field m = fr.getClass().getDeclaredField("manufacturingEnabled"); m.setAccessible(true); m.set(fr, false); Harness.call(fr, "onManufacturingToggled"); } catch (Exception e) { throw new RuntimeException(e); } });
        System.out.println("HARNESS XQ2 terminal shown with manufacturing off=" + ((JComponent) Harness.get(dp, "terminalSection")).isVisible());
        SwingUtilities.invokeAndWait(() -> { try { java.lang.reflect.Field m = fr.getClass().getDeclaredField("manufacturingEnabled"); m.setAccessible(true); m.set(fr, true); Harness.call(fr, "onManufacturingToggled"); } catch (Exception e) { throw new RuntimeException(e); } });
        String cal = System.getenv("CAL");
        if (cal != null) {
            Harness.clickAndChoose(Harness.button((Container) dp, "Load Coefficients From File"), new java.io.File(cal));
            System.out.println("HARNESS XQ2 after loading coefficients " + screen(dp));
        }
        if (System.getenv("UNPLUG") != null) {
            // Kill the fake XQ2, as close as a pseudo-terminal gets to a
            // cable being pulled out, and see what is shown.
            new ProcessBuilder("kill", System.getenv("FAKEPID")).start().waitFor();
            Thread.sleep(3000);
            System.out.println("HARNESS XQ2 unplugged, 3 s on: button=[" + connect.getText() + "] " + screen(dp));
            if (connect.getText().equals("Disconnect")) {
                // Not noticed while idle; an action must notice it.
                SwingUtilities.invokeAndWait(Harness.button((Container) dp, "Configure XQ2")::doClick);
                Thread.sleep(4000);
                System.out.println("HARNESS XQ2 unplugged, after Configure XQ2: button=[" + connect.getText() + "] " + screen(dp));
            }
            Harness.dialogs();
            System.exit(0);
        }
        actions(dp, out);
        java.util.List<String> texts = new ArrayList<>();
        System.out.println("HARNESS XQ2 activity " + sent);
        Harness.shot(fr.getContentPane(), out + "/xq2-data.png");
        SwingUtilities.invokeAndWait(connect::doClick);
        System.out.println("HARNESS XQ2 after disconnect button=[" + connect.getText() + "] " + screen(dp));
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
