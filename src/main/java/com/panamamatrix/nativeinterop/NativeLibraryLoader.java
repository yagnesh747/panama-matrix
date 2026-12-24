package com.panamamatrix.nativeinterop;

import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Discovers and loads the PanamaMatrix native C shared library using the Java FFM API
 * ({@link SymbolLookup#libraryLookup(Path, Arena)} and {@link Linker#nativeLinker()}).
 * No JNI is used anywhere in this project.
 */
public final class NativeLibraryLoader {

    public static final String LIBRARY_PROPERTY = "panamamatrix.native.lib";

    private static final Arena LIBRARY_ARENA = Arena.ofAuto();
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LOOKUP;
    private static final Path LOADED_PATH;
    private static final String UNAVAILABLE_REASON;

    static {
        SymbolLookup lookup = null;
        Path loaded = null;
        String reason = null;

        List<Path> candidates = candidatePaths();
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                try {
                    lookup = SymbolLookup.libraryLookup(candidate.toAbsolutePath(), LIBRARY_ARENA);
                    loaded = candidate.toAbsolutePath();
                    break;
                } catch (Throwable t) {
                    reason = "Failed to load " + candidate.toAbsolutePath() + ": " + t.getMessage();
                }
            }
        }
        if (lookup == null && reason == null) {
            reason = "Native library not found in candidates: " + candidates;
        }
        LOOKUP = lookup;
        LOADED_PATH = loaded;
        UNAVAILABLE_REASON = reason;
    }

    private NativeLibraryLoader() {
    }

    private static List<Path> candidatePaths() {
        List<Path> paths = new ArrayList<>();
        String prop = System.getProperty(LIBRARY_PROPERTY);
        if (prop != null && !prop.isBlank()) {
            paths.add(Path.of(prop.trim()));
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String libName = os.contains("win") ? "panama_matrix.dll"
                : os.contains("mac") ? "libpanama_matrix.dylib"
                : "libpanama_matrix.so";
        paths.add(Path.of("native", "build", libName));
        paths.add(Path.of("native", libName));
        paths.add(Path.of(libName));
        return paths;
    }

    public static boolean isAvailable() {
        return LOOKUP != null;
    }

    public static Path loadedPath() {
        return LOADED_PATH;
    }

    public static String unavailableReason() {
        return UNAVAILABLE_REASON;
    }

    public static Linker linker() {
        return LINKER;
    }

    public static Optional<MemorySegment> find(String symbolName) {
        if (LOOKUP == null) {
            return Optional.empty();
        }
        return LOOKUP.find(symbolName);
    }

    public static MemorySegment requireSymbol(String symbolName) {
        if (LOOKUP == null) {
            throw new IllegalStateException("Native library is not available: " + UNAVAILABLE_REASON);
        }
        return LOOKUP.find(symbolName)
                .orElseThrow(() -> new UnsatisfiedLinkError(
                        "Symbol '" + symbolName + "' not found in " + LOADED_PATH));
    }
}
