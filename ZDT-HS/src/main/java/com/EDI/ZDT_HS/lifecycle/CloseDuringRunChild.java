package com.EDI.ZDT_HS.lifecycle;

import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * One close-during-run trial. Forked by CloseDuringRunHarness.
 *
 * Args: <model-path> <delay-ms>
 *
 * Exit codes:
 *   0  = clean IllegalStateException from run()   (expected under safe close)
 *   1  = run() completed normally before close    (close was too late)
 *   2  = run() threw some other exception         (unexpected)
 *   3  = runner thread hung after close           (bad)
 *   4  = close() blocked > 5 s                    (bad — close is not forcing)
 *   5  = child setup failed
 */
public final class CloseDuringRunChild {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: CloseDuringRunChild <model> <delayMs>");
            System.exit(5);
        }
        String modelPath = args[0];
        long delayMs = Long.parseLong(args[1]);

        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession session;
        try {
            session = env.createSession(modelPath, new OrtSession.SessionOptions());
        } catch (Throwable t) {
            System.err.println("createSession failed: " + t);
            System.exit(5);
            return;
        }

        // Large input so run() has non-trivial duration
        float[] data = new float[150528];
        long[] shape = {1, 3, 224, 224};

        AtomicReference<String> outcome = new AtomicReference<>("pending");
        CountDownLatch runEntered = new CountDownLatch(1);

        Thread runner = new Thread(() -> {
            try (OnnxTensor tensor = OnnxTensor.createTensor(
                    env, FloatBuffer.wrap(data), shape)) {

                String inputName = session.getInputNames().iterator().next();
                Map<String, OnnxTensor> inputs = Collections.singletonMap(inputName, tensor);

                runEntered.countDown();
                try (OrtSession.Result r = session.run(inputs)) {
                    outcome.set("run_completed");
                }
            } catch (IllegalStateException ise) {
                outcome.set("clean_exception: " + ise.getMessage());
            } catch (Throwable t) {
                outcome.set("unexpected: " + t.getClass().getName() + ": " + t.getMessage());
            }
        }, "runner");

        runner.setDaemon(true);
        runner.start();
        runEntered.await();

        // Delay sweep: 0 tests the check-then-act race at run() entry
        Thread.sleep(delayMs);

        long closeStartNs = System.nanoTime();
        try {
            session.close();
        } catch (Throwable t) {
            // close() throwing is itself informative; do not mask
            System.err.println("close() threw: " + t.getClass().getName() + ": " + t.getMessage());
        }
        long closeMs = (System.nanoTime() - closeStartNs) / 1_000_000L;

        if (closeMs > 5_000) {
            System.out.println("RESULT delay=" + delayMs
                    + " closeBlockedMs=" + closeMs + " outcome=close_blocked");
            Runtime.getRuntime().halt(4);
        }

        runner.join(20_000);
        if (runner.isAlive()) {
            System.out.println("RESULT delay=" + delayMs
                    + " closeMs=" + closeMs + " outcome=runner_hung");
            Runtime.getRuntime().halt(3);
        }

        String result = outcome.get();
        System.out.println("RESULT delay=" + delayMs
                + " closeMs=" + closeMs + " outcome=" + result);

        if (result.startsWith("clean_exception"))       System.exit(0);
        else if (result.equals("run_completed"))        System.exit(1);
        else if (result.startsWith("unexpected"))       System.exit(2);
        else                                            System.exit(5);
    }

    private CloseDuringRunChild() {}
}