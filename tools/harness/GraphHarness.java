import com.imet.graph.DataFeed;
import com.imet.graph.DataFeeds;
import com.imet.graph.GraphPanel;
import com.imet.graph.GraphSeries;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/* The Graph tab on made-up devices: two feeds registered the way a Data
   screen registers its own, with two hours of history and then live
   points. No serial ports, so every case here is repeatable. Uses
   Harness's helpers. args: <output folder> */
public class GraphHarness {
    static DataFeed x4, xq2;
    static JFrame frame;
    static GraphPanel graph;
    static String out;

    static void edt(Runnable r) throws Exception { SwingUtilities.invokeAndWait(r); }

    /* One made-up reading of each device at a time. */
    static void publish(long t) {
        double h = (t % 86_400_000L) / 3_600_000.0;
        boolean dropout = (t / 1000) % 1800 > 1770;   // half a minute of 9999 every half hour
        x4.publish(t, new double[] {
                dropout ? Double.NaN : 991 + 3 * Math.sin(h * 2.1) + 0.05 * Math.sin(t / 900.0),
                27.4 + 2.2 * Math.sin(h * 3.0) + 0.04 * Math.sin(t / 700.0),
                16 + 6 * Math.cos(h * 1.3),
                0.02 + 0.3 * Math.abs(Math.sin(h * 5)),
        });
        if ((t / 1000) % 2 == 0) {                    // every other second, and 300 ms later
            xq2.publish(t + 300, new double[] {
                    990.4 + 3 * Math.sin(h * 2.1),
                    26.1 + 2.0 * Math.sin(h * 3.0 - 0.2) + 0.03 * Math.sin(t / 500.0),
                    250 + 2500 * Math.pow(Math.abs(Math.sin(h * 0.9)), 3),
            });
        }
    }

    static void shot(String name) throws Exception {
        Thread.sleep(700);
        Harness.shot(frame.getContentPane(), out + "/graph-" + name + ".png");
        System.out.println("HARNESS shot " + name + " status=[" + status() + "] axes: " + axes());
    }
    static String status() throws Exception { return ((JLabel) Harness.get(graph, "statusLabel")).getText(); }
    static String axes() throws Exception {
        Object chart = Harness.get(graph, "chart");
        StringBuilder sb = new StringBuilder();
        for (String a : new String[] {"xAxis", "leftAxis", "rightAxis"}) {
            Object s = Harness.get(chart, a);
            sb.append(a).append('=').append(Harness.get(s, "min")).append("..").append(Harness.get(s, "max"))
              .append(Boolean.TRUE.equals(Harness.get(s, "auto")) ? " (fit)" : " (fixed)").append("  ");
        }
        return sb.toString();
    }
    static Component chartPanel() throws Exception { return (Component) invoke(Harness.get(graph, "chart"), "panel"); }
    static void mouse(int id, int x, int y, int mods) throws Exception {
        Component c = chartPanel();
        edt(() -> c.dispatchEvent(new MouseEvent(c, id, System.currentTimeMillis(), mods, x, y, 1, false, MouseEvent.BUTTON1)));
    }
    static void drag(int x0, int y0, int x1, int y1, int mods) throws Exception {
        mouse(MouseEvent.MOUSE_PRESSED, x0, y0, mods | MouseEvent.BUTTON1_DOWN_MASK);
        for (int i = 1; i <= 5; i++)
            mouse(MouseEvent.MOUSE_DRAGGED, x0 + (x1 - x0) * i / 5, y0 + (y1 - y0) * i / 5, mods | MouseEvent.BUTTON1_DOWN_MASK);
        mouse(MouseEvent.MOUSE_RELEASED, x1, y1, mods);
    }

