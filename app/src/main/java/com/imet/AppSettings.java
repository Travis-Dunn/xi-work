package com.imet;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * What the application remembers between runs: the window's size and the
 * folder each kind of file dialog was last used in.
 * <p>
 * Kept in {@code settings.properties}, in the application's folder if
 * that can be written to (the zip), otherwise in the user's own settings
 * folder (an install under Program Files). A file that is missing or
 * can't be read or written is not an error: nothing is remembered.
 * <p>
 * Called on the EDT.
 */
public final class AppSettings {

    /** Logs, card and memory downloads, saved graphs. */
    public static final String FOLDER_DATA = "folder.data";
    /** X4 configuration files. */
    public static final String FOLDER_CONFIGURATION = "folder.configuration";
    /** Thermistor calibration files. */
    public static final String FOLDER_CALIBRATION = "folder.calibration";

    public static final String WINDOW_WIDTH = "window.width";
    public static final String WINDOW_HEIGHT = "window.height";
    public static final String WINDOW_MAXIMIZED = "window.maximized";

    private static final String FILE_NAME = "settings.properties";

    private static final Path FILE = locate();
    private static final Properties VALUES = read();

    private AppSettings() { }

    private static Path locate() {
        Path home = AppPaths.home();
        if (Files.isWritable(home.resolve(FILE_NAME))
                || (!Files.exists(home.resolve(FILE_NAME)) && Files.isWritable(home))) {
            return home.resolve(FILE_NAME);
        }
        String appData = System.getenv("APPDATA");
        Path base = (appData != null && !appData.isBlank()) ? Path.of(appData)
                : Path.of(System.getProperty("user.home"), ".config");
        return base.resolve(AppInfo.APP_NAME).resolve(FILE_NAME);
    }

    private static Properties read() {
        Properties values = new Properties();
        if (Files.isRegularFile(FILE)) {
            try (InputStream in = Files.newInputStream(FILE)) {
                values.load(in);
            } catch (IOException | IllegalArgumentException e) {
                Console.log("Could not read " + FILE + ": " + e);
            }
        }
        return values;
    }

    private static void write() {
        try {
            Files.createDirectories(FILE.getParent());
            try (OutputStream out = Files.newOutputStream(FILE)) {
                VALUES.store(out, AppInfo.APP_NAME + " settings");
            }
        } catch (IOException e) {
            Console.log("Could not write " + FILE + ": " + e);
        }
    }

    /** @return the number remembered under {@code key}, or {@code fallback} */
    public static int getInt(String key, int fallback) {
        try {
            return Integer.parseInt(VALUES.getProperty(key, "").trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static boolean getBoolean(String key) {
        return Boolean.parseBoolean(VALUES.getProperty(key));
    }

    /** Remembers the window's size, as it is when not maximized, and whether it is. */
    public static void rememberWindow(int width, int height, boolean maximized) {
        VALUES.setProperty(WINDOW_WIDTH, String.valueOf(width));
        VALUES.setProperty(WINDOW_HEIGHT, String.valueOf(height));
        VALUES.setProperty(WINDOW_MAXIMIZED, String.valueOf(maximized));
        write();
    }

    /**
     * Where a file dialog of this kind should open.
     *
     * @param fallback where to open the first time; may be null or not exist
     * @return the folder last used, if it is still there; else the
     *         fallback; else null, for the user's own folder
     */
    public static File folder(String key, Path fallback) {
        String remembered = VALUES.getProperty(key);
        if (remembered != null && new File(remembered).isDirectory()) {
            return new File(remembered);
        }
        return (fallback != null && Files.isDirectory(fallback)) ? fallback.toFile() : null;
    }

    /** Remembers the folder a file was chosen in. */
    public static void rememberFolder(String key, File folder) {
        if (folder != null && !folder.getPath().equals(VALUES.getProperty(key))) {
            VALUES.setProperty(key, folder.getPath());
            write();
        }
    }
}
