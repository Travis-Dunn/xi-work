package com.imet.device;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/* The lines and bytes here came from a real XQ2. */
class XQ2PacketTest {

    private static byte[] hex(String s) {
        String[] parts = s.trim().split(" ");
        byte[] bytes = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            bytes[i] = (byte) Integer.parseInt(parts[i], 16);
        }
        return bytes;
    }

    @Test
    void readsADataLine() {
        XQ2Packet p = XQ2Packet.parseLine(
                "XQ,+099042,+2270,+0276,+2346,2026/12/01,22:04:17,-0852635365,+0428668582,+00269815,13");
        assertEquals("990.42", p.pressureText());
        assertEquals("22.70", p.temperatureText());
        assertEquals("27.6", p.humidityText());
        assertEquals("23.46", p.humidityTemperatureText());
        assertEquals("12/01/2026", p.dateText());
        assertEquals("22:04:17", p.timeText());
        assertEquals("-85.2635365", p.longitudeText());
        assertEquals("42.8668582", p.latitudeText());
        assertEquals("269.815", p.altitudeText());
        assertEquals(13, p.satellites());
    }

    /** As sent before there is a GPS fix. */
    @Test
    void readsALineWithoutAFix() {
        XQ2Packet p = XQ2Packet.parseLine(
                "XQ,+099054,+2316,+0276,+2368,2015/10/18,00:00:21,+0000000000,+0000000000,-00017000,00\r");
        assertEquals("0.0000000", p.longitudeText());
        assertEquals("0.0000000", p.latitudeText());
        assertEquals("-17.000", p.altitudeText());
        assertEquals(0, p.satellites());
    }

    @Test
    void otherLinesAreNotData() {
        assertNull(XQ2Packet.parseLine("SRN=00067909"));
        assertNull(XQ2Packet.parseLine("OK"));
        assertNull(XQ2Packet.parseLine(""));
        // The tail of a line whose start was missed
        assertNull(XQ2Packet.parseLine("5,+0274,+2368,2015/10/18,00:00:25,+0000000000,+0000000000,-00017000,00"));
        assertNull(XQ2Packet.parseLine("XQ,+09x054,+2316,+0276,+2368,2015/10/18,00:00:21,+0000000000,+0000000000,-00017000,00"));
    }

    /** A packet of the binary dump, and the text dump's line for the same packet. */
    @Test
    void aBinaryPacketIsTheSameDataAsItsLine() {
        byte[] binary = hex("DF 07 0A 12 00 00 01 2B 85 01 00 F5 08 55 01 26 09 "
                + "00 00 00 00 00 00 00 00 98 BD FF FF 00 00");
        assertEquals(XQ2Packet.BINARY_SIZE, binary.length);
        assertEquals(XQ2Packet.parseLine(
                        "XQ,+099627,+2293,+0341,+2342,2015/10/18,00:00:01,+0000000000,+0000000000,-00017000,00"),
                XQ2Packet.fromBinary(binary, 0));
    }

    /** Negative numbers in every field that can hold one, at an offset. */
    @Test
    void readsNegativeValuesFromBinary() {
        byte[] binary = hex("00 EA 07 0C 01 16 04 11 E2 82 01 00 5C F7 14 01 2A 09 "
                + "1B D1 2D CD A6 F6 8C 19 18 FC FF FF 0D 00");
        XQ2Packet p = XQ2Packet.fromBinary(binary, 1);
        assertEquals("12/01/2026", p.dateText());
        assertEquals("22:04:17", p.timeText());
        assertEquals("990.42", p.pressureText());
        assertEquals("-22.12", p.temperatureText());
        assertEquals("-85.2635365", p.longitudeText());
        assertEquals("42.8668582", p.latitudeText());
        assertEquals("-1.000", p.altitudeText());
        assertEquals(13, p.satellites());
    }

    @Test
    void scaling() {
        assertEquals("0.05", XQ2Packet.scaled(5, 2));
        assertEquals("-0.5", XQ2Packet.scaled(-5, 1));
        assertEquals("-118.2906977", XQ2Packet.scaled(-1182906977, 7));
    }
}
