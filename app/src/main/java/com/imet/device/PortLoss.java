package com.imet.device;

import com.imet.Console;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Notices, once, that a connection's serial port has stopped working
 * while it was meant to be open: typically its USB cable was pulled out.
 * <p>
 * jSSC does not announce this. A port that has gone reports -1 bytes
 * waiting instead of throwing, and a write to it returns false. The
 * connection classes watch for both and report them here.
 */
final class PortLoss {

    /** Prefix for console log lines, e.g. "J1". */
    private final String label;

    private final AtomicBoolean lost = new AtomicBoolean();

    private volatile Runnable listener;

    PortLoss(String label) {
        this.label = label;
    }

    /** Sets who is told, on the thread that noticed; may be null. */
    void setListener(Runnable listener) {
        this.listener = listener;
    }

    boolean isLost() {
        return lost.get();
    }

    /** Records the loss and tells the listener, the first time only. */
    void report(String why) {
        if (!lost.compareAndSet(false, true)) {
            return;
        }
        Console.log(label + " connection lost: " + why);
        Runnable l = listener;
        if (l != null) {
            try {
                l.run();
            } catch (RuntimeException e) {
                Console.log(label + " lost listener failed: " + e);
            }
        }
    }
}
