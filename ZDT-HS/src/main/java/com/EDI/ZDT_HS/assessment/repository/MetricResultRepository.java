package com.EDI.ZDT_HS.assessment.repository;

import com.EDI.ZDT_HS.assessment.domain.MetricResultEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MetricResultRepository extends JpaRepository<MetricResultEntity, Long> {
    List<MetricResultEntity> findByAssessmentId(String assessmentId);
    Optional<MetricResultEntity> findByAssessmentIdAndMetricId(String assessmentId, String metricId);
}
