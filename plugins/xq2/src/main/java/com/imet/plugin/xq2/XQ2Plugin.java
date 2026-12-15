package com.imet.plugin.xq2;

import com.imet.plugin.PluginTest;
import com.imet.plugin.PluginTransport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/* The iMet-XQ2 plugin. It turns the messages in the XQ2 lexicon into the
   XQ2's commands (manual 252013, chapter 3) and reads the replies.

   What the device really sends is taken from a capture of a real XQ2
   (docs/xq2-device-notes.md), which differs from the manual in places:
   a setting is answered by echoing it ("DRR=0001"), not by "Ok"; the
   other commands are answered "OK"; and /FMO? and /ST0?-/ST3? exist.

   Every reply came within 70 ms, with or without data streaming, so one
   short timeout serves. Data lines ("XQ,...") arriving meanwhile are
   skipped. */
public class XQ2Plugin implements PluginTest {

    /* How long to wait for a reply. The slowest seen was 70 ms. */
    private static final long REPLY_TIMEOUT_MS = 1000;

    /* How long to wait for /ERA. A full memory took 64 s to erase, during
       which the XQ2 sends nothing and answers nothing; allow twice that. */
    private static final long ERASE_TIMEOUT_MS = 130000;

    /* Set by the app once it has opened the port; null when
       disconnected. All access is synchronized, so one exchange with the
       device runs at a time. */
    private PluginTransport transport;

    @Override
    public synchronized void setTransport(PluginTransport transport) {
        this.transport = transport;
    }

    /* How many times startComm asks before giving up. */
    private static final int CONNECT_ATTEMPTS = 3;

    /* Checks that an XQ2 is on the other end by asking for its serial
       number (SoW #41); the XQ2 has no command just for that.

       Opening the port can put stray bytes in front of the first
       command, which the XQ2 then refuses: a real one answered the first
       /SRN? after opening with ERR01, having received "\x00\xF0/SRN?".
       So an empty line goes first, to end whatever the XQ2 has
       collected, and the question is asked again if it is refused. */
    @Override
    public synchronized void startComm() throws IOException {
        if (!isConnected()) {
            throw new IOException("No connection to the device.");
        }
        transport.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        String reply = null;
        for (int attempt = 1; attempt <= CONNECT_ATTEMPTS; attempt++) {
            reply = exchange("/SRN?", "SRN", REPLY_TIMEOUT_MS);
            if (reply != null && !isError(reply)) {
                return;
            }
        }
        throw new IOException(reply == null ? "Device did not answer /SRN?."
                : "Device refused /SRN? (" + reply + ").");
    }

    @Override
    public synchronized void stopComm() {
        transport = null;
    }

    /* Query. arg is the lexicon message name, e.g. "serialNumber".
       Returns the value as the device gives it (the text after "SRN="),
       so a number keeps the device's own formatting: 00067909, 0001,
       +9.069456e-04. Returns null if there is no reply, or the device
       answers with an error. */
    @Override
    public synchronized byte[] messageType_q(byte[] arg) {
        String name = new String(arg, StandardCharsets.US_ASCII).trim();
        if (name.equals("acknowledgeDevice")) {
            return ascii(query("SRN", name) != null ? "1" : "0");
        }
        if (name.equals("saveConfiguration")) {
            // Saves, as the command does, and says whether the XQ2 confirmed it.
            if (!isConnected()) {
                log("[" + name + "] needs a connection");
                return null;
            }
            return ascii(command("/SAV", "OK", REPLY_TIMEOUT_MS, name) ? "1" : "0");
        }
        String key = settingFor(name);
        if (key == null) {
            key = readOnlyFor(name);
        }
        if (key == null) {
            log("query [" + name + "] is not supported");
            return null;
        }
        return ascii(query(key, name));
    }

