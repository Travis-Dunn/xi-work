import jssc.SerialPort;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/*
 * Records how a real iMet-XQ2 behaves, so that the XQ2 plugin and screens
 * can be written against the device rather than against the manual
 * (252013 Rev 13), which leaves a good deal out: whether settings can be
 * read back, what replies look like, how long they take, and what the
 * binary memory dump (/RDB) contains.
 *
 * Close iMet-XI and any terminal first (only one program can hold the
 * port), then, from the repo root after a build:
 *
 *   java -cp distribution/target/xi-work/xi-app.jar tools/CaptureXQ2.java /dev/ttyUSB0
 *   java -cp distribution\target\xi-work\xi-app.jar tools\CaptureXQ2.java COM9
 *
 * It runs in five parts and says what each will do before doing it:
 *
 *   1. Listens, to see the data stream as the XQ2 was found.
 *   2. Asks questions (/SRN? /DRR? /MEM? /CNT? /CHB? and some the manual
 *      doesn't list, such as /FMO? and /ST0?), first while data is
 *      streaming, then with the stream stopped (/STP). Also sends one
 *      command that doesn't exist, to see an error reply.
 *   3. Reads the memory twice: as text (/RDA) and as binary (/RDB), so
 *      the binary layout can be worked out by comparing them. This can
 *      take minutes if the memory is full. It asks first; answer "skip"
 *      to leave it out.
 *   4. Writes the data rate, serial number and logging mode back as the
 *      very values it just read, to see how the XQ2 answers a setting.
 *      Nothing changes, and /SAV is not sent. It asks first; answer
 *      "skip" to leave it out.
 *   5. Puts the data stream back as it was found (/STA or /STP).
 *
 * It never sends /ERA (erase), /RST (reset), /SAV (save), /CTB or any
 * calibration coefficient.
 *
 * Output goes to a new folder, xq2-capture-<date>-<time>, in the current
 * directory:
 *   capture.log   everything sent and received, with times
 *   rda.txt       the text memory dump, byte for byte
 *   rdb.bin       the binary memory dump, byte for byte
 * Send back the whole folder.
 */
public class CaptureXQ2 {

    /** How long to listen for the reply to one command. */
    private static final long REPLY_WINDOW_MS = 2500;

    /** A memory dump is given up on after this long. */
    private static final long DUMP_LIMIT_MS = 40 * 60 * 1000L;

