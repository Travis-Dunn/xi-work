package com.imet.plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class PluginTestExample implements PluginTest {
    /* How long to wait for the reply to /ACK? before giving up. While the
       X4 is publishing data a reply can take longer than 500 ms (measured
       up to 480 ms, with some later still), so allow 2 s. */
    private static final long ACK_TIMEOUT_MS = 2000;

    /* How long to wait for the reply to a query before giving up. Same
       reasoning as the ACK. */
    private static final long REPLY_TIMEOUT_MS = 2000;

    /* How long to wait after sending an assignment before anything else
       may be sent. While it is publishing data, the X4 acts on a command
       only once per publishing cycle, about every 0.7 s, and a command
       still waiting when another arrives is lost: /DPF=4 followed 150 ms
       later by /DPF? got the reply to /DPF? and never took the 4 (real
       X4, 2026-11-12). An assignment has no reply to wait for, so the
       only way to let it through is to stay quiet for longer than a
       cycle. */
    private static final long ASSIGNMENT_SETTLE_MS = 1500;

    /* How long to wait for the X4 to say an erase is finished. The manual
       (3.3.11) gives no time; erasing empties one file, so this is
       generous. */
    private static final long ERASE_TIMEOUT_MS = 30000;

    /* What the X4 says instead of erasing while data publishing is on
       (real X4, 2026-12-02; the manual doesn't mention it):
         Erasing Data...
         Data publishing must be turned OFF before card can be erased...
       Matched on its start only, in case the ending differs. */
    private static final String ERASE_REFUSED_PUBLISHING =
            "Data publishing must be turned OFF";

    /* Sensor IDs used with /CJ4-/CJ9 (manual 4.3). */
    private static final int SENSOR_NONE = 0;
    private static final int SENSOR_TEMPERATURE = 3;
    private static final int SENSOR_HUMIDITY = 4;
    private static final int SENSOR_SERIAL_FORWARD = 6;

    /* Set by the app once it has opened J1; null when disconnected.
       All access is synchronized, so one exchange with the device runs at
       a time and the transport can't be swapped out mid-exchange. */
    private PluginTransport transport;

    @Override
    public synchronized void setTransport(PluginTransport transport) {
        this.transport = transport;
    }

    /* Verifies the X4 is on the other end of the transport (manual 3.3.10).
       If data publishing is on (TDP=ON), data lines can arrive before the
       ACK, so they are skipped rather than treated as a failed reply. */
    @Override
    public synchronized void startComm() throws IOException {
        if (!isConnected()) {
            throw new IOException("No connection to the device.");
        }

        transport.flush();
        transport.write("/ACK?\r\n".getBytes(StandardCharsets.US_ASCII));

        if (readLineWithPrefix("ACK", ACK_TIMEOUT_MS) == null) {
            throw new IOException("Device did not respond with ACK.");
        }
    }

    @Override
    public synchronized void stopComm() {
        transport = null;
    }

    /* Query. arg is the lexicon message name, e.g. "serialNumber". Polls
       the setting (e.g. /SRN?) and returns its value (the text after
       "SRN="). */
    @Override
    public synchronized byte[] messageType_q(byte[] arg) {
        String name = new String(arg, StandardCharsets.US_ASCII);
        if (name.equals("acknowledgeDevice")) {
            return ascii(acknowledge() ? "1" : "0");
        }
        if (name.equals("eraseSDCardData")) {
            return ascii(eraseCard());
        }
        String key = querySettingFor(name);
        if (key == null) {
            log("query [" + name + "] is not supported");
            return null;
        }

        String value = poll(key, name);
        if (value != null && key.equals("TDP")) {
            /* The lexicon reports TDP as 1/0; the device says ON/OFF. */
            value = value.equalsIgnoreCase("ON") ? "1"
                    : value.equalsIgnoreCase("OFF") ? "0" : null;
        }
        return ascii(value);
    }

    /* Command. arg is "<lexicon message name>=<value>", e.g.
       "serialNumber=1234". Sends the assignment (e.g. /SRN=1234). The X4
       doesn't reply to assignments; this returns ASSIGNMENT_SETTLE_MS
       after sending, once the X4 has had time to act on it.

       The configurePortTo... commands take the port number 4-9 first,
       then the sensor's settings as the matching parameterized query
       returns them:
         configurePortToEmpty=8
         configurePortToAirThermistor=8,<serial>,<A0>,<A1>,<A2>,<A3>
         configurePortToHYT271=4,0x28
         configurePortToSerialForward=6,<baud>,<columns>
       Each is sent with a bitmask of 0 (every column), as is
       resetBoardData (/CBD=0,0), which takes no value.

       The card commands take no value either:
         eraseSDCardData  sends /ERD and waits for the X4's answer. Use
                          the query of the same name to learn how it
                          went: the X4 refuses while it is publishing.
         getSDCardData    sends /GET and returns at once. The card's
                          log.dat then arrives on the port, in place of
                          data lines, for the app to read: it can be far
                          too large to hand back from one call. */
    @Override
    public synchronized void messageType_c(byte[] arg) {
        String argstr = new String(arg, StandardCharsets.US_ASCII);
        int eq = argstr.indexOf('=');
        String name = (eq >= 0) ? argstr.substring(0, eq) : argstr;
        String value = (eq >= 0) ? argstr.substring(eq + 1) : "";

        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            log("command [" + name + "] can't contain a line ending");
            return;
        }
        if (name.equals("resetBoardData")) {
            send(name, "/CBD=0,0");
            return;
        }
        if (name.equals("eraseSDCardData")) {
            eraseCard();
            return;
        }
        if (name.equals("getSDCardData")) {
            startCardData();
            return;
        }
        if (name.startsWith("configurePortTo")) {
            String assignment = portAssignment(name, value);
            if (assignment != null) {
                send(name, assignment);
            }
            return;
        }

        String key = settingFor(name);
        if (key == null) {
            log("command [" + name + "] is not supported");
            return;
        }
        if (key.equals("TDP")) {
            /* The lexicon takes 1/0; the device takes ON/OFF. */
            value = value.equals("1") ? "ON" : value.equals("0") ? "OFF" : null;
            if (value == null) {
                log("command [" + argstr + "] needs 1 or 0");
                return;
            }
        }
        send(name, "/" + key + "=" + value);
    }

    /* Sends one command line for the lexicon command `name`, then keeps
       the line quiet while the X4 gets to it (see ASSIGNMENT_SETTLE_MS).
       This runs inside a synchronized call, so no other message can be
       sent meanwhile. */
    private void send(String name, String line) {
        if (!isConnected()) {
            log("command [" + name + "] needs a J1 connection");
            return;
        }
        try {
            transport.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
            Thread.sleep(ASSIGNMENT_SETTLE_MS);
        } catch (IOException e) {
            log("command [" + name + "] failed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /* Builds the /CJ#= line for a configurePortTo... command (manual
       3.3.4, 4.3), or returns null, having logged why, if the value isn't
       a port number followed by the right number of settings. */
    private static String portAssignment(String name, String value) {
        int sensorId;
        int valueCount;
        boolean bitmask = true;
        switch (name) {
            case "configurePortToEmpty":
                sensorId = SENSOR_NONE;
                valueCount = 0;
                bitmask = false;
                break;
            case "configurePortToAirThermistor":
                sensorId = SENSOR_TEMPERATURE;
                valueCount = 5;
                break;
            case "configurePortToHYT271":
                sensorId = SENSOR_HUMIDITY;
                valueCount = 1;
                break;
            case "configurePortToSerialForward":
                sensorId = SENSOR_SERIAL_FORWARD;
                valueCount = 2;
                bitmask = false; // serial forward has no bitmask (4.3.4)
                break;
            default:
                log("command [" + name + "] is not supported");
                return null;
        }

        String[] parts = value.split(",", -1);
        int port;
        try {
            port = Integer.parseInt(parts[0].trim());
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (port < 4 || port > 9) {
            log("command [" + name + "=" + value + "] needs a port number 4-9");
            return null;
        }
        if (parts.length != 1 + valueCount) {
            log("command [" + name + "=" + value + "] needs the port and "
                    + valueCount + " more value(s)");
            return null;
        }

        StringBuilder line = new StringBuilder("/CJ" + port + "=" + sensorId);
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty()) {
                log("command [" + name + "=" + value + "] has an empty value");
                return null;
            }
            line.append(',').append(part);
        }
        if (bitmask) {
            line.append(",0");
        }
        return line.toString();
    }

    /* Sends /ERD, which empties log.dat on the microSD card, and waits
       for the X4's answer (manual 3.3.11). Returns "1" for "Complete",
       "0" for "Card not detected", "2" if the X4 refused because data
       publishing is on (nothing is erased), or null if none of those
       arrives in time. */
    private String eraseCard() {
        if (!isConnected()) {
            log("[eraseSDCardData] needs a J1 connection");
            return null;
        }
        try {
            transport.flush();
            transport.write("/ERD\r\n".getBytes(StandardCharsets.US_ASCII));
            String line = readLineWithPrefix(ERASE_TIMEOUT_MS,
                    "Complete", "Card not detected", ERASE_REFUSED_PUBLISHING);
            if (line == null) {
                return null;
            }
            if (line.startsWith(ERASE_REFUSED_PUBLISHING)) {
                log("[eraseSDCardData] refused: data publishing is on");
                return "2";
            }
            return line.startsWith("Complete") ? "1" : "0";
        } catch (IOException e) {
            log("[eraseSDCardData] failed: " + e.getMessage());
            return null;
        }
    }

    /* Sends /GET (manual 3.3.12) and reads nothing: what follows on the
       port is the card's log.dat, which the app takes from there. */
    private void startCardData() {
        if (!isConnected()) {
            log("command [getSDCardData] needs a J1 connection");
            return;
        }
        try {
            transport.write("/GET\r\n".getBytes(StandardCharsets.US_ASCII));
        } catch (IOException e) {
            log("command [getSDCardData] failed: " + e.getMessage());
        }
    }

    /* Sends /ACK? and says whether the X4 answered (manual 3.3.10). */
    private boolean acknowledge() {
        if (!isConnected()) {
            log("[acknowledgeDevice] needs a J1 connection");
            return false;
        }
        try {
            transport.flush();
            transport.write("/ACK?\r\n".getBytes(StandardCharsets.US_ASCII));
            return readLineWithPrefix("ACK", ACK_TIMEOUT_MS) != null;
        } catch (IOException e) {
            log("[acknowledgeDevice] failed: " + e.getMessage());
            return false;
        }
    }

    /* Parameterized query. arg is "<lexicon message name>=<argument>".
       Supports the configurePortTo... messages, whose argument is a port
       number 4-9. Each polls /CJ#? and answers for its own sensor:
         configurePortToEmpty          "1" if the port has no sensor, else "0"
         configurePortToAirThermistor  serial number and the four
                                       coefficients, if set to ID 3
         configurePortToHYT271         I2C address, if set to ID 4
         configurePortToSerialForward  baud rate and header columns, if
                                       set to ID 6
       The last three return an empty result if the port is set to a
       different sensor. The trailing bitmask is not returned; the lexicon
       doesn't list it. */
    @Override
    public synchronized byte[] messageType_p(byte[] arg) {
        String argstr = new String(arg, StandardCharsets.US_ASCII);
        int eq = argstr.indexOf('=');
        String name = (eq >= 0) ? argstr.substring(0, eq) : argstr;
        String argument = (eq >= 0) ? argstr.substring(eq + 1).trim() : "";

        int wantedId;
        int valueCount;
        switch (name) {
            case "configurePortToEmpty":
                wantedId = SENSOR_NONE;
                valueCount = 0;
                break;
            case "configurePortToAirThermistor":
                wantedId = SENSOR_TEMPERATURE;
                valueCount = 5;
                break;
            case "configurePortToHYT271":
                wantedId = SENSOR_HUMIDITY;
                valueCount = 1;
                break;
            case "configurePortToSerialForward":
                wantedId = SENSOR_SERIAL_FORWARD;
                valueCount = 2;
                break;
            default:
                log("parameterized query [" + name + "] is not supported");
                return null;
        }

        int port;
        try {
            port = Integer.parseInt(argument);
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (port < 4 || port > 9) {
            log("parameterized query [" + argstr + "] needs a port number 4-9");
            return null;
        }

        /* The reply is the sensor ID followed by its settings, e.g.
           "4,0x28,0" (manual 3.3.4, 4.3). */
        String config = poll("CJ" + port, argstr);
        if (config == null) {
            return null;
        }
        String[] parts = config.split(",");
        int id;
        try {
            id = Integer.parseInt(parts[0].trim());
        } catch (NumberFormatException e) {
            log("parameterized query [" + argstr + "] got an unreadable reply: " + config);
            return null;
        }

        if (wantedId == SENSOR_NONE) {
            return ascii(id == SENSOR_NONE ? "1" : "0");
        }
        if (id != wantedId) {
            return new byte[0];
        }
        if (parts.length < 1 + valueCount) {
            log("parameterized query [" + argstr + "] got too few values: " + config);
            return null;
        }
        StringBuilder values = new StringBuilder();
        for (int i = 1; i <= valueCount; i++) {
            if (i > 1) {
                values.append(',');
            }
            values.append(parts[i].trim());
        }
        return ascii(values.toString());
    }

    /* Maps a lexicon message to the X4 setting its query polls. Adds the
       query-only messages to settingFor(). */
    private static String querySettingFor(String messageName) {
        if (messageName.equals("boardDataFormat")) {
            return "CBD";
        }
        if (messageName.equals("sdCardDataSize")) {
            return "GET"; // /GET? gives the size; /GET sends the data
        }
        return settingFor(messageName);
    }

    /* Maps a lexicon message to the X4 setting it polls and assigns
       (manual 3.3), or null if this plugin doesn't support it. */
    private static String settingFor(String messageName) {
        switch (messageName) {
            case "serialNumber":
                return "SRN";
            case "dataPublishingFrequency":
                return "DPF";
            case "pressureBias":
                return "CPB";
            case "toggleDataPublishing":
                return "TDP";
            case "j3BaudRate":
                return "CJ3";
            default:
                return null;
        }
    }

    /* Sends /KEY? and returns the reply's value (the text after "KEY="),
       skipping streamed data lines. Returns null if there is no
       connection or no reply arrives in time; what is logged names the
       message being answered. */
    private String poll(String key, String message) {
        if (!isConnected()) {
            log("[" + message + "] needs a J1 connection");
            return null;
        }
        try {
            transport.flush();
            transport.write(("/" + key + "?\r\n").getBytes(StandardCharsets.US_ASCII));
            String line = readLineWithPrefix(key + "=", REPLY_TIMEOUT_MS);
            return (line == null) ? null : line.substring(key.length() + 1);
        } catch (IOException e) {
            log("[" + message + "] failed: " + e.getMessage());
            return null;
        }
    }

    private boolean isConnected() {
        return transport != null && transport.isConnected();
    }

    private static byte[] ascii(String s) {
        return (s == null) ? null : s.getBytes(StandardCharsets.US_ASCII);
    }

    private static void log(String message) {
        System.out.println("X4 plugin: " + message);
    }

    private String readLineWithPrefix(String prefix, long timeoutMs)
            throws IOException {
        return readLineWithPrefix(timeoutMs, prefix);
    }

    /* Reads lines until one starts with one of the prefixes, discarding
       streamed data lines along the way. A leading '/' on the reply is
       ignored: the manual shows poll replies both with and without it.
       Returns the line without the '/', or null if no such line arrives
       before the timeout. */
    private String readLineWithPrefix(long timeoutMs, String... prefixes)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + timeoutMs;

        long remaining;
        while ((remaining = deadline - System.currentTimeMillis()) > 0) {
            byte[] chunk = transport.read(256, remaining);
            sb.append(new String(chunk, StandardCharsets.US_ASCII));

            int newlineIdx;
            while ((newlineIdx = sb.indexOf("\n")) >= 0) {
                String line = sb.substring(0, newlineIdx).trim();
                sb.delete(0, newlineIdx + 1);

                if (line.startsWith("/")) {
                    line = line.substring(1);
                }
                for (String prefix : prefixes) {
                    if (line.startsWith(prefix)) {
                        return line;
                    }
                }
            }
        }
        return null;
    }
}