    public static void main(String[] a) throws Exception {
        out = a[0];
        com.imet.App.main(new String[0]);
        for (int i = 0; i < 100 && frame == null; i++) {
            Thread.sleep(100);
            for (Frame f : Frame.getFrames()) if (f instanceof JFrame j && f.isVisible()) frame = j;
        }
        JTabbedPane pane = Harness.find(frame.getContentPane(), JTabbedPane.class);
        edt(() -> { frame.setSize(1500, 950); try { Harness.call(frame, "addGraphTab"); } catch (Exception e) { throw new RuntimeException(e); } });
        graph = Harness.find(frame.getContentPane(), GraphPanel.class);
        System.out.println("HARNESS graph tab title=[" + pane.getTitleAt(pane.indexOfComponent(graph)) + "] tabs=" + pane.getTabCount()
                + " add enabled=" + ((JButton) Harness.get(graph, "addSeriesButton")).isEnabled()
                + " hint=[" + ((JLabel) Harness.get(graph, "seriesHint")).getText() + "]");
        shot("0-empty");

        x4 = new DataFeed("X4 923812", List.of(
                new DataFeed.Channel("board.9", "Pressure", "hPa"), new DataFeed.Channel("board.10", "Pressure Temp", "°C"),
                new DataFeed.Channel("board.11", "Humidity", "%"), new DataFeed.Channel("board.18", "Ground Speed", "m/s")));
        xq2 = new DataFeed("XQ2 65777", List.of(
                new DataFeed.Channel("pressure", "Pressure", "mB"), new DataFeed.Channel("temperature", "Air Temp", "°C"),
                new DataFeed.Channel("altitude", "Altitude ASL", "m")));
        edt(() -> { DataFeeds.add(x4); DataFeeds.add(xq2); });

        GraphSeries[] s = new GraphSeries[4];
        edt(() -> { s[0] = graph.addSeries("X4 923812", "board.10"); s[1] = graph.addSeries("XQ2 65777", "temperature"); });
        long now = System.currentTimeMillis();
        long t0 = System.currentTimeMillis();
        edt(() -> { for (long t = now - 2 * 3_600_000L; t < now; t += 1000) publish(t); });
        System.out.println("HARNESS 2 h of history in " + (System.currentTimeMillis() - t0) + " ms; points=" + s[0].buffer().size() + "," + s[1].buffer().size());
        Timer live = new Timer(1000, e -> publish(System.currentTimeMillis()));
        live.start();

        shot("1-two-devices-15min");
        edt(() -> ((JComboBox<?>) get("windowCombo")).setSelectedItem("Everything"));
        shot("2-everything");

        // A third series with other units, on the right axis.
        edt(() -> { s[2] = graph.addSeries("X4 923812", "board.9"); });
        edt(() -> { try { ((JComboBox<?>) Harness.get(((java.util.Map<?, ?>) get("rows")).get(s[2]), "axisCombo")).setSelectedIndex(1); } catch (Exception e) { throw new RuntimeException(e); } });
        shot("3-right-axis");

        // Zoom: a box, then the wheel, then a move.
        Rectangle b = chartPanel().getBounds();
        drag(b.width / 3, b.height / 4, b.width * 2 / 3, b.height * 2 / 3, 0);
        shot("4-box-zoom");
        Component cp = chartPanel();
        edt(() -> cp.dispatchEvent(new MouseWheelEvent(cp, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0, b.width / 2, b.height / 2, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, -1)));
        System.out.println("HARNESS after wheel in: " + axes());
        drag(b.width / 2, b.height / 2, b.width / 2 + 60, b.height / 2 + 40, MouseEvent.CTRL_DOWN_MASK);
        System.out.println("HARNESS after ctrl-drag: " + axes());
        shot("5-zoom-wheel-move");
        edt(graph::resetView);
        System.out.println("HARNESS after reset: " + axes());

        // Fixed limits typed in, then a logarithmic axis.
        Object left = get("leftControls");
        edt(() -> { try {
            ((JTextField) Harness.get(left, "minField")).setText("20"); ((JTextField) Harness.get(left, "maxField")).setText("35");
            ((JTextField) Harness.get(left, "maxField")).postActionEvent();
        } catch (Exception e) { throw new RuntimeException(e); } });
        System.out.println("HARNESS typed 20/35: " + axes());
        edt(() -> { try {
            ((JTextField) Harness.get(left, "minField")).setText("40"); ((JTextField) Harness.get(left, "maxField")).postActionEvent();
        } catch (Exception e) { throw new RuntimeException(e); } });
        System.out.println("HARNESS typed 40/35: status=[" + status() + "] " + axes());
        edt(graph::resetView);
        edt(() -> { for (GraphSeries x : graph.series()) if (x != s[0]) try { invoke(graph, "removeSeries", x); } catch (Exception e) { throw new RuntimeException(e); } });
        edt(() -> { s[3] = graph.addSeries("XQ2 65777", "altitude"); });
        edt(() -> { try { ((JCheckBox) Harness.get(get("leftControls"), "logBox")).doClick(); } catch (Exception e) { throw new RuntimeException(e); } });
        shot("6-log");
        edt(() -> { try { ((JCheckBox) Harness.get(get("leftControls"), "logBox")).doClick(); } catch (Exception e) { throw new RuntimeException(e); } });

        // One series against another, across the two devices.
        edt(() -> { try { invoke(graph, "removeSeries", s[3]); } catch (Exception e) { throw new RuntimeException(e); } });
        edt(() -> { s[1] = graph.addSeries("XQ2 65777", "temperature"); graph.setXSeries(s[0]); });
        edt(() -> { try { ((JComboBox<?>) Harness.get(((java.util.Map<?, ?>) get("rows")).get(s[1]), "styleCombo")).setSelectedIndex(1); } catch (Exception e) { throw new RuntimeException(e); } });
        Thread.sleep(9000); // the series just added needs some points
        shot("7-scatter");
        edt(() -> graph.setXSeries(null));

        // Saving.
        Path jpg = Path.of(out, "graph-saved.jpg"), png = Path.of(out, "graph-saved.png"), csv = Path.of(out, "graph-saved.csv");
        edt(() -> graph.saveImage(jpg));
        System.out.println("HARNESS saved jpg " + Files.size(jpg) + " bytes status=[" + status() + "]");
        edt(() -> graph.saveImage(png));
        java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(jpg.toFile());
        System.out.println("HARNESS jpg is " + img.getWidth() + "x" + img.getHeight() + "; png " + Files.size(png) + " bytes; chart on screen " + b.width + "x" + b.height);
        edt(() -> graph.saveData(csv));
        List<String> lines = Files.readAllLines(csv);
        System.out.println("HARNESS csv status=[" + status() + "] lines=" + lines.size());
        System.out.println("HARNESS csv header=[" + lines.get(0) + "]");
        System.out.println("HARNESS csv row 1=[" + lines.get(1) + "] row 2=[" + lines.get(2) + "] last=[" + lines.get(lines.size() - 1) + "]");

        // Memory: a size that fits, then one that can't (run with a small -Xmx).
        boolean[] ok = new boolean[1];
        edt(() -> ok[0] = graph.setCapacity(500_000));
        System.out.println("HARNESS 500,000 points: taken=" + ok[0] + " status=[" + status() + "] kept=" + s[0].buffer().size() + " of " + s[0].buffer().capacity()
                + " note=[" + ((JLabel) get("memoryNote")).getText() + "]");
        edt(() -> ok[0] = graph.setCapacity(100_000_000));
        System.out.println("HARNESS 100,000,000 points: taken=" + ok[0] + " status=[" + status() + "] still " + s[0].buffer().capacity() + " with " + s[0].buffer().size() + " points");
        shot("8-memory-refused");

        // Two days at one point a second: how long a redraw takes.
        edt(() -> ok[0] = graph.setCapacity(200_000));
        long n2 = System.currentTimeMillis();
        live.stop();
        edt(() -> { for (GraphSeries g : graph.series()) g.buffer().clear(); for (long t = n2 - 48 * 3_600_000L; t < n2 - 2000; t += 1000) publish(t); });
        live.start();
        edt(() -> ((JComboBox<?>) get("windowCombo")).setSelectedItem("Last 48 hours"));
        long r0 = System.nanoTime();
        edt(() -> { try { invoke(graph, "refresh"); chartPanel().paint(new java.awt.image.BufferedImage(1200, 800, 1).getGraphics()); } catch (Exception e) { throw new RuntimeException(e); } });
        System.out.println("HARNESS 48 h, " + s[0].buffer().size() + " points a series: refresh and paint " + (System.nanoTime() - r0) / 1_000_000 + " ms");
        shot("9-two-days");

        // A device disconnects: its series stays, and says so.
        edt(() -> DataFeeds.remove(xq2));
        System.out.println("HARNESS XQ2 gone: device menu shows [" + ((JComboBox<?>) Harness.get(((java.util.Map<?, ?>) get("rows")).get(s[1]), "deviceCombo")).getSelectedItem() + "]");
        // Closing the tab lets go of the feeds.
        int index = pane.indexOfComponent(graph);
        JButton x = Harness.find((Container) pane.getTabComponentAt(index), JButton.class);
        edt(x::doClick);
        System.out.println("HARNESS graph tab closed: tabs=" + pane.getTabCount() + " series left=" + graph.series().size());
        System.exit(0);
    }
    static Object invoke(Object o, String name, Object... args) throws Exception {
        for (java.lang.reflect.Method m : o.getClass().getDeclaredMethods())
            if (m.getName().equals(name) && m.getParameterCount() == args.length) { m.setAccessible(true); return m.invoke(o, args); }
        throw new NoSuchMethodException(name);
    }
    static Object get(String field) { try { return Harness.get(graph, field); } catch (Exception e) { throw new RuntimeException(e); } }
}
