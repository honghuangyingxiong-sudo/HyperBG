package com.ciallo.hyperbackground.diagnostics;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Invoked only by diagnostic export after the Kotlin allowlist, never by hooks. */
final class DiagnosticTimes {
    private DiagnosticTimes() {}

    // Loading the .so costs more than a small, one-off export. Do not even
    // initialize Native below the measured crossover. Once loaded, reuse it.
    private static volatile boolean warm;

    static long[] parse(String[] times, boolean framework) {
        int n = times.length;
        if (n <= 1024 && (n >= 448 || (warm && n >= 32))) {
            long[] out = accelerated(times, framework);
            if (out != null) {
                if (!warm) warm = true;
                return out;
            }
        }
        return portable(times, framework);
    }

    static long[] portable(String[] times, boolean framework) {
        long[] out = new long[times.length];
        for (int i = 0; i < times.length; ++i) {
            String iso = framework ? times[i] : "2000-" + times[i].replace(' ', 'T');
            try {
                out[i] = LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli();
            } catch (DateTimeException invalid) {
                out[i] = Long.MIN_VALUE;
            }
        }
        return out;
    }

    private static final class Native {
        static volatile boolean available = load();

        private static boolean load() {
            try {
                System.loadLibrary("hyperbg_logtime");
                return true;
            } catch (LinkageError | SecurityException unavailable) {
                return false;
            }
        }
    }

    static long[] accelerated(String[] times, boolean framework) {
        if (!Native.available) return null;
        // Input layouts were matched by DiagnosticLog. Order is already fixed at
        // full precision. Only the duplicate window uses truncated milliseconds.
        StringBuilder packed = new StringBuilder(times.length * 23);
        for (String stamp : times) {
            if (framework) {
                if (stamp.length() < 23 || stamp.length() > 26) return null;
                for (int j = 23; j < stamp.length(); ++j) {
                    if (stamp.charAt(j) < '0' || stamp.charAt(j) > '9') return null;
                }
                packed.append(stamp, 0, 23);
            } else {
                if (stamp.length() != 18) return null;
                packed.append("2000-").append(stamp);
            }
        }
        long[] out = new long[times.length];
        try {
            return convert(packed.toString(), out) ? out : null;
        } catch (LinkageError unavailable) {
            Native.available = false;
            return null;
        }
    }

    private static native boolean convert(String packed, long[] result);
}
