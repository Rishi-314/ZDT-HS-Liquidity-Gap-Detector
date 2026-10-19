
---

## What's next — pick one

**Option A — Write the state machine into `ModelVersion` and `InferenceService`.** The validation is at the harness level; now we implement it in the actual protocol. About 200 lines across 2 files. This is what turns the harness result into a working system.

**Option B — Do the cross-platform checks first** (JDK 21, Linux, latest ORT). About 2 hours of runs on a cooled machine, but strengthens the paper substantially.

**Option C — Write the paper.** We have a complete arc: hazard, root cause, fix, validation. The remaining checks are rigor, not novelty.

**My recommendation: Option A.** The state machine implementation is what the paper's "fix" section needs. Cross-platform checks can happen after the code is in place — and if the implementation happens to reveal anything new (e.g., a subtle state ordering issue), we want to know before writing.

Reply with your preference and I'll ship the code.