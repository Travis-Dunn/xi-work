package com.imet.device;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class XQ2MemoryDownloadTest {

    @TempDir
    Path dir;

    /* Two packets as a real XQ2 sent them: one without a GPS fix, one with. */
    private static final String NO_FIX = "DF 07 0A 12 00 00 01 2B 85 01 00 F5 08 55 01 26 09 "
            + "00 00 00 00 00 00 00 00 98 BD FF FF 00 00";
    private static final String FIX = "EA 07 0C 01 16 04 11 E2 82 01 00 DE 08 14 01 2A 09 "
            + "1B D1 2D CD A6 F6 8C 19 F7 1D 04 00 0D 00";

    private static byte[] hex(String s) {
        String[] parts = s.trim().split(" ");
        byte[] bytes = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            bytes[i] = (byte) Integer.parseInt(parts[i], 16);
        }
        return bytes;
    }

    private static byte[] join(byte[] a, byte[] b) {
        byte[] joined = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, joined, a.length, b.length);
        return joined;
    }

    @Test
    void writesTheHeaderAndARowForEachPacket() throws Exception {
        XQ2MemoryDownload download = new XQ2MemoryDownload(dir.resolve("m.csv"), 2, 0);
        byte[] both = join(hex(NO_FIX), hex(FIX));
        // The packets arrive in pieces that don't line up with them.
        download.receive(Arrays.copyOfRange(both, 0, 10), 200);
        download.receive(Arrays.copyOfRange(both, 10, 45), 210);
        assertEquals(1, download.packets());
        download.receive(Arrays.copyOfRange(both, 45, 62), 220);
        assertEquals(2, download.packets());
        assertEquals(0, download.leftoverBytes());
        download.close();

        assertEquals(List.of(
                "UTC Date,UTC Time,Pressure,Air Temp,Rel Hum,Hum Temp,Latitude,Longitude,Altitude ASL,Satellites",
                "MM/DD/YYYY,HH:MM:SS,mB,C,%,C,deg,deg,m,N/A",
                "10/18/2015,00:00:01,996.27,22.93,34.1,23.42,0.0000000,0.0000000,-17.000,0",
                "12/01/2026,22:04:17,990.42,22.70,27.6,23.46,42.8668582,-85.2635365,269.815,13"),
                Files.readAllLines(download.file()));
    }

    @Test
    void endsWhenTheXQ2GoesQuiet() throws Exception {
        XQ2MemoryDownload download = new XQ2MemoryDownload(dir.resolve("m.csv"), 2, 0);
        assertEquals(XQ2MemoryDownload.State.RECEIVING, download.state(4999));
        download.receive(hex(NO_FIX), 160);
        assertEquals(XQ2MemoryDownload.State.RECEIVING, download.state(1600));
        assertEquals(XQ2MemoryDownload.State.ENDED, download.state(1660));
        download.close();
    }

    @Test
    void nothingArrivingIsAFailure() throws Exception {
        XQ2MemoryDownload download = new XQ2MemoryDownload(dir.resolve("m.csv"), 2, 0);
        assertEquals(XQ2MemoryDownload.State.NOTHING_RECEIVED, download.state(5000));
        download.close();
    }

    /** Cancelled: the rest is taken in, so the end is still seen, but not saved. */
    @Test
    void afterStopSavingBytesAreCountedButNotWritten() throws Exception {
        XQ2MemoryDownload download = new XQ2MemoryDownload(dir.resolve("m.csv"), 3, 0);
        download.receive(hex(NO_FIX), 100);
        download.stopSaving();
        download.receive(hex(FIX), 200);
        assertEquals(1, download.packets());
        assertEquals(XQ2MemoryDownload.State.RECEIVING, download.state(1600));
        assertEquals(XQ2MemoryDownload.State.ENDED, download.state(1700));
        download.close();
        assertEquals(3, Files.readAllLines(download.file()).size());
    }

    @Test
    void anIncompletePacketIsReported() throws Exception {
        XQ2MemoryDownload download = new XQ2MemoryDownload(dir.resolve("m.csv"), 1, 0);
        download.receive(Arrays.copyOfRange(hex(NO_FIX), 0, 20), 100);
        assertEquals(0, download.packets());
        assertEquals(20, download.leftoverBytes());
        download.close();
    }
}
