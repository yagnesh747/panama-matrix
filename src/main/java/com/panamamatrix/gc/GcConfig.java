package com.panamamatrix.gc;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds JDK-version-compatible JVM startup flags for Generational ZGC, G1GC, and ParallelGC.
 *
 * <p>Important JDK compatibility note:
 * <ul>
 *     <li>JDK 21–23: Generational ZGC requires {@code -XX:+UseZGC -XX:+ZGenerational}.</li>
 *     <li>JDK 24+ (including JDK 25): Generational ZGC is the only ZGC mode; {@code -XX:+ZGenerational}
 *         was removed and triggers a warning. Use {@code -XX:+UseZGC} directly.</li>
 * </ul>
 */
public final class GcConfig {

    private GcConfig() {
    }

    public static int runtimeMajorVersion() {
        return Runtime.version().feature();
    }

    public static List<String> recommendedZgcFlags(int majorJdkVersion, int heapMb, boolean alwaysPreTouch, String gcLogPath) {
        if (majorJdkVersion < 21) {
            throw new IllegalArgumentException("Generational ZGC requires JDK 21+, got: " + majorJdkVersion);
        }
        if (heapMb < 64) {
            throw new IllegalArgumentException("heapMb must be >= 64, got: " + heapMb);
        }
        List<String> flags = new ArrayList<>();
        flags.add("-XX:+UseZGC");
        if (majorJdkVersion < 24) {
            flags.add("-XX:+ZGenerational");
        }
        flags.add("-Xms" + heapMb + "m");
        flags.add("-Xmx" + heapMb + "m");
        if (alwaysPreTouch) {
            flags.add("-XX:+AlwaysPreTouch");
        }
        flags.add("--add-modules");
        flags.add("jdk.incubator.vector");
        flags.add("--enable-native-access=ALL-UNNAMED");
        if (gcLogPath != null && !gcLogPath.isBlank()) {
            flags.add("-Xlog:gc*,gc+phases=info:file=" + gcLogPath + ":time,uptime,level,tags");
        }
        return flags;
    }

    public static List<String> recommendedZgcFlags(int heapMb) {
        return recommendedZgcFlags(runtimeMajorVersion(), heapMb, true, null);
    }

    public static boolean requiresExplicitZGenerationalFlag(int majorJdkVersion) {
        return majorJdkVersion >= 21 && majorJdkVersion < 24;
    }
}
