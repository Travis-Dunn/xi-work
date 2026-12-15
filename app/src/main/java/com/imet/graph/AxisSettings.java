package com.imet.graph;

/** How one value axis of a graph is set up. */
public final class AxisSettings {

    /** True if the limits follow the data; else {@link #min} and {@link #max} are used. */
    public boolean auto = true;

    /** The limits in use. With {@link #auto}, the graph fills them in. */
    public double min = 0;
    public double max = 1;

    public boolean log;
    public boolean inverted;

    /** The axis's title; empty for one made from the series on it. */
    public String title = "";
}