    /* Command. arg is "<lexicon message name>=<value>", or just the name
       for a command that takes no value. Returns once the device has
       answered (or the wait has run out). The call can't say how it
       went; read the setting back to be sure, or for saveConfiguration
       use its query form.

         serialNumber=67909         /SRN=00067909
         dataRate=1                 /DRR=0001      seconds between data lines
         loggingMode=2              /FMO=2         0, 1 or 2
         steinhartCoefficient0=...  /ST0=+9.05774591E-04
         humidityOffset=0           /CHB=0         -5: /CHB=-005
         toggleDataStream=1         /STA  (0: /STP)
         saveConfiguration          /SAV
         eraseMemory                /ERA
         restartDevice              /RST           the XQ2 resets
         getMemoryData              /RDB           see below

       getMemoryData only starts the device sending: the memory's
       contents then arrive on the port, 31 bytes a packet, for the app
       to read. They can run to megabytes, far more than one call can
       hand back. Use packetCount first to learn how many to expect. */
    @Override
    public synchronized void messageType_c(byte[] arg) {
        String argstr = new String(arg, StandardCharsets.US_ASCII).trim();
        int eq = argstr.indexOf('=');
        String name = (eq >= 0) ? argstr.substring(0, eq).trim() : argstr;
        String value = (eq >= 0) ? argstr.substring(eq + 1).trim() : "";

        if (!isConnected()) {
            log("command [" + name + "] needs a connection");
            return;
        }
        switch (name) {
            case "toggleDataStream":
                if (!value.equals("1") && !value.equals("0")) {
                    log("command [" + argstr + "] needs 1 or 0");
                    return;
                }
                command(value.equals("1") ? "/STA" : "/STP", "OK", REPLY_TIMEOUT_MS, name);
                return;
            case "saveConfiguration":
                command("/SAV", "OK", REPLY_TIMEOUT_MS, name);
                return;
            case "eraseMemory":
                command("/ERA", "OK", ERASE_TIMEOUT_MS, name);
                return;
            case "restartDevice":
                write("/RST", name);
                return;
            case "getMemoryData":
                write("/RDB", name);
                return;
            default:
                break;
        }

        String key = settingFor(name);
        if (key == null) {
            log("command [" + name + "] is not supported");
            return;
        }
        String formatted = format(key, value);
        if (formatted == null) {
            log("command [" + argstr + "] has a value the XQ2 can't take");
            return;
        }
        command("/" + key + "=" + formatted, key, REPLY_TIMEOUT_MS, name);
    }

    /* The XQ2 has no parameterized queries. */
    @Override
    public synchronized byte[] messageType_p(byte[] arg) {
        log("parameterized query [" + new String(arg, StandardCharsets.US_ASCII)
                + "] is not supported");
        return null;
    }

    /* Maps a lexicon message to the XQ2 setting it reads and writes, or
       null if it isn't one. /CTB is left out on purpose (SoW 4.4.1). */
    private static String settingFor(String messageName) {
        switch (messageName) {
            case "serialNumber":
                return "SRN";
            case "dataRate":
                return "DRR";
            case "loggingMode":
                return "FMO";
            case "humidityOffset":
                return "CHB";
            case "steinhartCoefficient0":
                return "ST0";
            case "steinhartCoefficient1":
                return "ST1";
            case "steinhartCoefficient2":
                return "ST2";
            case "steinhartCoefficient3":
                return "ST3";
            default:
                return null;
        }
    }

    /* The same for messages that can only be queried. */
    private static String readOnlyFor(String messageName) {
        switch (messageName) {
            case "memoryUsage":
                return "MEM";
            case "packetCount":
                return "CNT";
            default:
                return null;
        }
    }

