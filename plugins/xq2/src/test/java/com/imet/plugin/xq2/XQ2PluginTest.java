package com.imet.plugin.xq2;

import com.imet.plugin.PluginTransport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/* The replies here are the ones a real XQ2 gave (docs/xq2-device-notes.md). */
class XQ2PluginTest {

    private static final String DATA_LINE =
            "XQ,+099042,+2270,+0276,+2346,2026/12/01,22:04:17,-0852635365,+0428668582,+00269815,13\r\n";

    /** Answers each command with what the test has scripted for it. */
    private static class Device implements PluginTransport {
        final Map<String, String> replies = new HashMap<>();
        final List<String> sent = new ArrayList<>();
        private final Deque<byte[]> incoming = new ArrayDeque<>();

        @Override
        public int write(byte[] data) {
            String line = new String(data, StandardCharsets.US_ASCII);
            sent.add(line);
            String reply = replies.get(line.trim());
            if (reply != null) {
                incoming.add(reply.getBytes(StandardCharsets.ISO_8859_1));
            }
            return data.length;
        }

        @Override
        public byte[] read(int maxBytes, long timeoutMs) {
            if (incoming.isEmpty()) {
                try {
                    Thread.sleep(Math.min(timeoutMs, 20));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new byte[0];
            }
            return incoming.poll();
        }

        @Override
        public int available() {
            return incoming.isEmpty() ? 0 : incoming.peek().length;
        }

        @Override
        public void flush() {
            incoming.clear();
        }

        @Override
        public boolean isConnected() {
            return true;
        }
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static String text(byte[] b) {
        return (b == null) ? null : new String(b, StandardCharsets.US_ASCII);
    }

    private static XQ2Plugin pluginOn(Device device) {
        XQ2Plugin plugin = new XQ2Plugin();
        plugin.setTransport(device);
        return plugin;
    }

    @Test
    void connectingAsksForTheSerialNumber() throws Exception {
        Device device = new Device();
        device.replies.put("/SRN?", "SRN=00067909\r\n");
        pluginOn(device).startComm();
        // An empty line first, to end anything the XQ2 collected when
        // the port opened.
        assertEquals(List.of("\r\n", "/SRN?\r\n"), device.sent);

        Device silent = new Device();
        assertThrows(IOException.class, () -> pluginOn(silent).startComm());

        Device wrong = new Device();
        wrong.replies.put("/SRN?", "ERR01\r\n");
        assertThrows(IOException.class, () -> pluginOn(wrong).startComm());
    }

    @Test
    void savingSaysWhetherTheDeviceConfirmed() {
        Device device = new Device();
        device.replies.put("/SAV", "OK\r\n");
        assertEquals("1", text(pluginOn(device).messageType_q(ascii("saveConfiguration"))));

        Device failing = new Device();
        failing.replies.put("/SAV", "ERR04\r\n");
        assertEquals("0", text(pluginOn(failing).messageType_q(ascii("saveConfiguration"))));
    }

    /** A real XQ2 refused the first command after the port was opened. */
    @Test
    void connectingAsksAgainIfTheFirstQuestionIsRefused() throws Exception {
        Device device = new Device() {
            @Override
            public int write(byte[] data) {
                // Refuse the first /SRN?, answer the second.
                replies.put("/SRN?", sent.contains("/SRN?\r\n") ? "SRN=00067909\r\n" : "ERR01\r\n");
                return super.write(data);
            }
        };
        pluginOn(device).startComm();
        assertEquals(List.of("\r\n", "/SRN?\r\n", "/SRN?\r\n"), device.sent);
    }

    @Test
    void queriesReturnTheValueAsTheDeviceGivesIt() {
        Device device = new Device();
        // A reply comes between data lines; here, after the tail of one
        // and before the next.
        device.replies.put("/SRN?", "5,+0274,+2368\r\nSRN=00067909\r\n" + DATA_LINE);
        device.replies.put("/DRR?", "DRR=0001\r\n");
        device.replies.put("/FMO?", "FMO=2\r\n");
        device.replies.put("/CHB?", "CHB=+000\r\n");
        device.replies.put("/ST0?", "ST0=+9.069456e-04\r\n");
        device.replies.put("/MEM?", "MEM=0999\r\n");
        device.replies.put("/CNT?", DATA_LINE + "CNT=69905\r\n");
        XQ2Plugin plugin = pluginOn(device);

        assertEquals("00067909", text(plugin.messageType_q(ascii("serialNumber"))));
        assertEquals("0001", text(plugin.messageType_q(ascii("dataRate"))));
        assertEquals("2", text(plugin.messageType_q(ascii("loggingMode"))));
        assertEquals("+000", text(plugin.messageType_q(ascii("humidityOffset"))));
        assertEquals("+9.069456e-04", text(plugin.messageType_q(ascii("steinhartCoefficient0"))));
        assertEquals("0999", text(plugin.messageType_q(ascii("memoryUsage"))));
        assertEquals("69905", text(plugin.messageType_q(ascii("packetCount"))));
        assertEquals("1", text(plugin.messageType_q(ascii("acknowledgeDevice"))));
    }

    @Test
    void anErrorOrSilenceIsNoValue() {
        Device device = new Device();
        device.replies.put("/DRR?", "ERR01\r\n");
        XQ2Plugin plugin = pluginOn(device);
        assertNull(plugin.messageType_q(ascii("dataRate")));
        assertNull(plugin.messageType_q(ascii("serialNumber")));   // silence
        assertNull(plugin.messageType_q(ascii("airTemperatureOffset"))); // /CTB: not exposed
        assertEquals(List.of("/DRR?\r\n", "/SRN?\r\n"), device.sent);
    }

    @Test
    void commandsAreSentInTheDevicesOwnFormat() {
        Device device = new Device();
        device.replies.put("/SRN=00067909", "SRN=00067909\r\n");
        device.replies.put("/DRR=0005", "DRR=0005\r\n");
        device.replies.put("/FMO=1", "FMO=1\r\n");
        device.replies.put("/STA", "OK\r\n");
        device.replies.put("/STP", "OK\r\n");
        device.replies.put("/SAV", "OK\r\n");
        device.replies.put("/CHB=0", "CHB=+000\r\n");
        device.replies.put("/ERA", "XQ,+09\nStarting to erase...OK\r\nCNT=00000\r\n");
        XQ2Plugin plugin = pluginOn(device);

        plugin.messageType_c(ascii("serialNumber=67909"));
        plugin.messageType_c(ascii("dataRate=5"));
        plugin.messageType_c(ascii("loggingMode=1"));
        plugin.messageType_c(ascii("toggleDataStream=1"));
        plugin.messageType_c(ascii("toggleDataStream=0"));
        plugin.messageType_c(ascii("saveConfiguration"));
        plugin.messageType_c(ascii("restartDevice"));
        plugin.messageType_c(ascii("getMemoryData"));
        plugin.messageType_c(ascii("humidityOffset=0"));
        plugin.messageType_c(ascii("eraseMemory"));

        assertEquals(List.of("/SRN=00067909\r\n", "/DRR=0005\r\n", "/FMO=1\r\n",
                "/STA\r\n", "/STP\r\n", "/SAV\r\n", "/RST\r\n", "/RDB\r\n",
                "/CHB=0\r\n", "/ERA\r\n"), device.sent);
    }

    @Test
    void valuesTheDeviceCantTakeAreNotSent() {
        Device device = new Device();
        XQ2Plugin plugin = pluginOn(device);
        plugin.messageType_c(ascii("serialNumber=123456789")); // the XQ2 takes 8 digits at most
        plugin.messageType_c(ascii("serialNumber=-1"));
        plugin.messageType_c(ascii("dataRate=0"));
        plugin.messageType_c(ascii("dataRate=1.5"));
        plugin.messageType_c(ascii("loggingMode=3"));
        plugin.messageType_c(ascii("steinhartCoefficient0=abc"));
        plugin.messageType_c(ascii("toggleDataStream=on"));
        plugin.messageType_c(ascii("airTemperatureOffset=5"));
        assertEquals(List.of(), device.sent);
    }

    @Test
    void formats() {
        assertEquals("99999999", XQ2Plugin.format("SRN", "99999999"));
        assertEquals(null, XQ2Plugin.format("SRN", "100000000"));
        assertEquals(null, XQ2Plugin.format("DRR", "10000")); // the XQ2 would store 0
        assertEquals(null, XQ2Plugin.format("ST0", "abc"));   // the XQ2 would store 0
        assertEquals(null, XQ2Plugin.format("SRN", "0"));   // the XQ2 refuses zero
        assertEquals("00000001", XQ2Plugin.format("SRN", "1"));
        assertEquals("9999", XQ2Plugin.format("DRR", "9999"));
        assertEquals("0", XQ2Plugin.format("CHB", "0"));    // "+000" is refused
        assertEquals("0", XQ2Plugin.format("CHB", "-0"));
        assertEquals("+999", XQ2Plugin.format("CHB", "999"));
        assertEquals(null, XQ2Plugin.format("CHB", "1000"));
        assertEquals("-015", XQ2Plugin.format("CHB", "-15"));
        // A coefficient from a calibration file keeps all nine digits.
        assertEquals("+9.05774591E-04", XQ2Plugin.format("ST0", "+9.05774591E-004"));
        assertEquals("-3.02418697E-06", XQ2Plugin.format("ST2", "-3.02418697E-006"));
        assertEquals("+0.00000000E+00", XQ2Plugin.format("ST3", "0"));
    }
}
