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
 * The third XQ2 capture: what the second (CaptureXQ2Settings.java) left
 * open.
 *
 *   1. How the humidity offset is set back to zero. The XQ2 refused
 *      /CHB=+000, the very text it reports for zero.
 *   2. The limits of the humidity offset and of the serial number (it
 *      refused a nine digit one).
 *   3. Erasing the memory (/ERA): what it answers and how long it takes;
 *      what /MEM? reads as the memory fills again; and what a memory
 *      read looks like while data is streaming.
 *
 * Parts 1 and 2 change the humidity offset and the serial number. This
 * program never sends /SAV, and after part 2 it restarts the XQ2 (/RST),
 * which the second capture showed throws away every unsaved change. So
 * the settings end as they were saved, whatever happens in between.
 *
 * PART 3 ERASES THE XQ2'S MEMORY. It asks first, and goes ahead only if
 * you press Enter at the prompt; type "skip" to keep the memory.
 *
 * Close iMet-XI and any terminal first, then, from the repo root after a
 * build:
 *
 *   java -cp distribution/target/xi-work/xi-app.jar tools/CaptureXQ2Erase.java /dev/ttyUSB0
 *
 * Parts 1 and 2 take about two minutes; part 3 about five more. Output
 * goes to a new folder, xq2-erase-<date>-<time>, in the current
 * directory. Send back the whole folder.
 */
public class CaptureXQ2Erase {

    private static final long REPLY_WINDOW_MS = 1500;

    private static SerialPort port;
    private static PrintWriter log;
    private static long startNs;
    private static final BufferedReader keyboard =
            new BufferedReader(new InputStreamReader(System.in));

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: CaptureXQ2Erase <port>");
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

        Path dir = Path.of("xq2-erase-" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(dir);
        log = new PrintWriter(Files.newBufferedWriter(dir.resolve("capture.log"),
                StandardCharsets.UTF_8), true);
        startNs = System.nanoTime();
        note("CaptureXQ2Erase on " + args[0] + ", " + LocalDateTime.now());

        Map<String, String> found = new LinkedHashMap<>();
        boolean changed = false;
        try {
            section("0. As found");
            listen(3000);
            ask(""); // ends any stray bytes from opening the port
            for (String key : new String[]{"SRN", "DRR", "FMO", "CHB", "ST0", "ST1", "ST2", "ST3"}) {
                String value = null;
                for (int attempt = 0; attempt < 3 && value == null; attempt++) {
                    value = value(ask("/" + key + "?"), key + "=");
                }
                if (value == null) {
                    note("no answer to /" + key + "?; stopping, nothing was changed");
                    System.out.println("The XQ2 did not answer /" + key + "? after three tries. "
                            + "Nothing was changed. Send back capture.log from the new folder.");
                    return;
                }
                found.put(key, value);
            }
            note("as found: " + found);
            if (!confirm("Parts 1 and 2 change the humidity offset and the serial number, "
                    + "then restart the XQ2, which undoes them: nothing is saved. As found: "
                    + found + ".")) {
                note("declined; nothing was changed");
                return;
            }
            changed = true;
            ask("/STA");

            section("1. Setting the humidity offset to zero");
            for (String zero : new String[]{"0", "+0", "-0", "00", "000", "+00", "0000", " 0", "0.0"}) {
                ask("/CHB=+007");   // away from zero first, so that zero taking is visible
                ask("/CHB=" + zero);
                ask("/CHB?");
            }
            ask("/CHB=+007");
            ask("/CHB=+001");
            ask("/CHB=-001");
            ask("/CHB?");

            section("2a. Limits of the humidity offset");
            for (String form : new String[]{"+999", "+1000", "-999", "-1000", "+0999", "1.5", "+12"}) {
                ask("/CHB=" + form);
                ask("/CHB?");
            }
            section("2b. Limits of the serial number");
            for (String form : new String[]{"99999999", "100000000", "0", "1", "00000000",
                    "012345678"}) {
                ask("/SRN=" + form);
                ask("/SRN?");
            }

            section("2c. Restart, to undo all of that");
            changed = !restartAndCompare(found);

            section("3. Erasing the memory (/ERA)");
            ask("/CNT?");
            ask("/MEM?");
            if (confirm("Part 3 ERASES THE XQ2'S MEMORY (/ERA). The manual says this takes "
                    + "up to a minute. Then it watches the memory fill for two and a half "
                    + "minutes and reads it back. Nothing else is changed.")) {
                long sent = send("/ERA");
                // Does the XQ2 answer anything else while it erases?
                for (int i = 0; i < 9; i++) {
                    listen(10000, sent);
                    long q = send("/CNT?");
                    listen(1000, q);
                }
                section("3b. Filling again: /CNT? and /MEM? every 10 s for 150 s");
                for (int i = 0; i < 15; i++) {
                    listen(8500);
                    ask("/CNT?");
                    ask("/MEM?");
                }
                section("3c. Reading the memory while the stream is on");
                long rdb = send("/RDB");
                byte[] binary = listen(12000, rdb);
                Files.write(dir.resolve("rdb-streaming.bin"), binary);
                note("/RDB while streaming: " + binary.length + " bytes in 12 s");
                ask("/CNT?");
                long rda = send("/RDA");
                byte[] text = listen(15000, rda);
                Files.write(dir.resolve("rda-streaming.txt"), text);
                note("/RDA while streaming: " + text.length + " bytes in 15 s");
                ask("/CNT?");
                section("3d. Reading the memory with the stream stopped, for comparison");
                ask("/STP");
                rdb = send("/RDB");
                binary = listen(8000, rdb);
                Files.write(dir.resolve("rdb-stopped.bin"), binary);
                note("/RDB with the stream stopped: " + binary.length + " bytes in 8 s");
                ask("/CNT?");
                ask("/STA");
            } else {
                note("erase skipped");
            }
        } finally {
            try {
                if (changed) {
                    section("4. Restarting, so that no change is kept");
                    restartAndCompare(found);
                }
            } catch (Exception e) {
                note("COULD NOT RESTART: " + e + ". As found: " + found);
                System.out.println("Could not restart the XQ2. Unplug it and plug it back in "
                        + "to undo the changes. As found: " + found);
            }
            port.closePort();
            log.close();
        }
        System.out.println();
        System.out.println("Done. Send back the folder " + dir.toAbsolutePath());
    }

    /** Restarts the XQ2 and says whether its settings read as they were found. */
    private static boolean restartAndCompare(Map<String, String> found) throws Exception {
        long sent = send("/RST");
        listen(8000, sent);
        ask("");
        StringBuilder now = new StringBuilder();
        boolean same = true;
        for (Map.Entry<String, String> setting : found.entrySet()) {
            String value = value(ask("/" + setting.getKey() + "?"), setting.getKey() + "=");
            now.append(setting.getKey()).append('=').append(value).append(' ');
            same &= setting.getValue().equals(value);
        }
        note("now: " + now + (same ? "-- all as found" : "-- NOT AS FOUND: " + found));
        System.out.println(same ? "   settings are as found"
                : "   SETTINGS DIFFER FROM AS FOUND; see capture.log");
        return same;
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