    /* Writes a value the way the XQ2 itself prints that setting, which
       is a form known to be accepted. Returns null if the value is not
       of the setting's type or is out of its range. That check matters:
       the XQ2 does not refuse every bad value. It stores a coefficient
       that isn't in scientific notation as 0, a logging mode that isn't
       a number as 0, and a data interval of 10000 as 0.

       The coefficients go with nine significant digits, as InterMet's
       calibration files give them; the XQ2 reports seven back. */
    static String format(String key, String value) {
        try {
            switch (key) {
                case "SRN": {
                    // The SoW (#48) asks for any unsigned 32 bit integer,
                    // but the XQ2 takes 1 to 99999999 only.
                    if (!value.matches("\\d{1,8}") || Long.parseLong(value) == 0) {
                        return null;
                    }
                    return String.format("%08d", Long.parseLong(value));
                }
                case "DRR": {
                    // Whole seconds, at least one (SoW #51)
                    if (!value.matches("\\d{1,4}")) {
                        return null;
                    }
                    int seconds = Integer.parseInt(value);
                    return (seconds >= 1) ? String.format("%04d", seconds) : null;
                }
                case "FMO":
                    return value.matches("[012]") ? value : null;
                case "CHB": {
                    // Tenths of a percent of humidity, -999 to +999.
                    if (!value.matches("[+-]?\\d{1,3}")) {
                        return null;
                    }
                    int offset = Integer.parseInt(value);
                    // Zero must go without a sign: the XQ2 takes "0" and
                    // "000" but refuses "+000", "+0", "-0" and "00".
                    return (offset == 0) ? "0" : String.format("%+04d", offset);
                }
                default: {
                    // ST0-ST3
                    double number = Double.parseDouble(value);
                    if (Double.isNaN(number) || Double.isInfinite(number)) {
                        return null;
                    }
                    return String.format(Locale.ROOT, "%+.8E", number);
                }
            }
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /* Sends /KEY? and returns the value in the reply, or null. */
    private String query(String key, String message) {
        if (!isConnected()) {
            log("[" + message + "] needs a connection");
            return null;
        }
        try {
            String line = exchange("/" + key + "?", key, REPLY_TIMEOUT_MS);
            if (line == null) {
                log("[" + message + "] got no reply");
                return null;
            }
            if (isError(line)) {
                log("[" + message + "] was refused: " + line);
                return null;
            }
            return line.substring(key.length() + 1).trim();
        } catch (IOException e) {
            log("[" + message + "] failed: " + e.getMessage());
            return null;
        }
    }

    /* Sends a command and waits for its answer: `expected` is "OK", or
       the setting's key for one that is echoed back. Returns whether
       that answer came. */
    private boolean command(String line, String expected, long timeoutMs, String message) {
        try {
            String reply = exchange(line, expected, timeoutMs);
            if (reply == null) {
                log("command [" + message + "] got no reply");
            } else if (isError(reply)) {
                log("command [" + message + "] was refused: " + reply);
            } else {
                return true;
            }
        } catch (IOException e) {
            log("command [" + message + "] failed: " + e.getMessage());
        }
        return false;
    }

    /* Sends a command that has no reply to wait for. */
    private void write(String line, String message) {
        try {
            transport.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            log("command [" + message + "] failed: " + e.getMessage());
        }
    }

    /* Sends one line and reads lines until the reply: "OK" if that is
       what is expected, otherwise "KEY=...", or in either case an error
       ("ERR01"). Anything else is skipped: data lines, and the tail of a
       data line that was already on its way. Returns the reply, or null
       if none arrives in time. */
    private String exchange(String line, String expected, long timeoutMs)
            throws IOException {
        transport.flush();
        transport.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));

        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + timeoutMs;
        long remaining;
        while ((remaining = deadline - System.currentTimeMillis()) > 0) {
            byte[] chunk = transport.read(256, remaining);
            sb.append(new String(chunk, StandardCharsets.ISO_8859_1));

            int newline;
            while ((newline = sb.indexOf("\n")) >= 0) {
                String reply = sb.substring(0, newline).trim();
                sb.delete(0, newline + 1);
                String upper = reply.toUpperCase(Locale.ROOT);
                // /ERA's answer is "Starting to erase..." with no line
                // ending, then "OK" a minute later on the same line.
                if (isError(reply)
                        || (expected.equals("OK") ? upper.endsWith("OK")
                                                  : upper.startsWith(expected + "="))) {
                    return reply;
                }
            }
        }
        return null;
    }

    /* ERR01 to ERR04 (manual 3.4). */
    private static boolean isError(String line) {
        return line.toUpperCase(Locale.ROOT).matches("ERR\\d\\d");
    }

    private boolean isConnected() {
        return transport != null && transport.isConnected();
    }

    private static byte[] ascii(String s) {
        return (s == null) ? null : s.getBytes(StandardCharsets.US_ASCII);
    }

    private static void log(String message) {
        System.out.println("XQ2 plugin: " + message);
    }
}
