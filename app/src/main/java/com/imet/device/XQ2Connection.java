package com.imet.device;

import com.imet.Console;
import com.imet.plugin.PluginTest;
import jssc.SerialPort;
import jssc.SerialPortException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Manages the serial connection to an iMet-XQ2 (SoW #10): 57600 baud,
 * 8-N-1, no flow control.
 * <p>
 * It works as {@link X4Connection} does. This class owns the port; a
 * reader thread is the only thing that reads it, and passes every chunk
 * to the plugin's transport and then to the receive listeners. Commands
 * go through the XQ2 plugin, which is given the port as a
 * {@link com.imet.plugin.PluginTransport} and checks that an XQ2 is on it
 * by asking for its serial number (SoW #41).
 * <p>
 * The port handling is a copy of X4Connection's rather than shared with
 * it, so as not to disturb the X4 while it is in QA.
 */
public class XQ2Connection implements AutoCloseable {

    private static final int BAUD_RATE = SerialPort.BAUDRATE_57600;

    /** Time to let the FTDI chip settle after opening the port. */
    private static final int POST_OPEN_DELAY_MS = 50;

    /** Polling interval of the reader thread while no bytes are waiting. */
    private static final int POLL_INTERVAL_MS = 20;

    /** How long {@link #disconnect} waits for the reader thread to stop. */
    private static final int READER_STOP_TIMEOUT_MS = 500;

    private SerialPort serialPort;
    private Thread readerThread;
    private SerialPortTransport transport;

    /** Called on the reader thread with each chunk of bytes received. */
    private final List<Consumer<byte[]>> receiveListeners = new CopyOnWriteArrayList<>();

    /** Told everything sent. */
    private final List<Consumer<byte[]>> sendListeners = new CopyOnWriteArrayList<>();

    private final PluginTest plugin;

    /** Notices the port going away under the connection. */
    private final PortLoss loss = new PortLoss("XQ2");

    /** The device's settings as last read; null until then and after a disconnect. */
    private volatile XQ2Settings settings;

    /**
     * @param plugin an XQ2 plugin object of this connection's own
     */
    public XQ2Connection(PluginTest plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    /**
     * Opens the port and has the plugin check that an XQ2 answers.
     *
     * @param portName system port name, e.g. "COM9" or "/dev/ttyUSB0"
     * @throws IOException if the port cannot be opened or no XQ2 answers
     */
    public void connect(String portName) throws IOException {
        if (serialPort != null && serialPort.isOpened()) {
            throw new IOException("Already connected to " + serialPort.getPortName()
                    + ". Disconnect first.");
        }

        Console.log("XQ2 opening " + portName + " at 57600 8-N-1");
        SerialPort port = new SerialPort(portName);
        try {
            port.openPort();
            port.setParams(BAUD_RATE, SerialPort.DATABITS_8, SerialPort.STOPBITS_1,
                    SerialPort.PARITY_NONE);
            port.setFlowControlMode(SerialPort.FLOWCONTROL_NONE);
            Thread.sleep(POST_OPEN_DELAY_MS);
        } catch (SerialPortException e) {
            Console.log("XQ2 open failed: " + e.getExceptionType());
            closeQuietly(port);
            throw new IOException("Failed to open " + portName + ": "
                    + e.getExceptionType(), e);
        } catch (InterruptedException e) {
            closeQuietly(port);
            Thread.currentThread().interrupt();
            throw new IOException("Connection interrupted.", e);
        }

        // The reader starts before anything else reads: from here on it
        // is the only reader, and the plugin gets its bytes from it.
        SerialPortTransport opened = new SerialPortTransport(port, "XQ2");
        transport = opened;
        opened.setWriteFailureListener(why -> lost(opened, why));
        transport.setWriteListener(data -> {
            for (Consumer<byte[]> listener : sendListeners) {
                listener.accept(data);
            }
        });
        readerThread = new Thread(() -> readLoop(port, transport), "imet-xq2-reader");
        readerThread.setDaemon(true);
        readerThread.start();

        try {
            plugin.setTransport(transport);
            plugin.startComm();
            Console.log("XQ2 plugin verified the device");
        } catch (IOException | RuntimeException e) {
            Console.log("XQ2 plugin rejected the device: " + e);
            plugin.stopComm();
            release(port);
            throw new IOException(portName + ": " + e.getMessage(), e);
        }
        this.serialPort = port;
    }

    /**
     * Registers a listener for everything received, exactly as it
     * arrives. It is called on the reader thread, so a Swing listener
     * must hand the bytes to the EDT itself.
     */
    public void addReceiveListener(Consumer<byte[]> listener) {
        receiveListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * @param listener called once if the port stops working while
     *                 connected (its cable was pulled out). It runs on
     *                 the reader thread or whichever thread was sending,
     *                 so a Swing listener must hand over to the EDT. Set
     *                 it before {@link #connect}. The port is still held
     *                 then: call {@link #disconnect} to release it.
     */
    public void setLostListener(Runnable listener) {
        loss.setListener(listener);
    }

    /** Returns {@code true} once the port has stopped working. */
    public boolean isLost() {
        return loss.isLost();
    }

    public void removeReceiveListener(Consumer<byte[]> listener) {
        receiveListeners.remove(listener);
    }

    /**
     * Registers a listener for everything sent, exactly as sent, called
     * on whichever thread is sending. Add it before {@link #connect} to be
     * told of the first exchange too.
     */
    public void addSendListener(Consumer<byte[]> listener) {
        sendListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * Reads the device's settings through the plugin and keeps them for
     * {@link #getSettings} (SoW #43). Takes well under a second on a real
     * XQ2, but don't call it on the EDT. Never throws: a setting that
     * could not be read is named in {@link XQ2Settings#missing()}.
     */
    public XQ2Settings readSettings() {
        Console.log("XQ2 reading the settings");
        unansweredInARow = 0;
        List<String> missing = new ArrayList<>();
        String serial = query("serialNumber", "Serial Number", missing);
        String rate = query("dataRate", "Data Interval", missing);
        String mode = query("loggingMode", "Logging Mode", missing);
        String offset = query("humidityOffset", "Humidity Offset", missing);
        String[] coefficients = new String[4];
        for (int i = 0; i < 4; i++) {
            coefficients[i] = query("steinhartCoefficient" + i, "Coefficient " + i, missing);
        }
        XQ2Settings read = new XQ2Settings(serial, rate, mode, offset,
                Arrays.asList(coefficients), List.copyOf(missing));
        settings = read;
        return read;
    }

    private String query(String message, String label, List<String> missing) {
        // After two in a row go unanswered the device isn't there; don't
        // wait out a timeout for each of the rest.
        if (unansweredInARow >= 2) {
            missing.add(label);
            return null;
        }
        byte[] answer = plugin.messageType_q(message.getBytes(StandardCharsets.US_ASCII));
        if (answer == null) {
            unansweredInARow++;
            missing.add(label);
            return null;
        }
        unansweredInARow = 0;
        return new String(answer, StandardCharsets.US_ASCII).trim();
    }

    /** Queries in a row that got no answer; see {@link #query}. */
    private int unansweredInARow;

    /**
     * How full the device's memory is (SoW #55).
     *
     * @param usage   /MEM? as the device reports it, e.g. {@code 0999}
     * @param packets /CNT?, the number of data points stored
     */
    public record Memory(String usage, String packets) { }

    /**
     * Asks the device how full its memory is. Don't call it on the EDT.
     * Never throws; a value that got no answer is {@code null}.
     */
    public Memory readMemory() {
        return new Memory(ask("memoryUsage"), ask("packetCount"));
    }

    /**
     * Brings the device to the given settings (SoW #44): sends the ones
     * that differ from what it holds, saves them (/SAV), and reads all the
     * settings back. Only what differs is sent, because writing a
     * coefficient back is not harmless: the device cuts it to seven
     * digits each time. Settings not fully read are read again first, and
     * nothing is sent unless they all can be. Don't call it on the EDT.
     * Never throws.
     *
     * @param wanted the settings to write; every value must be given
     * @return the settings the device does not now hold as asked, by
     *         name; empty if it holds them all. If {@link #getSettings}
     *         is then incomplete, they could not be read rather than were
     *         refused. See also {@link #isSaveOwed}.
     */
    public List<String> configure(XQ2Settings wanted) {
        Console.log("XQ2 configuring");
        XQ2Settings now = settings;
        if (now == null || !now.isComplete()) {
            now = readSettings();
        }
        List<String> lacking = wanted.differencesFrom(now);
        if (!now.isComplete()) {
            Console.log("XQ2 settings not fully read; nothing sent");
            return lacking;
        }
        if (lacking.isEmpty()) {
            if (saveOwed) {
                save();
            } else {
                Console.log("XQ2 already holds these settings");
            }
            return lacking;
        }
        Console.log("XQ2 sending: " + String.join(", ", lacking));
        if (lacking.contains(XQ2Settings.SERIAL_NUMBER)) {
            command("serialNumber=" + wanted.serialNumber());
        }
        if (lacking.contains(XQ2Settings.DATA_INTERVAL)) {
            command("dataRate=" + wanted.dataRate());
        }
        if (lacking.contains(XQ2Settings.LOGGING_MODE)) {
            command("loggingMode=" + wanted.loggingMode());
        }
        if (lacking.contains(XQ2Settings.HUMIDITY_OFFSET)) {
            command("humidityOffset=" + wanted.humidityOffset());
        }
        for (int i = 0; i < 4; i++) {
            if (lacking.contains(XQ2Settings.coefficientName(i))) {
                command("steinhartCoefficient" + i + "=" + wanted.coefficients().get(i));
            }
        }
        save();

        List<String> refused = wanted.unconfirmedBy(readSettings());
        Console.log(refused.isEmpty() ? "XQ2 configured"
                : "XQ2 does not hold: " + String.join(", ", refused));
        return refused;
    }

    /** How many times {@link #save} sends /SAV. */
    private static final int SAVE_ATTEMPTS = 2;

    /** True while settings sent to the device have not been saved by it. */
    private volatile boolean saveOwed;

    /**
     * Has the device save its settings, without which it forgets them at
     * its next restart.
     */
    private void save() {
        saveOwed = true;
        for (int attempt = 1; attempt <= SAVE_ATTEMPTS && saveOwed; attempt++) {
            saveOwed = !"1".equals(ask("saveConfiguration"));
        }
        if (saveOwed) {
            Console.log("XQ2 did not confirm the save");
        }
    }

    /**
     * Whether the device holds settings from {@link #configure} that it
     * did not confirm saving, and so would lose at a restart. The next
     * {@link #configure} sends the save again.
     */
    public boolean isSaveOwed() {
        return saveOwed;
    }

    /** Starts (/STA) or stops (/STP) the data stream (SoW #45). Not on the EDT. */
    public void setDataStream(boolean on) {
        command("toggleDataStream=" + (on ? "1" : "0"));
    }

    /**
     * Restarts the XQ2 (SoW #47), waits for it to come back, and reads
     * its settings again. It streams data after a restart whatever it was
     * doing before. Takes about five seconds; not on the EDT.
     */
    public XQ2Settings restart() {
        Console.log("XQ2 restarting");
        saveOwed = false; // what wasn't saved is gone
        command("restartDevice");
        try {
            // Data lines started again 3.6 s after /RST on a real XQ2.
            Thread.sleep(RESTART_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return readSettings();
    }

    /** How long {@link #restart} waits before asking the XQ2 anything. */
    private static final int RESTART_WAIT_MS = 5000;

    /**
     * Has the XQ2 send its memory in binary (SoW #54). It arrives on the
     * port for a receive listener to take; see {@link XQ2MemoryDownload}.
     * Stop the data stream first. Returns once the request is sent.
     */
    public void startMemoryData() {
        Console.log("XQ2 asking for the memory");
        command("getMemoryData");
    }

    /**
     * Erases the XQ2's memory and waits for it to finish, which took 64 s
     * for a full memory; the XQ2 sends and answers nothing meanwhile. Not
     * on the EDT.
     */
    public void eraseMemory() {
        Console.log("XQ2 erasing the memory");
        command("eraseMemory");
    }

    private void command(String command) {
        plugin.messageType_c(command.getBytes(StandardCharsets.US_ASCII));
    }

    private String ask(String message) {
        byte[] answer = plugin.messageType_q(message.getBytes(StandardCharsets.US_ASCII));
        return (answer == null) ? null : new String(answer, StandardCharsets.US_ASCII).trim();
    }

    /**
     * Returns the settings from the last {@link #readSettings}, or
     * {@code null} if they haven't been read on this connection.
     */
    public XQ2Settings getSettings() {
        return settings;
    }

    /** Returns the plugin that talks to the device on this connection. */
    public PluginTest getPlugin() {
        return plugin;
    }

    /** Closes the port. Safe to call when not connected. */
    public void disconnect() {
        settings = null;
        if (serialPort != null) {
            Console.log("XQ2 closing " + serialPort.getPortName());
            stopPlugin();
            release(serialPort);
            serialPort = null;
        }
    }

    /** Returns {@code true} if the port is currently open. */
    public boolean isConnected() {
        return serialPort != null && serialPort.isOpened();
    }

    /** Returns the name of the connected port, or {@code null}. */
    public String getPortName() {
        return serialPort != null ? serialPort.getPortName() : null;
    }

    @Override
    public void close() {
        disconnect();
    }

    // ── Internal helpers ────────────────────────────────────────────────────

    /** How long {@link #stopPlugin} lets the plugin finish what it is doing. */
    private static final int STOP_COMM_WAIT_MS = 500;

    /**
     * Has the plugin stop using the port. A plugin in the middle of a
     * call takes this only once the call returns, which can be two
     * minutes for an erase; rather than wait that out, the call is cut
     * short by ending its transport.
     */
    private void stopPlugin() {
        Thread stopper = new Thread(plugin::stopComm, "imet-xq2-stop");
        stopper.setDaemon(true);
        stopper.start();
        try {
            stopper.join(STOP_COMM_WAIT_MS);
            if (stopper.isAlive() && transport != null) {
                Console.log("XQ2 plugin is busy; cutting its call short");
                transport.close();
                stopper.join(STOP_COMM_WAIT_MS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Stops the reader, ends the plugin's transport, and closes the port. */
    private void release(SerialPort port) {
        Thread reader = readerThread;
        readerThread = null;
        if (reader != null) {
            reader.interrupt();
            try {
                reader.join(READER_STOP_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (transport != null) {
            transport.close();
            transport = null;
        }
        closeQuietly(port);
    }

    /**
     * Reader thread body: passes each chunk to the plugin's transport and
     * the receive listeners, until interrupted or a serial error.
     */
    private void readLoop(SerialPort port, SerialPortTransport transport) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                int available = port.getInputBufferBytesCount();
                if (available < 0) {
                    // jSSC's way of saying the port has gone.
                    lost(transport, "the port no longer answers");
                    break;
                }
                if (available == 0) {
                    Thread.sleep(POLL_INTERVAL_MS);
                    continue;
                }
                byte[] chunk = port.readBytes(available);
                transport.receive(chunk);
                for (Consumer<byte[]> listener : receiveListeners) {
                    try {
                        listener.accept(chunk);
                    } catch (RuntimeException e) {
                        Console.log("XQ2 receive listener failed: " + e);
                    }
                }
            }
        } catch (InterruptedException e) {
            // release() asked us to stop.
        } catch (SerialPortException e) {
            Console.log("XQ2 reader stopped: " + e.getExceptionType());
            lost(transport, "reading failed: " + e.getExceptionType());
        }
    }

    /**
     * The port has stopped working. Ends the plugin's transport, so that
     * a call waiting on the device fails now rather than at its timeout,
     * and tells the lost listener.
     */
    private void lost(SerialPortTransport transport, String why) {
        transport.close();
        loss.report(why);
    }

    private static void closeQuietly(SerialPort port) {
        try {
            if (port != null && port.isOpened()) {
                port.closePort();
            }
        } catch (SerialPortException ignored) {
        }
    }
}
