import jssc.SerialPort;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/*
 * The second XQ2 capture: what the first one (CaptureXQ2.java) left
 * alone because it changes the device. It records how a real XQ2 takes
 * settings, saves them, restarts and erases, so that Configure, Restart
 * and Get From Memory can be written against the device.
 *
 * UNLIKE THE FIRST CAPTURE, THIS ONE CHANGES THE XQ2. It:
 *   - changes the data interval, logging mode, humidity offset, serial
 *     number and thermistor coefficients, and puts each back as it found
 *     it;
 *   - restarts the XQ2 several times (/RST);
 *   - saves the configuration (/SAV), the last time with everything back
 *     as found;
 *   - in its last part, ERASES THE MEMORY (/ERA). It asks first; answer
 *     "skip" to keep the memory.
 * If it is interrupted, run it again: it restores what it read at its
 * own start, so note the "as found" lines at the top of the first log.
 *
 * Close iMet-XI and any terminal first, then, from the repo root after a
 * build:
 *
 *   java -cp distribution/target/xi-work/xi-app.jar tools/CaptureXQ2Settings.java /dev/ttyUSB0
 *
 * It takes about ten minutes. Output goes to a new folder,
 * xq2-settings-<date>-<time>, in the current directory. Send back the
 * whole folder.
 */
public class CaptureXQ2Settings {

    private static final long REPLY_WINDOW_MS = 1500;

    private static SerialPort port;
    private static PrintWriter log;
    private static long startNs;
    private static final BufferedReader keyboard =
            new BufferedReader(new InputStreamReader(System.in));

