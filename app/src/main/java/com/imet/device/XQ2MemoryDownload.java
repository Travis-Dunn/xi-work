package com.imet.device;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The XQ2's memory being read out (/RDB) and saved as a CSV file (SoW
 * #54).
 *
 * <p>The XQ2 sends its memory as binary packets of
 * {@value XQ2Packet#BINARY_SIZE} bytes with nothing before, between or
 * after them, at a steady 144 packets a second; then it simply stops.
 * (This is with the data stream stopped first, as it must be: with it on,
 * data lines follow the last packet.) So the end is recognised by a
 * pause: once anything has arrived, {@value #END_QUIET_MS} ms of silence
 * is the end. If nothing arrives at all within {@value #START_TIMEOUT_MS}
 * ms, the read has failed.
 *
 * <p>/CNT? beforehand says how many packets to expect. The XQ2 goes on
 * logging, so one or two more than that can arrive; they are saved too.
 *
 * <p>Safe to use from more than one thread: bytes arrive on the
 * connection's reader thread while the screen asks for progress.
 */
public final class XQ2MemoryDownload implements Closeable {

    /** How a download stands. */
    public enum State {
        /** More may come. */
        RECEIVING,
        /** The XQ2 has stopped sending. */
        ENDED,
        /** The XQ2 never started sending. */
        NOTHING_RECEIVED
    }

    /* The header rows SoW #54 gives, without the stray spaces its text has
       after some commas. */
    static final String HEADER_NAMES =
            "UTC Date,UTC Time,Pressure,Air Temp,Rel Hum,Hum Temp,Latitude,Longitude,"
                    + "Altitude ASL,Satellites";
    static final String HEADER_UNITS = "MM/DD/YYYY,HH:MM:SS,mB,C,%,C,deg,deg,m,N/A";

    /** Silence this long, once anything has arrived, is the end. */
    static final long END_QUIET_MS = 1500;

    /** Silence this long from the start means the XQ2 isn't sending. */
    static final long START_TIMEOUT_MS = 5000;

    private final Path file;
    private final long expected;
    private final BufferedWriter out;

    /** The bytes of a packet not yet complete. */
    private final byte[] partial = new byte[XQ2Packet.BINARY_SIZE];
    private int partialLength;

    private long packets;
    private long bytes;
    private long lastActivityMs;
    private boolean discarding;
    private boolean closed;

    /**
     * Creates the file, replacing any file already there, and writes the
     * header. Have this in place before sending /RDB.
     *
     * @param expected the packet count /CNT? reported
     * @throws IOException if the file can't be created
     */
    public XQ2MemoryDownload(Path file, long expected) throws IOException {
        this(file, expected, nowMs());
    }

    XQ2MemoryDownload(Path file, long expected, long nowMs) throws IOException {
        this.file = file;
        this.expected = expected;
        this.out = Files.newBufferedWriter(file, StandardCharsets.US_ASCII);
        this.lastActivityMs = nowMs;
        out.write(HEADER_NAMES + "\r\n" + HEADER_UNITS + "\r\n");
    }

    /** The file being written. */
    public Path file() {
        return file;
    }

    /** The packet count /CNT? reported. */
    public long expected() {
        return expected;
    }

    /** How many packets have been saved. */
    public synchronized long packets() {
        return packets;
    }

    /** Bytes left over that don't make a whole packet; 0 if all is well. */
    public synchronized int leftoverBytes() {
        return partialLength;
    }

    /**
     * Stops saving. The XQ2 can't be told to stop sending, so bytes keep
     * coming and must still be taken in, for {@link #state} to see the
     * end; they are thrown away.
     */
    public synchronized void stopSaving() {
        discarding = true;
    }

    /**
     * Takes bytes received from the XQ2, and writes a row for each packet
     * they complete.
     *
     * @throws IOException if the file can't be written
     */
    public void receive(byte[] data) throws IOException {
        receive(data, nowMs());
    }

    synchronized void receive(byte[] data, long nowMs) throws IOException {
        if (closed || data.length == 0) {
            return;
        }
        lastActivityMs = nowMs;
        bytes += data.length;
        if (discarding) {
            return;
        }
        for (byte b : data) {
            partial[partialLength++] = b;
            if (partialLength == partial.length) {
                out.write(row(XQ2Packet.fromBinary(partial, 0)));
                out.write("\r\n");
                partialLength = 0;
                packets++;
            }
        }
    }

    /** A packet as a row of the file, in the header's columns and units. */
    static String row(XQ2Packet p) {
        return String.join(",", p.dateText(), p.timeText(), p.pressureText(),
                p.temperatureText(), p.humidityText(), p.humidityTemperatureText(),
                p.latitudeText(), p.longitudeText(), p.altitudeText(),
                String.valueOf(p.satellites()));
    }

    /** How the download stands now. */
    public State state() {
        return state(nowMs());
    }

    synchronized State state(long nowMs) {
        long quiet = nowMs - lastActivityMs;
        if (bytes == 0) {
            return (quiet >= START_TIMEOUT_MS) ? State.NOTHING_RECEIVED : State.RECEIVING;
        }
        return (quiet >= END_QUIET_MS) ? State.ENDED : State.RECEIVING;
    }

    /** Closes the file. Safe to call more than once. */
    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            out.close();
        }
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000;
    }
}
