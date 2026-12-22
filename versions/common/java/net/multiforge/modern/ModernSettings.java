package net.multiforge.modern;

import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.apache.logging.log4j.LogManager;

/**
 * Settings of the 1.18+ builds, kept in {@code config/multiforge.properties}.
 * These builds only parallelize explosions, so they do not share the 1.16.5 TOML file.
 */
public final class ModernSettings {

    public volatile boolean enabled = true;
    public float minExplosionRadius = 2.0f;
    public boolean parallelExposure = true;
    public int minExposureEntities = 16;
    public int computeThreads = 0;
    public long timeoutMs = 5000L;

    /** Reads the file, creating it with defaults if missing. An existing file is never rewritten. */
    public static ModernSettings load(Path path) {
        ModernSettings settings = new ModernSettings();
        try {
            if (Files.isRegularFile(path)) {
                Properties p = new Properties();
                try (InputStream in = Files.newInputStream(path)) {
                    p.load(in);
                }
                settings.apply(p);
            } else {
                if (path.getParent() != null) {
                    Files.createDirectories(path.getParent());
                }
                try (Writer out = Files.newBufferedWriter(path, StandardCharsets.ISO_8859_1)) {
                    out.write("# MultiForge settings\n"
                        + "enabled=true\n"
                        + "# Smaller explosions stay on the server thread\n"
                        + "minExplosionRadius=2.0\n"
                        + "# Compute how exposed each entity is to the blast on workers\n"
                        + "parallelExposure=true\n"
                        + "minExposureEntities=16\n"
                        + "# 0 = one per processor\n"
                        + "computeThreads=0\n"
                        + "# Give up on workers after this long and let vanilla handle the explosion\n"
                        + "timeoutMs=5000\n");
                }
            }
        } catch (IOException e) {
            LogManager.getLogger("MultiForge").warn("Could not access {}: {}", path, e.toString());
        }
        return settings;
    }

    @Override
    public String toString() {
        return "enabled=" + enabled + " minExplosionRadius=" + minExplosionRadius
            + " parallelExposure=" + parallelExposure + " minExposureEntities=" + minExposureEntities
            + " computeThreads=" + computeThreads + " timeoutMs=" + timeoutMs;
    }

    void apply(Properties p) {
        enabled = Boolean.parseBoolean(p.getProperty("enabled", String.valueOf(enabled)).trim());
        try {
            parallelExposure = Boolean.parseBoolean(p.getProperty("parallelExposure", String.valueOf(parallelExposure)).trim());
            minExposureEntities = Math.max(2, Integer.parseInt(p.getProperty("minExposureEntities", String.valueOf(minExposureEntities)).trim()));
            minExplosionRadius = Float.parseFloat(p.getProperty("minExplosionRadius", String.valueOf(minExplosionRadius)).trim());
            computeThreads = Math.max(0, Integer.parseInt(p.getProperty("computeThreads", String.valueOf(computeThreads)).trim()));
            timeoutMs = Math.max(1000L, Long.parseLong(p.getProperty("timeoutMs", String.valueOf(timeoutMs)).trim()));
        } catch (NumberFormatException e) {
            LogManager.getLogger("MultiForge").warn("Invalid number in multiforge.properties: {}", e.getMessage());
        }
    }
}
