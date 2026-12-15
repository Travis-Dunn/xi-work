package com.imet.plugin;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/* The /ERD replies here are the ones a real X4 gave (QA, 2026-12-02). */
class PluginTestExampleTest {

    private static final String DATA_LINE =
            "923812,12/2/26,17:9:2,6017.86,25,993.94,27.74,16.70,28.42,9\r\n";

    /** Answers each command with what the test has scripted for it. */
    private static class Device implements PluginTransport {
        final Map<String, String> replies = new HashMap<>();
        final List<String> sent = new ArrayList<>();
        private final Deque<byte[]> incoming = new ArrayDeque<>();

        @Override
        public int write(byte[] data) {
            String line = new String(data, StandardCharsets.US_ASCII);
            sent.add(line.trim());
            String reply = replies.get(line.trim());
            if (reply != null) {
                incoming.add(reply.getBytes(StandardCharsets.US_ASCII));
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

    private static String erase(String reply) {
        Device device = new Device();
        device.replies.put("/ERD", reply);
        PluginTestExample plugin = new PluginTestExample();
        plugin.setTransport(device);
        long start = System.currentTimeMillis();
        byte[] answer = plugin.messageType_q(
                "eraseSDCardData".getBytes(StandardCharsets.US_ASCII));
        // None of these may wait out the 30 s erase timeout.
        assertEquals(true, System.currentTimeMillis() - start < 5000);
        assertEquals(List.of("/ERD"), device.sent);
        return (answer == null) ? null : new String(answer, StandardCharsets.US_ASCII);
    }

    @Test
    void eraseReportsComplete() {
        assertEquals("1", erase("Erasing Data...\r\nComplete\r\n"));
    }

    @Test
    void eraseReportsNoCard() {
        assertEquals("0", erase("Card not detected\r\n"));
    }

    @Test
    void eraseReportsRefusalWhilePublishing() {
        // A data line can sit between the two lines of the refusal.
        assertEquals("2", erase("Erasing Data...\r\n" + DATA_LINE
                + "Data publishing must be turned OFF before card can be erased...\r\n"));
    }

    @Test
    void eraseRefusalIsRecognizedWithBareLineFeeds() {
        assertEquals("2", erase("Erasing Data...\n"
                + "Data publishing must be turned OFF before card can be erased...\n"));
    }
}
