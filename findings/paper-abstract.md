# Draft Abstract (Revised)

Hot-swapping machine learning models — replacing an in-service model
without restarting the service — is presented in the literature as a
solved capability. The Acumos platform's "Reusable MLOps" concept
describes a `/model` endpoint that overwrites the active model file
in place, claiming continuous model deployment without service
teardown. However, this pattern has not been empirically characterized
at the native boundary where model sessions are created and destroyed.

We present ZDT-HS, a from-scratch reproduction of the Acumos hot-swap
pattern in Spring Boot 4.0.8 with ONNX Runtime 1.19.2. We stress-test
it under three experiments across two model scales (MNIST-12 at 26 KB;
ResNet-50 v1.5 at ~100 MB). We identify three structural defects in
the naive refcount-based design — stale map entries, unbounded
pinning, and JVM retention — and implement an incremental protocol
redesign that closes the first and third and bounds the second.

Our first mitigation, timeout-based forced eviction, is standard
engineering. We then test the case that mitigation is designed for:
closing a session while `run()` is executing on another thread. Using
a forked-JVM harness across 1,400 trials, we find that
`OrtSession.close()` racing a live `run()` produces a native crash in
**99–100% of trials inside a well-defined window**, with
`EXCEPTION_ACCESS_VIOLATION` in `onnxruntime.dll`. Source inspection
of ONNX Runtime 1.19.2 shows the root cause: `closed` is a plain
non-volatile boolean, `run()` performs a check-then-act without
atomicity, and `close()` frees the native handle without waiting for
in-flight runs. There is no lock, no CAS, and no active-run counter.

We further show that the correct primitive — `RunOptions.setTerminate` —
exists in the Java binding and is undocumented as the required
mitigation path. A retirement state machine built around it
(ACTIVE → DRAINING → TERMINATING → CLOSING, with a QUARANTINED
fallback) eliminates the crash: 0 failures across 200 harness trials
at both a hazard-window delay and a post-inference delay, and clean
503s with retry-safe structured bodies at the application level
(slow request aborts in under 1 second of a 10-second scheduled run).

The contribution is threefold: (1) the first empirical
characterization, to our knowledge, of the native hazard in ONNX
Runtime session teardown during inference, quantified across 1,400
trials with Wilson intervals; (2) a documented gap between the
runtime's required coordination pattern and its Javadoc; and (3) a
validated application-layer protocol that uses the runtime's own
`setTerminate` primitive to achieve bounded eviction without crash.

The measured cost of bounded memory under the original
sleep-before-run workload (+4.35 MB growth, 0.17% client error rate
across 2,857 requests) is superseded by this redesign and does not
apply to live-inference overlap.