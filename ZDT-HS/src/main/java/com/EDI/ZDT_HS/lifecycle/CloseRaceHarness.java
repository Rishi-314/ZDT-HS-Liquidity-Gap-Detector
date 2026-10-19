package com.EDI.ZDT_HS.lifecycle;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;

public class CloseRaceHarness {
    // args: javaExe classpath modelPath trialsPerDelay intraOpThreads outCsv [mode]
    //   mode defaults to "terminate-then-close"; pass "trial" for the crashy baseline.
    public static void main(String[] a) throws Exception {
        String java = a[0], cp = a[1], model = a[2];
        int n = Integer.parseInt(a[3]), threads = Integer.parseInt(a[4]);
        Path csv = Path.of(a[5]);
        String mode = a.length > 6 ? a[6] : "terminate-then-close";

        String cal = runChild(java, cp, Files.createTempDirectory("cal"), "calibrate", model, 0, threads).out;
        long medianUs = parseField(cal, "runMedianUs");
        long idleCloseUs = parseField(cal, "idleCloseUs");
        // Calibration print no longer needed: we drive the sweep with absolute delays.
        // System.out.println("Calibration: warm run median=" + medianUs + "us, idle close=" + idleCloseUs + "us");

        // Sanity check: pre-terminate should abort the next run cleanly.
        Child pre = runChild(java, cp, Files.createTempDirectory("preterm"),
                "pre-terminate", model, 0, threads);
        System.out.println("pre-terminate sanity: " + pre.out.trim().replace('\n', ' '));
        System.out.println();

        long[] delaysUs = {
            30_000, 500_000
        };
        

        // Build (delay, trialIndex) pairs, then shuffle with a fixed seed so thermal
        // drift does not correlate with delay order but runs stay reproducible.
        List<long[]> trials = new ArrayList<>(delaysUs.length * n);
        for (long d : delaysUs) for (int i = 0; i < n; i++) trials.add(new long[]{d, i});
        Collections.shuffle(trials, new Random(42));

        // Bins per delay: [clean, late, crashed, hung, terminate_ignored]
        Map<Long, int[]> bins = new LinkedHashMap<>();
        for (long d : delaysUs) bins.put(d, new int[5]);

        System.out.println("mode=" + mode);
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(csv))) {
            w.println("delayUs,trial,class,terminateLatencyUs,closeUs,runUs,runDoneAtClose,exit");

            for (long[] tr : trials) {
                long delayUs = tr[0];
                int i = (int) tr[1];
                Path dir = Files.createTempDirectory("trial");
                Child c = runChild(java, cp, dir, mode, model, delayUs, threads);
                boolean hsErr;
                try (var s = Files.list(dir)) {
                    hsErr = s.anyMatch(p -> p.getFileName().toString().startsWith("hs_err"));
                }

                String cls;
                if (c.timedOut) {
                    cls = "hung_process";
                } else if (c.out.contains("outcome=terminate_ignored")) {
                    cls = "terminate_ignored";
                } else if (c.out.contains("outcome=hung_worker")) {
                    cls = "hung_worker";
                } else if (hsErr || c.exit != 0) {
                    cls = "crashed";
                } else if (c.out.contains("outcome=terminated_clean")
                        || c.out.contains("outcome=clean")) {
                    cls = "clean";
                } else if (c.out.contains("outcome=late")) {
                    cls = "late";
                } else {
                    cls = "unknown";
                }

                int[] b = bins.get(delayUs);
                switch (cls) {
                    case "clean" -> b[0]++;
                    case "late" -> b[1]++;
                    case "crashed" -> b[2]++;
                    case "terminate_ignored" -> b[4]++;
                    default -> b[3]++; // hung_process, hung_worker, unknown
                }

                w.printf("%d,%d,%s,%s,%s,%s,%s,%d%n",
                    delayUs, i, cls,
                    field(c.out, "terminateLatencyUs"),
                    field(c.out, "closeUs"),
                    field(c.out, "runUs"),
                    field(c.out, "runDoneAtClose"),
                    c.exit);
                w.flush();
            }

            System.out.println();
            System.out.println("delayUs  n  clean late crashed hung termIgn | fail%  Wilson95");
            for (long d : delaysUs) {
                int[] b = bins.get(d);
                int clean = b[0], late = b[1], crashed = b[2], hung = b[3], termIgn = b[4];
                int fail = crashed + hung + termIgn;
                double[] ci = wilson(fail, n);
                System.out.printf("%7d  %d  %5d %4d %7d %4d %7d | %5.1f  [%.1f, %.1f]%n",
                    d, n, clean, late, crashed, hung, termIgn,
                    100.0 * fail / n, 100 * ci[0], 100 * ci[1]);
            }
        }
    }

    record Child(int exit, String out, boolean timedOut) {}

    static Child runChild(String java, String cp, Path dir, String mode, String model, long delayUs, int threads) throws Exception {
        List<String> cmd = List.of(java,
            "-XX:ErrorFile=" + dir.resolve("hs_err_%p.log"),
            "-cp", cp, "com.EDI.ZDT_HS.lifecycle.CloseRaceChild",
            mode, model, String.valueOf(delayUs), String.valueOf(threads));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        boolean done = p.waitFor(60, TimeUnit.SECONDS);
        if (!done) p.destroyForcibly();
        String out = new String(p.getInputStream().readAllBytes());
        return new Child(done ? p.exitValue() : -1, out, !done);
    }

    static String field(String out, String key) {
        var m = java.util.regex.Pattern.compile(key + "=(\\S+)").matcher(out);
        return m.find() ? m.group(1) : "";
    }

    static long parseField(String s, String key) {
        var m = java.util.regex.Pattern.compile(key + "=(\\d+)").matcher(s);
        if (!m.find()) throw new IllegalStateException("Missing " + key + " in: " + s);
        return Long.parseLong(m.group(1));
    }

    static double[] wilson(int k, int n) {
        double z = 1.96, p = (double) k / n, d = 1 + z * z / n;
        double c = (p + z * z / (2 * n)) / d;
        double h = z * Math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / d;
        return new double[]{Math.max(0, c - h), Math.min(1, c + h)};
    }
}