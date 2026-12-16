package com.imet.device;

import com.imet.Console;
import com.imet.plugin.PluginTest;
import jssc.SerialPort;
import jssc.SerialPortException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Manages the serial connection to an iMet-X4 Hub over J1.
 * <p>
 * The connection is opened at 115200 baud, 8-N-1, no flow control.
 * This class owns the port; verifying that an X4 is actually on the other
 * end is delegated to the X4 plugin, which is handed the open port as a
 * {@link com.imet.plugin.PluginTransport}.
 * <p>
 * Once connected, the port remains open, and commands to the device go
 * through the plugin ({@link #getPlugin}).  Call {@link #disconnect()} to
 * release the port.
 * <p>
 * Once the port is open, a reader thread is the only thing that reads it.
 * It passes every received chunk to the plugin's transport, then to the
 * listeners added with {@link #addReceiveListener}.
 */
public class X4Connection implements AutoCloseable {

    private static final int BAUD_RATE       = SerialPort.BAUDRATE_115200;
    private static final int DATA_BITS       = SerialPort.DATABITS_8;
    private static final int STOP_BITS       = SerialPort.STOPBITS_1;
    private static final int PARITY          = SerialPort.PARITY_NONE;
    private static final int FLOW_CONTROL    = SerialPort.FLOWCONTROL_NONE;

    /** Time to let the FTDI chip settle after opening the port. */
    private static final int POST_OPEN_DELAY_MS = 50;

    /** Polling interval of the reader thread while no bytes are waiting. */
    private static final int POLL_INTERVAL_MS = 20;

    /** How long {@link #disconnect} waits for the reader thread to stop. */
    private static final int READER_STOP_TIMEOUT_MS = 500;

    private SerialPort serialPort;

    /** Reads J1 while connected; null when disconnected. */
    private Thread readerThread;

    /** The plugin's view of the port, fed by the reader; null when closed. */
    private SerialPortTransport transport;

    /** Called on the reader thread with each chunk of bytes received. */
    private final List<Consumer<byte[]>> receiveListeners = new CopyOnWriteArrayList<>();

    /** Told everything sent on J1. */
    private final List<Consumer<byte[]>> sendListeners = new CopyOnWriteArrayList<>();

    /** Device plugin that verifies the device once the port is open. */
    private final PluginTest plugin;

    /** Notices the port going away under the connection. */
    private final PortLoss loss = new PortLoss("J1");

    /**
     * The device's configuration as read by {@link #readSettings}; null
     * until then and after a disconnect.
     */
    private volatile X4Settings settings;

    /**
     * @param plugin the loaded X4 plugin; it is given access to the port
     *               on {@link #connect} and released on {@link #disconnect}
     */
    public X4Connection(PluginTest plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    /**
     * Opens the specified serial port and asks the plugin to verify the
     * device ({@link PluginTest#startComm}).
     *
     * @param portName system port name, e.g. "COM9" or "/dev/ttyUSB0"
     * @throws IOException if the port cannot be opened or the plugin
     *                     rejects the device
     */
    public void connect(String portName) throws IOException {
        if (serialPort != null && serialPort.isOpened()) {
            throw new IOException("Already connected to " + serialPort.getPortName()
                    + ". Disconnect first.");
        }

        Console.log("J1 opening " + portName + " at " + BAUD_RATE + " 8-N-1");
        SerialPort port = new SerialPort(portName);
        try {
            port.openPort();
            port.setParams(BAUD_RATE, DATA_BITS, STOP_BITS, PARITY);
            port.setFlowControlMode(FLOW_CONTROL);

            Thread.sleep(POST_OPEN_DELAY_MS);
            Console.log("J1 port open");

        } catch (SerialPortException e) {
            Console.log("J1 open failed: " + e.getExceptionType());
            closeQuietly(port);
            throw new IOException("Failed to open " + portName + ": "
                    + e.getExceptionType(), e);

        } catch (InterruptedException e) {
            closeQuietly(port);
            Thread.currentThread().interrupt();
            throw new IOException("Connection interrupted.", e);
        }

        // The port is open. Start the reader before anything else reads:
        // from here on it is the only reader, and the plugin's transport
        // gets its bytes from it.
        SerialPortTransport opened = new SerialPortTransport(port, "J1");
        transport = opened;
        opened.setWriteFailureListener(why -> lost(opened, why));
        transport.setWriteListener(data -> {
            for (Consumer<byte[]> listener : sendListeners) {
                listener.accept(data);
            }
        });
        startReader(port, transport);

        // Let the plugin check that an X4 is on it. Any failure from the
        // plugin must still release the port.
        try {
            Console.log("J1 plugin startComm (ACK handshake)");
            plugin.setTransport(transport);
            plugin.startComm();
            Console.log("J1 plugin verified the device");
        } catch (IOException | RuntimeException e) {
            Console.log("J1 plugin rejected the device: " + e);
            plugin.stopComm();
            release(port);
            throw new IOException(portName + ": " + e.getMessage(), e);
        } catch (AbstractMethodError e) {
            // plugins/X4Plugin.jar was built against the old PluginTest.
            Console.log("J1 plugin is out of date: " + e);
            release(port);
            throw new IOException("The X4 plugin is out of date. Rebuild "
                    + "X4Plugin.jar and copy it into the plugins folder.", e);
        }

        this.serialPort = port;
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

    /**
     * Registers a listener for everything received on J1, exactly as it
     * arrives. It is called on the reader thread, so a Swing listener must
     * hand the bytes to the EDT itself.
     */
    public void addReceiveListener(Consumer<byte[]> listener) {
        receiveListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeReceiveListener(Consumer<byte[]> listener) {
        receiveListeners.remove(listener);
    }

    /**
     * Registers a listener for everything sent on J1, exactly as sent. It
     * is called on whichever thread is sending, so a Swing listener must
     * hand the bytes to the EDT itself. Add it before {@link #connect} to
     * be told of the handshake too.
     */
    public void addSendListener(Consumer<byte[]> listener) {
        sendListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * Returns the plugin that talks to the device on this connection. Its
     * message calls work only while connected.
     */
    public PluginTest getPlugin() {
        return plugin;
    }

    /**
     * Reads the device's configuration through the plugin and keeps it for
     * {@link #getSettings} (SoW #14). Takes a second or so, longer if the
     * device is slow to answer, so don't call it on the EDT. Never throws:
     * settings that could not be read are listed in
     * {@link X4Settings#missing()}.
     */
    public X4Settings readSettings() {
        Console.log("J1 reading the X4's settings");
        X4Settings read = X4SettingsReader.read(plugin);
        settings = read;
        return read;
    }

    /** How many times {@link #configure} sends what the device lacks. */
    private static final int CONFIGURE_PASSES = 3;

    /**
     * Brings the device to the given settings (SoW #26): sends the ones
     * that differ from what the device was last known to hold, reads all
     * its settings back, and repeats for any that still differ. Settings
     * not fully read are read again first, and nothing is sent unless
     * they all can be. The device's settings as last read are kept for
     * {@link #getSettings}.
     * Takes from a few seconds to tens of seconds, depending on how much
     * changes and how fast the device answers, so don't call it on the
     * EDT. Never throws.
     *
     * @param wanted the settings to write, from {@link X4Settings#toWrite}
     * @return the settings the device does not now hold as asked, by name;
     *         empty if it holds them all. If {@link #getSettings} is then
     *         incomplete, they could not be read rather than were refused.
     */
    public List<String> configure(X4Settings wanted) {
        Console.log("J1 configuring the X4");
        X4Settings now = settings;
        boolean fresh = false;
        boolean wrote = false;
        List<String> refused;

        for (int pass = 1; ; pass++) {
            if (now == null || !now.isComplete()) {
                if (!fresh) {
                    now = readSettings();
                    fresh = true;
                }
                if (!now.isComplete()) {
                    // Can't tell what it holds; don't write blind.
                    refused = X4SettingsWriter.differences(wanted, now);
                    break;
                }
            }
            refused = wrote ? X4SettingsWriter.unconfirmed(wanted, now)
                    : X4SettingsWriter.differences(wanted, now);
            if (refused.isEmpty() && !fresh) {
                // The device may have been changed since it was last read.
                now = readSettings();
                fresh = true;
                continue;
            }
            if (refused.isEmpty() || pass > CONFIGURE_PASSES) {
                break;
            }
            Console.log("J1 sending (pass " + pass + "): " + String.join(", ", refused));
            X4SettingsWriter.write(plugin, wanted, refused);
            wrote = true;
            now = readSettings();
            fresh = true;
        }

        if (refused.isEmpty()) {
            Console.log("X4 configured");
        } else {
            Console.log("X4 does not hold: " + String.join(", ", refused));
        }
        return refused;
    }

    // ── The microSD card (SoW #35, #36) ─────────────────────────────────────

    /** What the X4 said to an erase. */
    public enum CardErase {
        /** The X4 said the erase is complete. */
        ERASED,
        /** The X4 said no card is detected. */
        NO_CARD,
        /** The X4 refused because it is publishing data; nothing is erased. */
        PUBLISHING_ON,
        /** The X4 said none of those in time. */
        NO_REPLY
    }

    /**
     * How an {@link #eraseCard} went.
     *
     * @param erase             what the X4 said to the last erase it was sent
     * @param publishingLeftOff true if data publishing was turned off for
     *                          the erase and the X4 does not confirm it is
     *                          back on
     */
    public record CardEraseResult(CardErase erase, boolean publishingLeftOff) { }

    /** How many times {@link #eraseCard} turns publishing off, or back on. */
    private static final int PUBLISHING_ATTEMPTS = 2;

    /**
     * Erases the log on the X4's microSD card (SoW #35) and waits for the
     * X4 to say how it went, so don't call it on the EDT. Never throws.
     * <p>
     * An X4 refuses to erase while it is publishing data, which is how it
     * ships. So when the X4 refuses for that reason, publishing is turned
     * off, the erase is sent again, and publishing is turned back on
     * whatever came of the erase. That takes a few seconds: the X4 never
     * acknowledges an assignment, so each needs time to be taken, and the
     * last is read back.
     */
    public CardEraseResult eraseCard() {
        Console.log("J1 erasing the card");
        CardErase erase = eraseCardOnce();
        if (erase != CardErase.PUBLISHING_ON) {
            return new CardEraseResult(erase, false);
        }

        boolean restored;
        try {
            for (int attempt = 1; attempt <= PUBLISHING_ATTEMPTS
                    && erase == CardErase.PUBLISHING_ON; attempt++) {
                Console.log("J1 turning data publishing off to erase the card");
                plugin.messageType_c(ascii("toggleDataPublishing=0"));
                erase = eraseCardOnce();
            }
        } finally {
            restored = turnPublishingBackOn();
        }
        return new CardEraseResult(erase, !restored);
    }

    /** Sends one erase and returns what the X4 said to it. */
    private CardErase eraseCardOnce() {
        byte[] answer = plugin.messageType_q(ascii("eraseSDCardData"));
        String text = (answer == null) ? "" : new String(answer, StandardCharsets.US_ASCII);
        CardErase result = switch (text) {
            case "1" -> CardErase.ERASED;
            case "0" -> CardErase.NO_CARD;
            case "2" -> CardErase.PUBLISHING_ON;
            default -> CardErase.NO_REPLY;
        };
        Console.log("J1 card erase: " + result);
        return result;
    }

    /**
     * Turns data publishing on and asks the X4 whether it is.
     *
     * @return true once the X4 says it is on
     */
    private boolean turnPublishingBackOn() {
        for (int attempt = 1; attempt <= PUBLISHING_ATTEMPTS; attempt++) {
            Console.log("J1 turning data publishing back on");
            plugin.messageType_c(ascii("toggleDataPublishing=1"));
            byte[] answer = plugin.messageType_q(ascii("toggleDataPublishing"));
            if (answer != null && new String(answer, StandardCharsets.US_ASCII).equals("1")) {
                return true;
            }
        }
        Console.log("J1 the X4 does not say data publishing is back on");
        return false;
    }

    /**
     * Asks the X4 how much is in the log on its microSD card. May take a
     * couple of seconds, so don't call it on the EDT. Never throws.
     *
     * @return the size in bytes; -1 if the X4 detects no card; or
     *         {@code null} if the X4 gave no answer that can be read
     */
    public Long cardDataSize() {
        byte[] answer = plugin.messageType_q(ascii("sdCardDataSize"));
        if (answer == null) {
            return null;
        }
        try {
            return Long.parseLong(new String(answer, StandardCharsets.US_ASCII).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Has the X4 send the log on its microSD card (SoW #36). It arrives
     * on J1 in place of data lines, so a receive listener gets it; see
     * {@link CardDownload}. Returns once the request is sent. Never
     * throws.
     */
    public void startCardData() {
        Console.log("J1 asking for the card's data");
        plugin.messageType_c(ascii("getSDCardData"));
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Returns the configuration from the last {@link #readSettings} or
     * {@link #configure}, or {@code null} if it hasn't been read on this
     * connection.
     */
    public X4Settings getSettings() {
        return settings;
    }

    /** Closes the serial port if open. Safe to call multiple times. */
    public void disconnect() {
        settings = null;
        if (serialPort != null) {
            Console.log("J1 closing " + serialPort.getPortName());
            // The plugin goes first, while the reader still runs, in case
            // it wants a last exchange with the device.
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

    // ────────────────────────────────────────────────────────────────────────
    //  Internal helpers
    // ────────────────────────────────────────────────────────────────────────

    private void startReader(SerialPort port, SerialPortTransport transport) {
        readerThread = new Thread(() -> readLoop(port, transport), "imet-j1-reader");
        readerThread.setDaemon(true);
        readerThread.start();
        Console.log("J1 reader started");
    }

    /** Stops the reader thread; it must not be reading when the port closes. */
    private void stopReader() {
        Thread reader = readerThread;
        readerThread = null;
        if (reader == null) {
            return;
        }
        reader.interrupt();
        try {
            reader.join(READER_STOP_TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (reader.isAlive()) {
            Console.log("J1 reader did not stop within "
                    + READER_STOP_TIMEOUT_MS + " ms");
        }
    }

    /** How long {@link #stopPlugin} lets the plugin finish what it is doing. */
    private static final int STOP_COMM_WAIT_MS = 500;

    /**
     * Has the plugin stop using the port. A plugin in the middle of a
     * call takes this only once the call returns, which can be half a
     * minute for an erase; rather than wait that out, the call is cut
     * short by ending its transport.
     */
    private void stopPlugin() {
        Thread stopper = new Thread(plugin::stopComm, "imet-j1-stop");
        stopper.setDaemon(true);
        stopper.start();
        try {
            stopper.join(STOP_COMM_WAIT_MS);
            if (stopper.isAlive() && transport != null) {
                Console.log("J1 plugin is busy; cutting its call short");
                transport.close();
                stopper.join(STOP_COMM_WAIT_MS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Stops the reader, ends the plugin's transport, and closes the port. */
    private void release(SerialPort port) {
        stopReader();
        if (transport != null) {
            transport.close();
            transport = null;
        }
        closeQuietly(port);
    }

    /**
     * Reader thread body: polls the port and passes each chunk to the
     * plugin's transport and the receive listeners. Runs until interrupted
     * by {@link #stopReader} or a serial error.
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
                        Console.log("J1 receive listener failed: " + e);
                    }
                }
            }
        } catch (InterruptedException e) {
            // stopReader() asked us to stop.
        } catch (SerialPortException e) {
            Console.log("J1 reader stopped: " + e.getExceptionType());
            lost(transport, "reading failed: " + e.getExceptionType());
            return;
        }
        Console.log("J1 reader stopped");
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

    /** Best-effort port close; swallows exceptions. */
    private static void closeQuietly(SerialPort port) {
        try {
            if (port != null && port.isOpened()) {
                port.closePort();
            }
        } catch (SerialPortException ignored) {
        }
    }
}