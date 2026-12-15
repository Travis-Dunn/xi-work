package com.imet;

/**
 * Central location for application identity and version metadata.
 * <p>
 * Part number per SoW: 600703.
 * Versioning: semantic (MAJOR.MINOR.PATCH).
 */
public final class AppInfo {

    private AppInfo() { }

    public static final String APP_NAME    = "iMet-XI";
    /** The build's version, e.g. "0.3.1"; see {@link #readVersion}. */
    public static final String VERSION     = readVersion();
    public static final String PART_NUMBER = "600703";

    /** Window title per SoW req #1: "iMet-XI [version]" */
    public static final String WINDOW_TITLE = APP_NAME + " " + VERSION;

    /** Full part number string per SoW req #4: "600703-[version]" */
    public static final String FULL_PART_NUMBER = PART_NUMBER + "-" + VERSION;

    // Contact info per SoW req #3.
    public static final String CONTACT_WEBSITE = "https://www.intermetsystems.com";
    public static final String CONTACT_EMAIL   = "info@intermetsystems.com";
    public static final String CONTACT_PHONE   = "+01-616-971-1005";

    /**
     * Reads the version the Maven build wrote into version.properties
     * (the project version in the POMs), so that the title and the part
     * number can't fall behind the package. "dev" if it isn't there, as
     * when the classes are run without a Maven build.
     */
    private static String readVersion() {
        try (java.io.InputStream in =
                     AppInfo.class.getResourceAsStream("/version.properties")) {
            if (in != null) {
                java.util.Properties properties = new java.util.Properties();
                properties.load(in);
                String version = properties.getProperty("version", "").trim();
                if (!version.isEmpty() && !version.startsWith("${")) {
                    return version;
                }
            }
        } catch (java.io.IOException e) {
            // fall through
        }
        return "dev";
    }
}