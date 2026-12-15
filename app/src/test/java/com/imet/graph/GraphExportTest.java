package com.imet.graph;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphExportTest {

    private static GraphSeries series(String device, String label, String unit) {
        return new GraphSeries(device, new DataFeed.Channel("id", label, unit),
                Color.BLACK, new SampleBuffer(10));
    }

    @Test
    void csvHasARowPerTimeAndAColumnPerSeries(@TempDir Path dir) throws Exception {
        GraphSeries a = series("X4 923812", "Pressure Temp", "\u00B0C");
        GraphSeries b = series("X4 923812", "Pressure", "hPa");
        GraphSeries c = series("XQ2 65777", "Air Temp", "\u00B0C");
        // a and b come from the same data lines; c from another device.
        a.buffer.add(1_000, 27.5);
        b.buffer.add(1_000, 991);
        c.buffer.add(1_300, 26.25);
        a.buffer.add(2_000, Double.NaN); // the X4 sent 9999
        b.buffer.add(2_000, 991.5);
        a.buffer.add(3_000, Double.NaN); // a row of nothing but gaps
        Path file = dir.resolve("graph.csv");

        int rows = GraphExport.writeCsv(List.of(a, b, c), ZoneOffset.UTC, file);

        assertEquals(3, rows);
        assertEquals(List.of(
                "Time (Z),X4 923812 Pressure Temp (degC),X4 923812 Pressure (hPa),XQ2 65777 Air Temp (degC)",
                "1970-01-01 00:00:01.000,27.5,991,",
                "1970-01-01 00:00:01.300,,,26.25",
                "1970-01-01 00:00:02.000,,991.5,"), Files.readAllLines(file));
    }

    @Test
    void imagesAreWrittenAsJpegOrPngByName(@TempDir Path dir) throws Exception {
        BufferedImage image = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        Path jpg = dir.resolve("graph.jpg");
        Path png = dir.resolve("graph.PNG");
        GraphExport.writeImage(image, jpg);
        GraphExport.writeImage(image, png);
        byte[] j = Files.readAllBytes(jpg);
        byte[] p = Files.readAllBytes(png);
        assertTrue((j[0] & 0xFF) == 0xFF && (j[1] & 0xFF) == 0xD8, "JPEG signature");
        assertTrue((p[0] & 0xFF) == 0x89 && p[1] == 'P' && p[2] == 'N' && p[3] == 'G', "PNG signature");
    }
}
