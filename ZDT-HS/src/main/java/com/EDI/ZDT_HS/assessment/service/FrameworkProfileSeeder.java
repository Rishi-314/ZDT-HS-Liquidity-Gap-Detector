package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.repository.FrameworkProfileRepository;
import com.EDI.ZDT_HS.assessment.repository.RecommendationRuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Component
@Order(1)
public class FrameworkProfileSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FrameworkProfileSeeder.class);

    private final FrameworkProfileRepository profileRepo;
    private final RecommendationRuleRepository recommendationRepo;

    public FrameworkProfileSeeder(FrameworkProfileRepository profileRepo,
                                  RecommendationRuleRepository recommendationRepo) {
        this.profileRepo = profileRepo;
        this.recommendationRepo = recommendationRepo;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        seedProfilesIfMissing();
        seedDefaultRecommendationsIfMissing();
    }

    @Transactional
    public void seedProfilesIfMissing() {
        for (ModelCategory category : ModelCategory.values()) {
            var existingProfileOpt = profileRepo.findByCategoryAndActiveTrue(category);
            if (existingProfileOpt.isEmpty()) {
                FrameworkProfileEntity profile = buildProfile(category);
                profileRepo.save(profile);
                log.info("Seeded framework profile for category {} (version {})", category, profile.getVersion());
            } else {
                FrameworkProfileEntity profile = existingProfileOpt.get();
                boolean hasShapeMatch = profile.getCheckpoints().stream()
                        .flatMap(cp -> cp.getMetrics().stream())
                        .anyMatch(m -> "input_shape_match".equals(m.getMetricId()));
                if (!hasShapeMatch) {
                    profile.getCheckpoints().stream()
                            .filter(cp -> cp.getCheckpointType() == CheckpointType.VALIDATION)
                            .findFirst()
                            .ifPresent(val -> {
                                addMetric(val, "input_shape_match", "Input Shape Match", MetricDirection.HIGHER_BETTER,
                                        null, null, 1.0, MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED,
                                        "Verify input tensor shape matches expected model input specifications");
                                profileRepo.save(profile);
                                log.info("Appended input_shape_match to profile {}", category);
                            });
                }
            }
        }
    }

    private FrameworkProfileEntity buildProfile(ModelCategory category) {
        FrameworkProfileEntity profile = new FrameworkProfileEntity(
                category, null, 1, Instant.now(), true);

        switch (category) {
            case TRADITIONAL_ML -> configureTraditionalMl(profile);
            case DEEP_LEARNING -> configureDeepLearning(profile);
            case LLM -> configureLlm(profile);
            case GENERATIVE_AI -> configureGenerativeAi(profile);
            case OTHER -> configureOther(profile);
        }
        return profile;
    }

    private void configureTraditionalMl(FrameworkProfileEntity profile) {
        CheckpointDefinitionEntity val = addCheckpoint(profile, CheckpointType.VALIDATION, "Validation", 1, true);
        addMetric(val, "file_integrity", "File Integrity", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Verify model file checksum against registry");
        addMetric(val, "model_loads", "Model Loads", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Ensure model session can initialize properly");
        addMetric(val, "latency_p99_ms", "Latency P99", MetricDirection.LOWER_BETTER, 50.0, 100.0, 1.5,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Optimize inference pipeline or consider quantization");
        addMetric(val, "input_shape_match", "Input Shape Match", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Verify input tensor shape matches expected model input specifications");
        addMetric(val, "accuracy", "Validation Accuracy", MetricDirection.HIGHER_BETTER, 0.90, 0.80, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.SUBMITTED, "Retrain with balanced dataset or tune hyperparameters");
        addMetric(val, "f1_score", "F1 Score", MetricDirection.HIGHER_BETTER, 0.85, 0.75, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.SUBMITTED, "Analyze precision-recall tradeoff and class weights");

        CheckpointDefinitionEntity fairness = addCheckpoint(profile, CheckpointType.FAIRNESS_EXPLAINABILITY,
                "Fairness & Explainability", 2, true);
        addMetric(fairness, "fairness_gap", "Fairness Gap", MetricDirection.LOWER_BETTER, 0.05, 0.10, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.SUBMITTED, "Mitigate demographic disparity via re-weighing or adversarial debiasing");
    }

    private void configureDeepLearning(FrameworkProfileEntity profile) {
        CheckpointDefinitionEntity training = addCheckpoint(profile, CheckpointType.TRAINING, "Training", 1, true);
        addMetric(training, "overfitting_gap", "Overfitting Gap", MetricDirection.LOWER_BETTER, 0.05, 0.15, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.SUBMITTED, "Apply dropout, weight decay, or increase data volume");

        CheckpointDefinitionEntity val = addCheckpoint(profile, CheckpointType.VALIDATION, "Validation", 2, true);
        addMetric(val, "file_integrity", "File Integrity", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Verify model file checksum against registry");
        addMetric(val, "model_loads", "Model Loads", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Ensure model session can initialize properly");
        addMetric(val, "latency_p99_ms", "Latency P99", MetricDirection.LOWER_BETTER, 80.0, 150.0, 1.5,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Profile model layers and evaluate tensor runtime optimizations");
        addMetric(val, "throughput_rps", "Throughput (RPS)", MetricDirection.HIGHER_BETTER, 50.0, 20.0, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Scale concurrency or enable batching");
        addMetric(val, "memory_footprint_mb", "Memory Footprint (MB)", MetricDirection.LOWER_BETTER, 512.0, 1024.0, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Reduce model footprint via pruning or dynamic quantization");
        addMetric(val, "input_shape_match", "Input Shape Match", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Verify input tensor shape matches expected model input specifications");
        addMetric(val, "accuracy", "Validation Accuracy", MetricDirection.HIGHER_BETTER, 0.90, 0.80, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.SUBMITTED, "Inspect validation errors and regularization");

        CheckpointDefinitionEntity security = addCheckpoint(profile, CheckpointType.SECURITY_ROBUSTNESS,
                "Security & Robustness", 3, true);
        addMetric(security, "perturbation_robustness", "Perturbation Robustness", MetricDirection.HIGHER_BETTER, 0.85, 0.70, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Augment training with adversarial perturbations");
    }

    private void configureLlm(FrameworkProfileEntity profile) {
        CheckpointDefinitionEntity val = addCheckpoint(profile, CheckpointType.VALIDATION, "Validation", 1, true);
        addMetric(val, "file_integrity", "File Integrity", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Verify model artifact integrity");
        addMetric(val, "model_loads", "Model Loads", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Ensure model runtime initializes cleanly");
        addMetric(val, "latency_p99_ms", "Latency P99", MetricDirection.LOWER_BETTER, 200.0, 500.0, 1.5,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Implement KV cache optimization or speculative decoding");
        addMetric(val, "context_window_tokens", "Context Window Tokens", MetricDirection.HIGHER_BETTER, 4096.0, 2048.0, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Verify rotary embeddings and position scaling");
        addMetric(val, "input_shape_match", "Input Shape Match", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Verify input tensor shape matches expected model input specifications");
        addMetric(val, "hallucination_rate", "Hallucination Rate", MetricDirection.LOWER_BETTER, 0.05, 0.10, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.SUBMITTED, "Enhance grounding context and implement citation validation");
        addMetric(val, "faithfulness_score", "Faithfulness Score", MetricDirection.HIGHER_BETTER, 0.90, 0.75, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.SUBMITTED, "Fine-tune attribution alignment and chain-of-thought verification");

        CheckpointDefinitionEntity sec = addCheckpoint(profile, CheckpointType.SECURITY_ROBUSTNESS,
                "Security & Robustness", 2, true);
        addMetric(sec, "toxicity_rate", "Toxicity Rate", MetricDirection.LOWER_BETTER, 0.01, 0.03, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.SUBMITTED, "Apply RLHF / DPO moderation filters and safety guardrails");
        addMetric(sec, "prompt_injection_success", "Prompt Injection Success Rate", MetricDirection.LOWER_BETTER, 0.01, 0.05, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.SUBMITTED, "Implement input sanitization and prompt delimiter fencing");
    }

    private void configureGenerativeAi(FrameworkProfileEntity profile) {
        CheckpointDefinitionEntity val = addCheckpoint(profile, CheckpointType.VALIDATION, "Validation", 1, true);
        addMetric(val, "file_integrity", "File Integrity", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Verify generator artifact integrity");
        addMetric(val, "model_loads", "Model Loads", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Ensure generator runtime loads successfully");
        addMetric(val, "latency_p99_ms", "Latency P99", MetricDirection.LOWER_BETTER, 300.0, 700.0, 1.5,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Optimize step scheduler and diffusion sampler");
        addMetric(val, "input_shape_match", "Input Shape Match", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Verify input tensor shape matches expected model input specifications");
        addMetric(val, "fid_score", "Fréchet Inception Distance (FID)", MetricDirection.LOWER_BETTER, 30.0, 60.0, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.SUBMITTED, "Tune diffusion steps and guidance scale for fidelity");

        CheckpointDefinitionEntity sec = addCheckpoint(profile, CheckpointType.SECURITY_ROBUSTNESS,
                "Security & Robustness", 2, true);
        addMetric(sec, "safety_flag_rate", "Safety Flag Rate", MetricDirection.LOWER_BETTER, 0.005, 0.02, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.SUBMITTED, "Calibrate output safety filter sensitivity and blocklist");
    }

    private void configureOther(FrameworkProfileEntity profile) {
        CheckpointDefinitionEntity val = addCheckpoint(profile, CheckpointType.VALIDATION, "Validation", 1, true);
        addMetric(val, "file_integrity", "File Integrity", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Verify file checksum against registry");
        addMetric(val, "model_loads", "Model Loads", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.CRITICAL, true, EvidenceProvenance.COMPUTED, "Ensure model session can initialize");
        addMetric(val, "input_shape_match", "Input Shape Match", MetricDirection.HIGHER_BETTER, null, null, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.COMPUTED, "Verify input tensor shape matches expected model input specifications");
        addMetric(val, "custom_metric", "Custom Metric", MetricDirection.HIGHER_BETTER, 0.80, 0.60, 1.0,
                MetricSeverity.STANDARD, true, EvidenceProvenance.SUBMITTED, "Evaluate custom metric pipeline and submitted evidence");
    }

    private CheckpointDefinitionEntity addCheckpoint(FrameworkProfileEntity profile, CheckpointType type,
                                                     String displayName, int ordinal, boolean required) {
        CheckpointDefinitionEntity cp = new CheckpointDefinitionEntity(profile, type, displayName, ordinal, required);
        profile.getCheckpoints().add(cp);
        return cp;
    }

    private void addMetric(CheckpointDefinitionEntity checkpoint, String metricId, String name,
                           MetricDirection direction, Double warnBound, Double failBound,
                           double weight, MetricSeverity severity, boolean required,
                           EvidenceProvenance evidenceMode, String recommendationText) {
        MetricDefinitionEntity m = new MetricDefinitionEntity(
                checkpoint, metricId, name, direction, warnBound, failBound,
                weight, severity, required, evidenceMode, recommendationText);
        checkpoint.getMetrics().add(m);
    }

    private void seedDefaultRecommendationsIfMissing() {
        seedRecommendation("file_integrity", MetricStatus.FAIL, "File checksum mismatch: model artifact may be corrupted or tampered with.");
        seedRecommendation("model_loads", MetricStatus.FAIL, "Model runtime initialization failed: check ONNX model architecture and opset.");
        seedRecommendation("latency_p99_ms", MetricStatus.FAIL, "P99 latency breached critical limit: investigate bottlenecks, threading, or memory allocation.");
        seedRecommendation("latency_p99_ms", MetricStatus.WARNING, "P99 latency is approaching warning threshold: consider latency optimization or scaling.");
        seedRecommendation("input_shape_match", MetricStatus.FAIL, "Input tensor dimensions mismatch registered model contract.");
        seedRecommendation("accuracy", MetricStatus.FAIL, "Accuracy is below minimum acceptable threshold: model retraining required.");
        seedRecommendation("accuracy", MetricStatus.WARNING, "Accuracy is within warning boundary: monitor validation metrics closely.");
        seedRecommendation("f1_score", MetricStatus.FAIL, "F1 score is below acceptable baseline: re-evaluate classification threshold.");
        seedRecommendation("fairness_gap", MetricStatus.FAIL, "Fairness gap exceeds critical tolerance: bias mitigation required.");
        seedRecommendation("hallucination_rate", MetricStatus.FAIL, "Hallucination rate exceeds tolerance: verify factual grounding.");
        seedRecommendation("toxicity_rate", MetricStatus.FAIL, "Toxicity rate exceeds critical threshold: strengthen moderation guardrails.");
        seedRecommendation("prompt_injection_success", MetricStatus.FAIL, "Prompt injection vulnerability detected: upgrade defense fences.");
        seedRecommendation("fid_score", MetricStatus.FAIL, "FID score indicates degraded generation quality: recalibrate sampler.");
        seedRecommendation("safety_flag_rate", MetricStatus.FAIL, "Safety flags exceed tolerance: review sensitive content classifier.");
    }

    private void seedRecommendation(String metricId, MetricStatus status, String text) {
        if (recommendationRepo.findByMetricIdAndStatus(metricId, status).isEmpty()) {
            recommendationRepo.save(new RecommendationRuleEntity(metricId, status, text));
        }
    }
}
