package com.EDI.ZDT_HS.lifecycle;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

public class CloseRaceChild {
    // args: mode(calibrate|trial) modelPath delayMicros intraOpThreads
    public static void main(String[] a) throws Exception {
        String mode = a[0], model = a[1];
        long delayUs = Long.parseLong(a[2]);
        int threads = Integer.parseInt(a[3]);

        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        so.setIntraOpNumThreads(threads);
        OrtSession session = env.createSession(model, so);
        String in = session.getInputNames().iterator().next();
        float[] data = new float[1 * 3 * 224 * 224];
        long[] shape = {1, 3, 224, 224};

        // Warm-up: removes cold-start effects from the measured run
        for (int i = 0; i < 3; i++) runOnce(env, session, in, data, shape);

        if (mode.equals("calibrate")) {
            long[] t = new long[10];
            for (int i = 0; i < 10; i++) {
                long s = System.nanoTime();
                runOnce(env, session, in, data, shape);
                t[i] = System.nanoTime() - s;
            }
            Arrays.sort(t);
            long c0 = System.nanoTime();
            session.close();
            long idleCloseUs = (System.nanoTime() - c0) / 1000;
            System.out.println("CAL runMedianUs=" + t[5] / 1000 + " idleCloseUs=" + idleCloseUs);
            return;
        }

        AtomicInteger state = new AtomicInteger(0);
        AtomicLong enterNs = new AtomicLong();
        AtomicLong returnNs = new AtomicLong();
        AtomicReference<String> outcome = new AtomicReference<>("pending");

        Thread worker = new Thread(() -> {
            try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)) {
                Map<String, OnnxTensor> inputs = Map.of(in, t);
                enterNs.set(System.nanoTime());
                state.set(1);
                try (OrtSession.Result r = session.run(inputs)) {
                    outcome.set("late");
                }
            } catch (Throwable ex) {
                outcome.set("clean:" + ex.getClass().getSimpleName());
            }
            returnNs.set(System.nanoTime());
        });
        worker.start();
        while (state.get() == 0) Thread.onSpinWait();
        long target = enterNs.get() + delayUs * 1000L;
        while (System.nanoTime() < target) Thread.onSpinWait();

        boolean runDoneAtClose = outcome.get().equals("late");
        long c0 = System.nanoTime();
        String closeResult = "ok";
        try { session.close(); } catch (Throwable t) { closeResult = "threw:" + t.getClass().getSimpleName(); }
        long closeUs = (System.nanoTime() - c0) / 1000;

        worker.join(20_000);
        if (worker.isAlive()) {
            System.out.println("RESULT outcome=hung_worker closeUs=" + closeUs);
            System.out.flush();
            Runtime.getRuntime().halt(3);
        }
        System.out.println("RESULT outcome=" + outcome.get() + " close=" + closeResult
            + " closeUs=" + closeUs + " runDoneAtClose=" + runDoneAtClose
            + " runUs=" + (returnNs.get() - enterNs.get()) / 1000);
    }

    static void runOnce(OrtEnvironment env, OrtSession s, String in, float[] d, long[] sh) throws Exception {
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(d), sh);
             OrtSession.Result r = s.run(Map.of(in, t))) { }
    }
}