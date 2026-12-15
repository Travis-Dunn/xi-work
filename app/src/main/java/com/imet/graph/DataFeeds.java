package com.imet.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The feeds of the devices connected in the app's tabs. A device's Data
 * screen adds its feed when the device connects and removes it when the
 * connection ends; a Graph tab looks here for what it can plot.
 * <p>
 * Everything is called on the EDT.
 */
public final class DataFeeds {

    private static final List<DataFeed> FEEDS = new ArrayList<>();
    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private DataFeeds() { }

    /** Returns the connected devices' feeds, oldest connection first. */
    public static List<DataFeed> all() {
        return List.copyOf(FEEDS);
    }

    /** Returns the feed with this name, or {@code null}. */
    public static DataFeed named(String name) {
        for (DataFeed feed : FEEDS) {
            if (feed.name().equals(name)) {
                return feed;
            }
        }
        return null;
    }

    /**
     * A name for a new feed that no connected device has: {@code wanted},
     * or that with " (2)" and so on after it, for a second device that
     * reports the same serial number.
     */
    public static String freeName(String wanted) {
        String name = wanted;
        for (int n = 2; named(name) != null; n++) {
            name = wanted + " (" + n + ")";
        }
        return name;
    }

    public static void add(DataFeed feed) {
        FEEDS.add(feed);
        changed();
    }

    public static void remove(DataFeed feed) {
        if (FEEDS.remove(feed)) {
            changed();
        }
    }

    /** @param listener run whenever a feed is added or removed */
    public static void addListener(Runnable listener) {
        LISTENERS.add(listener);
    }

    public static void removeListener(Runnable listener) {
        LISTENERS.remove(listener);
    }

    private static void changed() {
        for (Runnable listener : LISTENERS) {
            listener.run();
        }
    }
}
