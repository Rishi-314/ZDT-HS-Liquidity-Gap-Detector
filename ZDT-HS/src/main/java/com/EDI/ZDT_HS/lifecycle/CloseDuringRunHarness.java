package com.EDI.ZDT_HS.lifecycle;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

/**
 * Parent harness. Sweeps close-delay across the whole run duration.
 * Runs each delay N times, forked JVM per trial.
 */
public final class CloseDuringRunHarness {

    private static final String MODEL_PATH =
            "src/main/resources/models/resnet50.onnx";

    // Sweep: 0 catches the check-then-act race at run() entry.
    // Larger values catch mid-run and post-run close.
    private static final long[] DELAYS_MS = {
            0, 1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 3500, 5000
    };

    private static final int TRIALS_PER_DELAY = 20;
    private static final long TRIAL_TIMEOUT_SEC = 30;

    public static void main(String[] args) throws Exception {
        String javaBin = System.getProperty("java.home")
                + File.separator + "bin" + File.separator + "java";
        String classpath = System.getProperty("java.class.path");

        Path workDir = Paths.get(".").toAbsolutePath();

        System.out.println("model=" + MODEL_PATH);
        System.out.println("trialsPerDelay=" + TRIALS_PER_DELAY);
        System.out.println();
        System.out.printf("%-8s %-8s %-8s %-8s %-8s %-8s%n",
                "delayMs", "clean", "late", "other", "hung", "crashed");

        int totalCrashes = 0;

        for (long delay : DELAYS_MS) {
            int clean = 0, late = 0, other = 0, hung = 0, crashed = 0;

            for (int i = 0; i < TRIALS_PER_DELAY; i++) {
                long hsErrBefore = countHsErrFiles(workDir);
                int code = runTrial(javaBin, classpath, MODEL_PATH, delay, workDir);
                long hsErrAfter = countHsErrFiles(workDir);

                if (hsErrAfter > hsErrBefore) {
                    crashed++;
                    totalCrashes++;
                    continue;
                }

                switch (code) {
                    case 0 -> clean++;
                    case 1 -> late++;
                    case 2 -> other++;
                    case 3 -> hung++;
                    case 4 -> other++;   // close_blocked folded in
                    default -> other++;
                }
            }

            System.out.printf("%-8d %-8d %-8d %-8d %-8d %-8d%n",
                    delay, clean, late, other, hung, crashed);
        }

        System.out.println();
        System.out.println("totalCrashTrials=" + totalCrashes);
        System.out.println("hs_err files: " + countHsErrFiles(workDir));
    }

    private static int runTrial(String javaBin, String classpath,
                                String modelPath, long delayMs, Path workDir)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(
                javaBin,
                "-XX:+HeapDumpOnOutOfMemoryError",
                "-cp", classpath,
                CloseDuringRunChild.class.getName(),
                modelPath,
                Long.toString(delayMs)
        );
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);

        Process p = pb.start();

        // Drain stdout to avoid pipe-buffer deadlock
        Thread drainer = new Thread(() -> {
            try (var in = p.getInputStream()) {
                in.transferTo(System.out);
            } catch (IOException ignored) {}
        });
        drainer.setDaemon(true);
        drainer.start();

        boolean exited = p.waitFor(TRIAL_TIMEOUT_SEC, TimeUnit.SECONDS);
        if (!exited) {
            p.destroyForcibly();
            p.waitFor(5, TimeUnit.SECONDS);
            return 3;   // hung
        }
        return p.exitValue();
    }

    private static long countHsErrFiles(Path dir) {
        try (var s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().startsWith("hs_err_pid"))
                    .count();
        } catch (IOException e) {
            return 0;
        }
    }

    private CloseDuringRunHarness() {}
}