    private static SerialPort port;
    private static PrintWriter log;
    private static long startNs;
    private static final BufferedReader keyboard =
            new BufferedReader(new InputStreamReader(System.in));

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: CaptureXQ2 <port>");
            System.exit(2);
        }

        Path dir = Path.of("xq2-capture-" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(dir);
        log = new PrintWriter(Files.newBufferedWriter(dir.resolve("capture.log"),
                StandardCharsets.UTF_8), true);
        startNs = System.nanoTime();
        note("CaptureXQ2 on " + args[0] + ", " + LocalDateTime.now()
                + ", " + System.getProperty("os.name"));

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

        Boolean wasStreaming = null;
        try {
            // ── 1. As found ──
            section("1. Listening for 6 s, as found");
            byte[] found = listen(6000);
            wasStreaming = found.length > 0;
            note("as found: " + (wasStreaming ? "streaming" : "silent")
                    + ", " + found.length + " bytes in 6 s");

            // Opening the port can leave stray bytes in front of the first
            // command, which the XQ2 then refuses (ERR01). An empty line
            // ends them.
            ask("");

            // ── 2. Questions ──
            String[] questions = {
                    "/SRN?", "/DRR?", "/MEM?", "/CNT?", "/CHB?",
                    // Not in the manual; an error reply is an answer too.
                    "/FMO?", "/ST0?", "/ST1?", "/ST2?", "/ST3?",
                    // The manual prints queries with a space, and its
                    // examples in lower case.
                    "/SRN? ", "/srn?",
                    // No such command.
                    "/XYZ?",
            };
            section("2a. Questions, as found (" + (wasStreaming ? "streaming" : "silent") + ")");
            for (String question : questions) {
                ask(question);
            }
            // The same ones again at once, to see whether a reply can be
            // lost when commands follow each other closely.
            section("2b. Three questions with no pause between them");
            send("/SRN?");
            send("/DRR?");
            send("/MEM?");
            listen(REPLY_WINDOW_MS + 1500);

            section("2c. Stopping the stream (/STP)");
            ask("/STP");
            byte[] afterStop = listen(4000);
            note("after /STP: " + afterStop.length + " bytes in 4 s");

            section("2d. Questions, stream stopped");
            Map<String, String> answers = new LinkedHashMap<>();
            for (String question : questions) {
                answers.put(question, ask(question));
            }

            // ── 3. Memory ──
            section("3. Memory dumps");
            String count = value(answers.get("/CNT?"), "CNT=");
            String mem = value(answers.get("/MEM?"), "MEM=");
            String estimate = "";
            try {
                long records = Long.parseLong(count);
                // Roughly 80 bytes a record as text, 5760 bytes a second.
                estimate = " About " + Math.max(1, records * 80 / 5760 / 60 * 3 / 2 + 1)
                        + " minute(s) for both, at a guess.";
            } catch (NumberFormatException e) {
                // unknown; say nothing
            }
            if (confirm("Part 3 reads the memory out twice (/RDA, then /RDB). The XQ2 reports "
                    + (count == null ? "an unknown number of" : count) + " packets"
                    + (mem == null ? "" : ", " + mem + "% full") + "." + estimate
                    + " Nothing is erased.")) {
                dump("/RDA", dir.resolve("rda.txt"));
                ask("/CNT?");
                dump("/RDB", dir.resolve("rdb.bin"));
                ask("/CNT?");
            } else {
                note("memory dumps skipped");
            }

            // ── 4. Settings written back unchanged ──
            section("4. Settings written back as read");
            String drr = value(answers.get("/DRR?"), "DRR=");
            String srn = value(answers.get("/SRN?"), "SRN=");
            String fmo = value(answers.get("/FMO?"), "FMO=");
            List<String> writes = new ArrayList<>();
            if (drr != null && drr.matches("\\d{1,5}")) {
                writes.add("/DRR=" + drr);
            }
            if (srn != null && srn.matches("\\d{1,10}")) {
                writes.add("/SRN=" + srn);
            }
            if (fmo != null && fmo.matches("[012]")) {
                writes.add("/FMO=" + fmo);
            }
            if (writes.isEmpty()) {
                note("nothing read back cleanly enough to write; part 4 skipped");
            } else if (confirm("Part 4 sends " + String.join(", ", writes)
                    + ": the values the XQ2 just reported, so nothing changes. /SAV is not sent.")) {
                for (String write : writes) {
                    ask(write);
                    ask(write.substring(0, 4) + "?");
                }
            } else {
                note("writes skipped");
            }
        } finally {
            // ── 5. As found again ──
            try {
                section("5. Putting the stream back as found");
                if (wasStreaming == null || wasStreaming) {
                    ask("/STA");
                    byte[] after = listen(4000);
                    note("after /STA: " + after.length + " bytes in 4 s");
                } else {
                    ask("/STP");
                }
            } catch (Exception e) {
                note("could not restore the stream: " + e);
            }
            port.closePort();
            log.close();
        }
        System.out.println();
        System.out.println("Done. Send back the folder " + dir.toAbsolutePath());
    }

    // ── Steps ───────────────────────────────────────────────────────────

    /** Sends one command and records what arrives in the next 2.5 s. */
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

    /**
     * Records everything received for {@code ms}. If {@code sentNs} is
     * given, each chunk is marked with how long after the send it came.
     */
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

    /**
     * Sends a dump command and saves what comes back to a file. The dump
     * is over when nothing has arrived for 3 s, or, if data lines start
     * again by themselves, when the flow has dropped to a trickle for 3 s.
     */
    private static void dump(String command, Path file) throws Exception {
        note(command + " -> " + file.getFileName());
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        byte[] tail = new byte[0];
        long total = 0;
        List<Integer> perSecond = new ArrayList<>();
        int thisSecond = 0;
        int quietSeconds = 0;
        boolean flowed = false;
        long firstByteMs = -1;
        String why = "the 40 minute limit";

        try (OutputStream out = Files.newOutputStream(file)) {
            long sent = send(command);
            long secondEnd = sent + 1_000_000_000L;
            long lastPrinted = 0;
            while (System.nanoTime() - sent < DUMP_LIMIT_MS * 1_000_000) {
                byte[] chunk = port.readBytes();
                if (chunk != null && chunk.length > 0) {
                    if (firstByteMs < 0) {
                        firstByteMs = (System.nanoTime() - sent) / 1_000_000;
                    }
                    out.write(chunk);
                    total += chunk.length;
                    thisSecond += chunk.length;
                    if (head.size() < 600) {
                        head.write(chunk, 0, Math.min(chunk.length, 600 - head.size()));
                    }
                    tail = lastBytes(tail, chunk, 600);
                } else {
                    Thread.sleep(5);
                }
                if (System.nanoTime() >= secondEnd) {
                    perSecond.add(thisSecond);
                    flowed |= thisSecond >= 2000;
                    quietSeconds = (thisSecond < 500) ? quietSeconds + 1 : 0;
                    boolean silent = thisSecond == 0;
                    thisSecond = 0;
                    secondEnd += 1_000_000_000L;
                    if (total - lastPrinted >= 50_000) {
                        System.out.println("   " + command + ": " + total + " bytes so far");
                        lastPrinted = total;
                    }
                    if (quietSeconds >= 3 && (flowed || silent)) {
                        why = silent ? "3 s of silence" : "3 s of only a trickle";
                        break;
                    }
                    if (!flowed && perSecond.size() >= 10) {
                        why = "no dump began within 10 s";
                        break;
                    }
                }
            }
        }

        note(command + " ended by " + why + ": " + total + " bytes, first byte after "
                + firstByteMs + " ms");
        note(command + " bytes in each second: " + perSecond);
        line("RX first", head.toByteArray(), "");
        log.println("            hex: " + hex(head.toByteArray()));
        line("RX last", tail, "");
        log.println("            hex: " + hex(tail));
        System.out.println("   " + command + ": " + total + " bytes saved to " + file.getFileName());

        // What follows a dump: silence, or data lines again?
        byte[] after = listen(4000);
        note("after " + command + ": " + after.length + " bytes in 4 s");
    }

    private static byte[] lastBytes(byte[] tail, byte[] chunk, int keep) {
        byte[] joined = new byte[tail.length + chunk.length];
        System.arraycopy(tail, 0, joined, 0, tail.length);
        System.arraycopy(chunk, 0, joined, tail.length, chunk.length);
        if (joined.length <= keep) {
            return joined;
        }
        byte[] last = new byte[keep];
        System.arraycopy(joined, joined.length - keep, last, 0, keep);
        return last;
    }

    /** Asks before a part that takes long or writes; false means skip it. */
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

    /**
     * The value in a reply such as "SRN=123\r\n", looked for on any line
     * (data lines may surround it); null if there is none.
     */
    private static String value(String reply, String prefix) {
        if (reply == null) {
            return null;
        }
        for (String line : reply.split("[\r\n]+")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("/")) {
                trimmed = trimmed.substring(1);
            }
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

    /** One line of the log: bytes with anything unprintable made visible. */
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

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) {
            sb.append(String.format("%02X ", b & 0xFF));
        }
        return sb.toString().trim();
    }
}
