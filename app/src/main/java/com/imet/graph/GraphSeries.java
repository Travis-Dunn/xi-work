package com.imet.graph;

import java.awt.Color;

/**
 * One line on a graph: a value of a device, the points collected for it,
 * and how it is drawn.
 */
public final class GraphSeries {

    /** How a series is drawn. */
    public enum Style {
        LINE("Line"), POINTS("Points"), BOTH("Line + points");

        private final String text;

        Style(String text) {
            this.text = text;
        }

        @Override
        public String toString() {
            return text;
        }
    }

    public static final int LEFT = 0;
    public static final int RIGHT = 1;

    /** The device's name, as its feed gives it, e.g. "X4 923812". */
    String deviceName;

    /** Which of the device's values; null until one is chosen. */
    DataFeed.Channel channel;

    Color color;
    int axis = LEFT;
    Style style = Style.LINE;
    SampleBuffer buffer;

    /** The device's feed while it is connected, else null. */
    DataFeed feed;

    /** Where {@link #channel} is among the feed's channels; -1 if it isn't. */
    int channelIndex = -1;

    GraphSeries(String deviceName, DataFeed.Channel channel, Color color, SampleBuffer buffer) {
        this.deviceName = deviceName;
        this.channel = channel;
        this.color = color;
        this.buffer = buffer;
    }

    public String deviceName() {
        return deviceName;
    }

    public DataFeed.Channel channel() {
        return channel;
    }

    public SampleBuffer buffer() {
        return buffer;
    }

    /** E.g. "X4 923812 Pressure Temp". */
    public String name() {
        return (channel == null) ? deviceName : deviceName + " " + channel.label();
    }

    /** E.g. "X4 923812 Pressure Temp (°C)". */
    public String nameWithUnit() {
        return (channel == null) ? deviceName : deviceName + " " + channel;
    }

    @Override
    public String toString() {
        return name();
    }
}
