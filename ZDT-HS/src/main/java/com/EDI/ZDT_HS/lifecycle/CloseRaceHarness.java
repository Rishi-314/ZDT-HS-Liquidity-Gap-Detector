package com.EDI.ZDT_HS.lifecycle;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class CloseRaceHarness {
    // args: javaExe classpath modelPath trialsPerDelay intraOpThreads outCsv
    public static void main(String[] a) throws Exception {
        String java = a[0], cp = a[1], model = a[2];
        int n = Integer.parseInt(a[3]), threads = Integer.parseInt(a[4]);
        Path csv = Path.of(a[5]);

        String cal = runChild(java, cp, Files.createTempDirectory("cal"), "calibrate", model, 0, threads).out;
        long medianUs = parseField(cal, "runMedianUs");
        long idleCloseUs = parseField(cal, "idleCloseUs");
        System.out.println("Calibration: warm run median=" + medianUs + "us, idle close=" + idleCloseUs + "us");

        double[] fractions = {0, 0.02, 0.05, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 1.0, 1.1};
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(csv))) {
            w.println("fraction,delayUs,trial,class,closeUs,runDoneAtClose,exit");
            System.out.println("frac  delayUs  n  clean late crashed hung | fail%  Wilson95");
            for (double f : fractions) {
                long delayUs = Math.round(f * medianUs);
                int clean = 0, late = 0, crashed = 0, hung = 0;
                for (int i = 0; i < n; i++) {
                    Path dir = Files.createTempDirectory("trial");
                    Child c = runChild(java, cp, dir, "trial", model, delayUs, threads);
                    boolean hsErr;
                    try (var s = Files.list(dir)) { hsErr = s.anyMatch(p -> p.getFileName().toString().startsWith("hs_err")); }
                    String cls;
                    if (c.timedOut) cls = "hung_process";
                    else if (hsErr || (c.exit != 0 && !c.out.contains("hung_worker"))) cls = "crashed";
                    else if (c.out.contains("hung_worker")) cls = "hung_worker";
                    else if (c.out.contains("outcome=clean")) cls = "clean";
                    else if (c.out.contains("outcome=late")) cls = "late";
                    else cls = "unknown";
                    switch (cls) {
                        case "clean" -> clean++;
                        case "late" -> late++;
                        case "crashed" -> crashed++;
                        default -> hung++;
                    }
                    w.printf("%.2f,%d,%d,%s,%s,%s,%d%n", f, delayUs, i, cls,
                        field(c.out, "closeUs"), field(c.out, "runDoneAtClose"), c.exit);
                }
                int fail = crashed + hung;
                double[] ci = wilson(fail, n);
                System.out.printf("%.2f  %7d  %d  %5d %4d %7d %4d | %5.1f  [%.1f, %.1f]%n",
                    f, delayUs, n, clean, late, crashed, hung, 100.0 * fail / n, 100 * ci[0], 100 * ci[1]);
                w.flush();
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