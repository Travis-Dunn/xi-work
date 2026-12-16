package com.imet.graph;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The live numbers of one connected device, for anything that wants them
 * besides the device's own Data screen: at present, the Graph tab.
 * <p>
 * A device's Data screen owns its feed. It names the values the device
 * reports ({@link #channels}) and calls {@link #publish} with each data
 * line it has parsed, so a graph plots exactly what the screen shows.
 * Nothing here knows about plugins or lexicons.
 * <p>
 * Everything is called on the EDT.
 */
public final class DataFeed {

    /**
     * One value a device reports.
     *
     * @param id    stays the same for as long as the device reports the
     *              value, e.g. "board.9" or "J8.1"; a graph series finds
     *              its channel again by it
     * @param label as on the Data screen, e.g. "Pressure Temp" or
     *              "J8 Temperature"
     * @param unit  e.g. "°C"; empty if the value has none
     */
    public record Channel(String id, String label, String unit) {
        @Override
        public String toString() {
            return unit.isEmpty() ? label : label + " (" + unit + ")";
        }
    }

    /** Told what a feed publishes. */
    public interface Listener {
        /**
         * @param timeMs when the data line arrived, by the PC's clock
         * @param values one per channel, in the order of
         *               {@link DataFeed#channels}; NaN where the device
         *               sent no usable number
         */
        void samples(DataFeed feed, long timeMs, double[] values);
    }

    private final String name;
    private final List<Channel> channels;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    /**
     * @param name     says which device this is, e.g. "X4 923812"
     * @param channels the values it reports
     */
    public DataFeed(String name, List<Channel> channels) {
        this.name = Objects.requireNonNull(name, "name");
        this.channels = List.copyOf(channels);
    }

    public String name() {
        return name;
    }

    public List<Channel> channels() {
        return channels;
    }

    /** Returns the position of the channel with this id, or -1. */
    public int indexOf(String channelId) {
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).id().equals(channelId)) {
                return i;
            }
        }
        return -1;
    }

    public void addListener(Listener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Hands one data line's values to the listeners. */
    public void publish(long timeMs, double[] values) {
        for (Listener listener : listeners) {
            listener.samples(this, timeMs, values);
        }
    }

    /**
     * Says that the device has stopped sending for a while, so that a
     * graph breaks its lines here and doesn't join the points either side.
     */
    public void gap() {
        double[] none = new double[channels.size()];
        java.util.Arrays.fill(none, Double.NaN);
        publish(System.currentTimeMillis(), none);
    }

    /**
     * Reads a value as the device sent it. Text that isn't a number gives
     * NaN, and so does 9999, which the X4 sends in place of a value it
     * could not measure: a graph shows a gap there, not a spike.
     */
    public static double number(String text) {
        if (text == null) {
            return Double.NaN;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.equals("9999")) {
            return Double.NaN;
        }
        try {
            double value = Double.parseDouble(trimmed);
            return Double.isFinite(value) ? value : Double.NaN;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    @Override
    public String toString() {
        return name;
    }
}
