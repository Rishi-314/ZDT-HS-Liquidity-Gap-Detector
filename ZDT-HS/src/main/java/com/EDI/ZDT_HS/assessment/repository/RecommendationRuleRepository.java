package com.EDI.ZDT_HS.assessment.repository;

import com.EDI.ZDT_HS.assessment.domain.MetricStatus;
import com.EDI.ZDT_HS.assessment.domain.RecommendationRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RecommendationRuleRepository extends JpaRepository<RecommendationRuleEntity, Long> {
    Optional<RecommendationRuleEntity> findByMetricIdAndStatus(String metricId, MetricStatus status);
    List<RecommendationRuleEntity> findByMetricId(String metricId);
}
