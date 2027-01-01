package ca.artemis.game;

import java.nio.file.Path;

/** Resolves user-visible capture and validation-artifact locations. */
public final class RuntimePaths {

    private RuntimePaths() {
    }

    /** Directory used by route captures and headless validation dumps. */
    public static Path captureOutputDirectory() {
        return configuredPath("artemis.captureOutput", "ARTEMIS_CAPTURE_OUTPUT",
            Path.of(System.getProperty("java.io.tmpdir"), "artemis-capture"));
    }

    /** Directory used for interactive F12 screenshots. */
    public static Path screenshotDirectory() {
        return configuredPath("artemis.screenshotDirectory", "ARTEMIS_SCREENSHOT_DIRECTORY",
            defaultScreenshotDirectory());
    }

    /** User cache directory for derived runtime indexes. Never inside the repository. */
    public static Path cacheDirectory() {
        return configuredPath("artemis.cacheDirectory", "ARTEMIS_CACHE_DIRECTORY", defaultCacheDirectory());
    }

    /** Optional scripted shot specification consumed by the validation harness. */
    public static Path shotSpecFile() {
        return configuredPath("artemis.shotSpec", "ARTEMIS_SHOT_SPEC",
            Path.of(System.getProperty("java.io.tmpdir"), "artemis_shots.txt"));
    }

    private static Path configuredPath(String property, String environmentVariable, Path fallback) {
        String value = System.getProperty(property);
        if(value == null || value.isBlank()) {
            value = System.getenv(environmentVariable);
        }
        return value == null || value.isBlank() ? fallback : Path.of(value);
    }

    private static Path defaultCacheDirectory() {
        String xdgCache = System.getenv("XDG_CACHE_HOME");
        if(xdgCache != null && !xdgCache.isBlank()) {
            Path cache = Path.of(xdgCache);
            if(cache.isAbsolute()) return cache.resolve("artemis-3d");
        }
        return Path.of(System.getProperty("user.home"), ".cache", "artemis-3d");
    }

    private static Path defaultScreenshotDirectory() {
        String xdgPictures = System.getenv("XDG_PICTURES_DIR");
        if(xdgPictures != null && !xdgPictures.isBlank()) {
            Path pictures = Path.of(xdgPictures);
            if(pictures.isAbsolute()) return pictures.resolve("artemis-3d");
        }
        return Path.of(System.getProperty("user.home"), "Pictures", "artemis-3d");
    }
}
