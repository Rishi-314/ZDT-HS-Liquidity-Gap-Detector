package com.EDI.ZDT_HS.assessment.controller;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.repository.FrameworkProfileRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/governance/frameworks")
public class FrameworkController {

    private final FrameworkProfileRepository profileRepo;

    public FrameworkController(FrameworkProfileRepository profileRepo) {
        this.profileRepo = profileRepo;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<FrameworkProfileDto> listFrameworks() {
        return profileRepo.findByActiveTrue().stream()
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    private FrameworkProfileDto toDto(FrameworkProfileEntity p) {
        List<CheckpointDefinitionDto> checkpoints = p.getCheckpoints().stream()
                .map(this::toDto)
                .collect(Collectors.toList());

        return new FrameworkProfileDto(
                p.getId(),
                p.getCategory().name(),
                p.getUseCaseOverlay(),
                p.getVersion(),
                p.isActive(),
                checkpoints
        );
    }

    private CheckpointDefinitionDto toDto(CheckpointDefinitionEntity c) {
        List<MetricDefinitionDto> metrics = c.getMetrics().stream()
                .map(this::toDto)
                .collect(Collectors.toList());

        return new CheckpointDefinitionDto(
                c.getId(),
                c.getCheckpointType().name(),
                c.getDisplayName(),
                c.getOrdinal(),
                c.isRequired(),
                metrics
        );
    }

    private MetricDefinitionDto toDto(MetricDefinitionEntity m) {
        return new MetricDefinitionDto(
                m.getId(),
                m.getMetricId(),
                m.getName(),
                m.getDirection().name(),
                m.getWarnBound(),
                m.getFailBound(),
                m.getWeight(),
                m.getSeverity().name(),
                m.isRequired(),
                m.getEvidenceMode().name(),
                m.getRecommendationText()
        );
    }

    public record FrameworkProfileDto(
            Long id,
            String category,
            String useCaseOverlay,
            int version,
            boolean active,
            List<CheckpointDefinitionDto> checkpoints
    ) {}

    public record CheckpointDefinitionDto(
            Long id,
            String checkpointType,
            String displayName,
            int ordinal,
            boolean required,
            List<MetricDefinitionDto> metrics
    ) {}

    public record MetricDefinitionDto(
            Long id,
            String metricId,
            String name,
            String direction,
            Double warnBound,
            Double failBound,
            double weight,
            String severity,
            boolean required,
            String evidenceMode,
            String recommendationText
    ) {}
}
