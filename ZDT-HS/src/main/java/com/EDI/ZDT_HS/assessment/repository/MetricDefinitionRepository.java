package com.EDI.ZDT_HS.assessment.repository;

import com.EDI.ZDT_HS.assessment.domain.MetricDefinitionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MetricDefinitionRepository extends JpaRepository<MetricDefinitionEntity, Long> {
    List<MetricDefinitionEntity> findByCheckpointDefinitionId(Long checkpointDefinitionId);
    Optional<MetricDefinitionEntity> findByMetricId(String metricId);
}