    /** The settings as found, by command key (SRN, DRR, ...). */
    private static final Map<String, String> found = new LinkedHashMap<>();
    private static boolean saved;

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: CaptureXQ2Settings <port>");
            System.exit(2);
        }
        port = new SerialPort(args[0]);
        try {
            port.openPort();
        } catch (jssc.SerialPortException e) {
            System.err.println("Could not open " + args[0] + ": " + e.getExceptionType());
            System.err.println("Serial ports on this computer: "
                    + String.join(", ", jssc.SerialPortList.getPortNames()));
            System.exit(1);
        }
        port.setParams(SerialPort.BAUDRATE_57600, SerialPort.DATABITS_8,
                SerialPort.STOPBITS_1, SerialPort.PARITY_NONE);
        port.setFlowControlMode(SerialPort.FLOWCONTROL_NONE);

        Path dir = Path.of("xq2-settings-" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(dir);
        log = new PrintWriter(Files.newBufferedWriter(dir.resolve("capture.log"),
                StandardCharsets.UTF_8), true);
        startNs = System.nanoTime();
        note("CaptureXQ2Settings on " + args[0] + ", " + LocalDateTime.now());

        boolean wasStreaming = true;
        try {
            section("0. As found");
            wasStreaming = listen(3000).length > 0;
            note("as found: " + (wasStreaming ? "streaming" : "silent"));
            // Opening the port can leave stray bytes in front of the first
            // command, which the XQ2 then refuses (ERR01). An empty line
            // ends them; what it is answered with is worth seeing too.
            ask("");
            for (String key : new String[]{"SRN", "DRR", "FMO", "CHB", "ST0", "ST1", "ST2", "ST3"}) {
                String value = null;
                for (int attempt = 0; attempt < 3 && value == null; attempt++) {
                    value = value(ask("/" + key + "?"), key + "=");
                }
                if (value == null) {
                    note("no answer to /" + key + "?; stopping, nothing was changed");
                    System.out.println("The XQ2 did not answer /" + key + "? after three tries. "
                            + "Nothing was changed. Send back capture.log from the new folder.");
                    found.clear();
                    return;
                }
                found.put(key, value);
            }
            note("as found: " + found);
            ask("/CNT?");
            ask("/MEM?");

            if (!confirm("This changes the XQ2's settings and puts each back, restarts it "
                    + "several times, and saves its configuration. As found: " + found + ".")) {
                note("declined; nothing was changed");
                found.clear(); // nothing to put back
                return;
            }
            ask("/STA");

            // ── 1. Coefficients ──
            section("1. Coefficient formats (/ST0), each followed by /ST0?");
            double st0 = Double.parseDouble(found.get("ST0"));
            String[] forms = {
                    found.get("ST0"),                                   // as the device prints it
                    String.format("%+.8E", st0),                        // what the plugin sends
                    String.format("%+.8E", st0).replace("E-0", "E-00")  // as in a calibration file
                            .replace("E+0", "E+00"),
                    String.format("%.6e", st0),                         // no plus sign
                    new java.math.BigDecimal(st0).round(new java.math.MathContext(7))
                            .toPlainString(),                           // not scientific
            };
            for (String form : forms) {
                ask("/ST0=" + form);
                ask("/ST0?");
            }
            note("precision: nine digits in, how many out?");
            ask("/ST0=+1.23456789E-03");
            ask("/ST0?");
            ask("/ST0=abc");
            ask("/ST0?");
            ask("/ST0=" + found.get("ST0"));
            ask("/ST0?");

            // ── 2. Humidity offset ──
            section("2. Humidity offset (/CHB): formats, and its effect on the humidity sent");
            listen(3500);
            for (String form : new String[]{"+500", "500", "-500", "5", "+5000", "abc"}) {
                ask("/CHB=" + form);
                ask("/CHB?");
                listen(3500); // data lines, to see what the humidity does
            }
            ask("/CHB=" + found.get("CHB"));
            ask("/CHB?");
            listen(2500);

            // ── 3. Data interval ──
            section("3. Data interval (/DRR): formats and limits");
            for (String form : new String[]{"2", "0003", "0", "abc", "9999", "10000", "65536", "-1"}) {
                ask("/DRR=" + form);
                ask("/DRR?");
            }
            note("at 3 s: how do the data lines come?");
            ask("/DRR=0003");
            listen(10000);
            ask("/DRR=" + found.get("DRR"));
            ask("/DRR?");

            // ── 4. Logging mode and serial number ──
            section("4. Logging mode (/FMO) and serial number (/SRN): formats and limits");
            for (String form : new String[]{"0", "1", "3", "02", "abc"}) {
                ask("/FMO=" + form);
                ask("/FMO?");
            }
            ask("/FMO=" + found.get("FMO"));
            ask("/FMO?");
            String unpadded = String.valueOf(Long.parseLong(found.get("SRN")));
            for (String form : new String[]{unpadded, "123456789", "4294967295", "4294967296",
                    "-1", "abc"}) {
                ask("/SRN=" + form);
                ask("/SRN?");
            }
            ask("/SRN=" + found.get("SRN"));
            ask("/SRN?");

            // ── 5. Commands the wrong way round ──
            section("5. Commands used the wrong way");
            for (String command : new String[]{"/SRN", "/MEM=5", "/CNT=5", "/STA?", "/SAV?",
                    "/FMO=", "/DRR="}) {
                ask(command);
            }
            ask("/FMO?");
            ask("/DRR?");

            // ── 6. Restart and save ──
            section("6a. Restart without saving: is a changed setting kept?");
            ask("/DRR=0004");
            ask("/STP");
            restart();
            ask("/DRR?");
            section("6b. Save, then restart: is it kept now? Is the stream's state?");
            ask("/DRR=0004");
            ask("/STP");
            listen(1500);
            saved = true;
            long t = send("/SAV");
            listen(5000, t);
            restart();
            ask("/DRR?");

            section("6c. Back as found, and saved");
            restoreAll(wasStreaming);

            // ── 7. Erase ──
            section("7. Erasing the memory (/ERA)");
            ask("/CNT?");
            ask("/MEM?");
            if (confirm("Part 7 ERASES THE XQ2'S MEMORY (/ERA). The manual says this takes "
                    + "up to a minute. Then it watches the memory fill for two and a half "
                    + "minutes and reads it back.")) {
                long sent = send("/ERA");
                // Does the XQ2 answer anything else while it erases?
                for (int i = 0; i < 9; i++) {
                    listen(10000, sent);
                    long q = send("/CNT?");
                    listen(1000, q);
                }
                section("7b. Filling again: /CNT? and /MEM? every 10 s for 150 s");
                ask("/FMO=2");
                for (int i = 0; i < 15; i++) {
                    listen(8500);
                    ask("/CNT?");
                    ask("/MEM?");
                }
                section("7c. Reading the memory while the stream is on");
                ask("/STA");
                listen(2500);
                long rdb = send("/RDB");
                byte[] binary = listen(12000, rdb);
                Files.write(dir.resolve("rdb-streaming.bin"), binary);
                note("/RDB while streaming: " + binary.length + " bytes in 12 s");
                long rda = send("/RDA");
                byte[] text = listen(15000, rda);
                Files.write(dir.resolve("rda-streaming.txt"), text);
                note("/RDA while streaming: " + text.length + " bytes in 15 s");
                ask("/CNT?");
                ask("/FMO=" + found.get("FMO"));
            } else {
                note("erase skipped");
            }
        } finally {
            try {
                section("8. Making sure everything is back as found");
                if (!found.isEmpty()) {
                    restoreAll(wasStreaming);
                }
            } catch (Exception e) {
                note("COULD NOT RESTORE: " + e + ". As found: " + found);
                System.out.println("Could not restore the settings. As found: " + found);
            }
            port.closePort();
            log.close();
        }
        System.out.println();
        System.out.println("Done. Send back the folder " + dir.toAbsolutePath());
    }

    /** Puts every setting back as found, saves if this run has saved, and reports. */
    private static void restoreAll(boolean streaming) throws Exception {
        for (Map.Entry<String, String> setting : found.entrySet()) {
            ask("/" + setting.getKey() + "=" + setting.getValue());
        }
        ask(streaming ? "/STA" : "/STP");
        if (saved) {
            long t = send("/SAV");
            listen(5000, t);
        }
        StringBuilder now = new StringBuilder();
        boolean same = true;
        for (Map.Entry<String, String> setting : found.entrySet()) {
            String value = value(ask("/" + setting.getKey() + "?"), setting.getKey() + "=");
            now.append(setting.getKey()).append('=').append(value).append(' ');
            same &= setting.getValue().equals(value);
        }
        note("now: " + now + (same ? "-- all as found" : "-- NOT AS FOUND: " + found));
        System.out.println(same ? "   settings are as found"
                : "   SETTINGS DIFFER FROM AS FOUND; see the end of capture.log");
    }

    /** Sends /RST and records the next 12 s: how the XQ2 comes back. */
    private static void restart() throws Exception {
        long sent = send("/RST");
        byte[] after = listen(12000, sent);
        note("12 s after /RST: " + after.length + " bytes");
        ask("/SRN?");
    }

    // ── Sending and listening ───────────────────────────────────────────

    private static String ask(String command) throws Exception {
        long sent = send(command);
        return new String(listen(REPLY_WINDOW_MS, sent), StandardCharsets.ISO_8859_1);
    }

    private static long send(String command) throws Exception {
        byte[] bytes = (command + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
        port.writeBytes(bytes);
        long now = System.nanoTime();
        line("TX", bytes, "");
        return now;
    }

    private static byte[] listen(long ms) throws Exception {
        return listen(ms, -1);
    }

    private static byte[] listen(long ms, long sentNs) throws Exception {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        long end = System.nanoTime() + ms * 1_000_000;
        while (System.nanoTime() < end) {
            byte[] chunk = port.readBytes();
            if (chunk != null && chunk.length > 0) {
                String after = (sentNs < 0) ? ""
                        : " (+" + (System.nanoTime() - sentNs) / 1_000_000 + " ms)";
                line("RX", chunk, after);
                all.write(chunk);
            } else {
                Thread.sleep(5);
            }
        }
        return all.toByteArray();
    }

    private static boolean confirm(String what) throws Exception {
        System.out.println();
        System.out.println(what);
        System.out.print("Press Enter to go ahead, or type skip and press Enter: ");
        String answer = keyboard.readLine();
        // No answer at all (the terminal went away) is not a yes.
        boolean go = answer != null && !answer.trim().equalsIgnoreCase("skip");
        note("asked: " + what + " -> " + (go ? "go ahead" : "skip"));
        return go;
    }

    private static String value(String reply, String prefix) {
        for (String line : reply.split("[\r\n]+")) {
            String trimmed = line.trim();
            if (trimmed.toUpperCase().startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    // ── The log ─────────────────────────────────────────────────────────

    private static String time() {
        return String.format("[%9.3f]", (System.nanoTime() - startNs) / 1e9);
    }

    private static void section(String title) {
        log.println();
        log.println("==== " + title + " ====");
        System.out.println(title);
    }

    private static void note(String text) {
        log.println(time() + " -- " + text);
    }

    private static void line(String direction, byte[] data, String suffix) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) {
            int c = b & 0xFF;
            if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\\') {
                sb.append("\\\\");
            } else if (c >= 0x20 && c < 0x7F) {
                sb.append((char) c);
            } else {
                sb.append(String.format("\\x%02X", c));
            }
        }
        log.println(time() + " " + direction + suffix + " \"" + sb + "\"");
    }
}
