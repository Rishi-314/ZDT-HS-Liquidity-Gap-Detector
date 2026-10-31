package com.EDI.ZDT_HS.assessment.repository;

import com.EDI.ZDT_HS.assessment.domain.CheckpointResultEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CheckpointResultRepository extends JpaRepository<CheckpointResultEntity, Long> {
    List<CheckpointResultEntity> findByAssessmentId(String assessmentId);
}
