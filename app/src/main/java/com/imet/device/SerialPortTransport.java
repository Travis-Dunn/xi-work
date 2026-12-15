package com.imet.device;

import com.imet.Console;
import com.imet.plugin.PluginTransport;
import jssc.SerialPort;
import jssc.SerialPortException;

import java.io.IOException;

/**
 * Exposes an already-open jSSC {@link SerialPort} to a plugin as a
 * {@link PluginTransport}.
 * <p>
 * This class never opens or closes the port. The owner (e.g.
 * {@link X4Connection}) does that, and stops handing this object to the
 * plugin once the port is closed.
 * <p>
 * Writes go straight to the port. Reads do not: the owner's reader thread
 * is the only thing that reads the port, and it passes what it receives to
 * {@link #receive}. This class keeps the most recent
 * {@value #BUFFER_SIZE} bytes for the plugin to read; when the plugin
 * isn't reading, older bytes are dropped.
 */
class SerialPortTransport implements PluginTransport {

    /** Bytes kept for the plugin; at least a few seconds of streamed data. */
    static final int BUFFER_SIZE = 64 * 1024;

    private final SerialPort port;

    /** Prefix for console log lines, e.g. "J1". */
    private final String label;

    /* Ring buffer of received bytes, guarded by this object's monitor. */
    private final byte[] buffer = new byte[BUFFER_SIZE];
    private int start;
    private int count;

    /** Set by {@link #close}; reads fail from then on. */
    private boolean closed;

    /** Told each chunk written, after it has gone out; may be null. */
    private volatile java.util.function.Consumer<byte[]> writeListener;

    SerialPortTransport(SerialPort port, String label) {
        this.port = port;
        this.label = label;
    }

    /** Told why, when a write doesn't go out; may be null. */
    private volatile java.util.function.Consumer<String> writeFailureListener;

    /** Sets who is told when a write fails. Called on the writing thread. */
    void setWriteFailureListener(java.util.function.Consumer<String> listener) {
        this.writeFailureListener = listener;
    }

    private void writeFailed(String why) {
        java.util.function.Consumer<String> listener = writeFailureListener;
        if (listener != null) {
            listener.accept(why);
        }
    }

    /** Sets who is told of each write. Called on the writing thread. */
    void setWriteListener(java.util.function.Consumer<byte[]> listener) {
        this.writeListener = listener;
    }

    /**
     * Called by the owner's reader thread with each chunk received. Drops
     * the oldest bytes if the buffer is full.
     */
    synchronized void receive(byte[] data) {
        for (byte b : data) {
            if (count == buffer.length) {
                start = (start + 1) % buffer.length;
                count--;
            }
            buffer[(start + count) % buffer.length] = b;
            count++;
        }
        notifyAll();
    }

    /**
     * Called by the owner before it closes the port. Wakes any read that is
     * waiting, which then fails.
     */
    synchronized void close() {
        closed = true;
        notifyAll();
    }

    @Override
    public int write(byte[] data) throws IOException {
        try {
            Console.log(label + " plugin TX " + Console.escape(data));
            // jSSC returns false, rather than throwing, when the port
            // doesn't take the bytes: its cable has been pulled out.
            if (!port.writeBytes(data)) {
                Console.log(label + " plugin TX failed");
                writeFailed("a write failed");
                throw new IOException("Serial error: the port did not take the bytes.");
            }
            java.util.function.Consumer<byte[]> listener = writeListener;
            if (listener != null) {
                listener.accept(data);
            }
            return data.length;
        } catch (SerialPortException e) {
            writeFailed("a write failed: " + e.getExceptionType());
            throw new IOException("Serial error: " + e.getExceptionType(), e);
        }
    }

    @Override
    public synchronized byte[] read(int maxBytes, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        try {
            while (count == 0) {
                if (closed) {
                    throw new IOException("Connection closed.");
                }
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    Console.log(label + " plugin RX nothing within "
                            + timeoutMs + " ms");
                    return new byte[0];
                }
                wait(remaining);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Read interrupted.", e);
        }

        byte[] chunk = new byte[Math.min(count, maxBytes)];
        for (int i = 0; i < chunk.length; i++) {
            chunk[i] = buffer[(start + i) % buffer.length];
        }
        start = (start + chunk.length) % buffer.length;
        count -= chunk.length;

        Console.log(label + " plugin RX " + Console.escape(chunk));
        return chunk;
    }

    @Override
    public synchronized int available() {
        return count;
    }

    @Override
    public synchronized void flush() {
        if (count > 0) {
            // Streamed data can fill the buffer between plugin calls, so
            // log the size; the J1 terminal shows the bytes themselves.
            Console.log(label + " plugin flush discarded " + count + " bytes");
            start = 0;
            count = 0;
        }
    }

    @Override
    public synchronized boolean isConnected() {
        return !closed && port.isOpened();
    }
}
