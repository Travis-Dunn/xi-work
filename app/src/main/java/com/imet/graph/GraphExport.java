package com.imet.graph;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Saves a graph: its picture, and the points behind it. */
public final class GraphExport {

    private GraphExport() { }

    /** JPEG quality, 0 to 1. High: a graph is thin lines and small text. */
    private static final float JPEG_QUALITY = 0.95f;

    /** Writes the image as a PNG if the file's name ends in .png, else as a JPEG. */
    public static void writeImage(BufferedImage image, Path file) throws IOException {
        if (file.getFileName().toString().toLowerCase().endsWith(".png")) {
            if (!ImageIO.write(image, "png", file.toFile())) {
                throw new IOException("No PNG writer is available.");
            }
            return;
        }
        var writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IOException("No JPEG writer is available.");
        }
        ImageWriter writer = writers.next();
        try (java.io.OutputStream stream = Files.newOutputStream(file);
             ImageOutputStream out = ImageIO.createImageOutputStream(stream)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }

    /**
     * Writes every point the series hold as CSV: a row for each time at
     * which any series has a point, a column for each series. A series
     * with no point at a row's time, or a gap there, is left empty. Values
     * of one device taken from the same data line share a row.
     *
     * @param zone the time zone the times are written in
     * @return the number of rows written, not counting the header
     */
    public static int writeCsv(List<GraphSeries> series, ZoneId zone, Path file) throws IOException {
        DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(zone);
        int rows = 0;
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            StringBuilder line = new StringBuilder("Time (" + zone + ")");
            for (GraphSeries s : series) {
                // Plain ASCII, so that no spreadsheet misreads the degree sign.
                line.append(',').append(quoted(s.nameWithUnit().replace("\u00B0C", "degC")
                        .replace("\u00B0", "deg")));
            }
            out.write(line.append("\r\n").toString());

            int[] next = new int[series.size()];
            while (true) {
                double time = Double.POSITIVE_INFINITY;
                for (int i = 0; i < next.length; i++) {
                    SampleBuffer buffer = series.get(i).buffer;
                    if (next[i] < buffer.size()) {
                        time = Math.min(time, buffer.time(next[i]));
                    }
                }
                if (time == Double.POSITIVE_INFINITY) {
                    break;
                }
                line.setLength(0);
                line.append(format.format(Instant.ofEpochMilli((long) time)));
                boolean any = false;
                for (int i = 0; i < next.length; i++) {
                    SampleBuffer buffer = series.get(i).buffer;
                    line.append(',');
                    if (next[i] < buffer.size() && buffer.time(next[i]) == time) {
                        double value = buffer.value(next[i]);
                        if (!Double.isNaN(value)) {
                            line.append(text(value));
                            any = true;
                        }
                        next[i]++;
                    }
                }
                if (any) { // a row of nothing but gaps says nothing
                    out.write(line.append("\r\n").toString());
                    rows++;
                }
            }
        }
        return rows;
    }

    /** 21.5 as "21.5" and 1013.0 as "1013". */
    private static String text(double value) {
        return (value == Math.rint(value) && Math.abs(value) < 1e15)
                ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static String quoted(String field) {
        return (field.contains(",") || field.contains("\""))
                ? '"' + field.replace("\"", "\"\"") + '"' : field;
    }
}
