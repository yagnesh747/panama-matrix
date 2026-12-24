package com.panamamatrix.model;

import java.util.Locale;

/**
 * Execution backend selector for batch pricing and vector compute workloads.
 */
public enum ExecutionMode {
    SCALAR,
    SIMD,
    NATIVE_C;

    public static ExecutionMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Execution mode must not be null or blank");
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT).replace('-', '_')) {
            case "SCALAR", "JAVA_SCALAR" -> SCALAR;
            case "SIMD", "VECTOR", "AVX2", "JAVA_SIMD" -> SIMD;
            case "NATIVE", "NATIVE_C", "C", "FFM" -> NATIVE_C;
            default -> throw new IllegalArgumentException(
                    "Unsupported execution mode: " + raw + " (expected SCALAR, SIMD, or NATIVE_C)");
        };
    }
}
