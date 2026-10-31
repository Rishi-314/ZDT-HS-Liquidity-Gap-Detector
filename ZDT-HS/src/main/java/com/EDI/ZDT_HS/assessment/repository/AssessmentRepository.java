package com.EDI.ZDT_HS.assessment.repository;

import com.EDI.ZDT_HS.assessment.domain.AssessmentEntity;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AssessmentRepository extends JpaRepository<AssessmentEntity, String> {
    List<AssessmentEntity> findAllByOrderByStartedAtDesc();
    List<AssessmentEntity> findByVersionIdOrderByStartedAtDesc(String versionId);
    Optional<AssessmentEntity> findTopByVersionIdOrderByStartedAtDesc(String versionId);

    @EntityGraph(attributePaths = {"checkpointResults", "metricResults"})
    Optional<AssessmentEntity> findWithDetailsById(String id);
}
