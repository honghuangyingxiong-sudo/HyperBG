package com.ciallo.hyperbackground.diagnostics;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

public final class ClockCheck {
    private static volatile long sink;

    private static long reference(String stamp, boolean framework) {
        try {
            String iso = framework ? stamp : "2000-" + stamp.replace(' ', 'T');
            return LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (java.time.DateTimeException invalid) {
            return Long.MIN_VALUE;
        }
    }
    private static void verify(String[] batch, boolean framework, boolean requireRust) {
        long[] actual = requireRust ? DiagnosticTimes.accelerated(batch, framework)
                                    : DiagnosticTimes.parse(batch, framework);
        if (actual == null) throw new AssertionError("Rust batch did not run");
        for (int i=0; i<batch.length; i++) {
            long expected = reference(batch[i], framework);
            if (actual[i] != expected) throw new AssertionError(batch[i] + " got " + actual[i] + " vs " + expected);
        }
    }

    private static String[] make(int count, boolean framework, Random random) {
        String[] result = new String[count];
        for (int i=0; i<count; i++) {
            int yr = framework ? random.nextInt(10000) : 2000;
            LocalDate d = LocalDate.ofYearDay(yr, 1 + random.nextInt(365));
            String clock = String.format(Locale.ROOT, "%02d:%02d:%02d.%03d",
                random.nextInt(24), random.nextInt(60), random.nextInt(60), random.nextInt(1000));
            result[i] = framework ? d + "T" + clock + "456".substring(0, i % 4)
                                  : d.toString().substring(5) + " " + clock;
        }
        return result;
    }

    private static long median(long[] times) {
        Arrays.sort(times);
        return times[times.length/2];
    }

    private static void bench(String[] batch, boolean framework) {
        long[][] elapsed = new long[2][31];
        long[][] cpu = new long[2][31];
        for (int i=-12; i<31; i++) for (int j=0; j<2; j++) {
            int mode = (j+i) & 1;
            long thread = android.os.Debug.threadCpuTimeNanos();
            long start = System.nanoTime();
            long[] values = mode == 0 ? DiagnosticTimes.portable(batch, framework)
                                      : DiagnosticTimes.parse(batch, framework);
            long time = System.nanoTime() - start;
            long work = android.os.Debug.threadCpuTimeNanos() - thread;
            if (i >= 0) { elapsed[mode][i] = time; cpu[mode][i] = work; }
            sink ^= values[0];
        }
        System.out.printf(Locale.ROOT, "rows=%d framework=%b old_ns=%d new_ns=%d old_cpu_ns=%d new_cpu_ns=%d%n",
            batch.length, framework, median(elapsed[0]),median(elapsed[1]),median(cpu[0]),median(cpu[1]));
    }

    private static boolean isLoaded() throws java.io.IOException {
        try (java.util.stream.Stream<String> lines = java.nio.file.Files.lines(java.nio.file.Paths.get("/proc/self/maps"))) {
            return lines.anyMatch(line -> line.contains("libhyperbg_logtime.so"));
        }
    }

    public static void main(String[] args) throws Exception {
        boolean nativeMode = args.length > 0 && args[0].equals("native");
        Random r = new Random(174);
        if (nativeMode && args.length == 1) {
            verify(make(229, true, r), true, false);
            if (isLoaded()) throw new AssertionError("small cold batch loaded Rust");
        }
        int cold = args.length > 1 ? Integer.parseInt(args[1]) : 640;
        String[] stamps = make(cold, true, r);
        long start = System.nanoTime();
        long[] first = args[0].equals("old") ? DiagnosticTimes.portable(stamps, true)
                                              : DiagnosticTimes.parse(stamps, true);
        long elapsed = System.nanoTime() - start;
        if (first[0] != reference(stamps[0],true)) throw new AssertionError();
        System.out.println("first_batch_ns=" + elapsed);
        if (args.length > 1) return;
        if (nativeMode && !isLoaded()) throw new AssertionError("large batch skipped Rust");
        if (!nativeMode && DiagnosticTimes.accelerated(stamps, true) != null)
            throw new AssertionError("missing-library test unexpectedly loaded native code");
        for (boolean framework : new boolean[]{true,false}) {
            for (int n : new int[]{0,1,31,32,229,640,1024,1025}) verify(make(n,framework,r), framework, false);
            if (!nativeMode) continue;
            for (int i=0; i<12; i++) {
                String[] times = make(640, framework,r);
                times[0] = framework ? "1900-02-29T01:02:03.123" : "04-31 12:34:56.789";
                times[1] = framework ? "0000-02-29T00:00:00.123456" : "02-29 00:00:00.002";
                times[2] = framework ? "2100-12-31T23:59:60.000" : "01-01 25:00:00.000";
                times[3] = framework ? "9999-12-31T23:59:59.999999" : "12-31 23:59:59.999";
                verify(times,framework,true);
            }
            for (int count : new int[]{32,229,640}) bench(make(count,framework,r),framework);
        }
        System.out.println(nativeMode ? "ARM64 Rust comparison passed" : "fallback comparison passed");
    }
}
