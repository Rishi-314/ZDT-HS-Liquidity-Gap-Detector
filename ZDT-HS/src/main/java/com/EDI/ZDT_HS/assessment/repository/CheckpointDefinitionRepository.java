package com.EDI.ZDT_HS.assessment.repository;

import com.EDI.ZDT_HS.assessment.domain.CheckpointDefinitionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CheckpointDefinitionRepository extends JpaRepository<CheckpointDefinitionEntity, Long> {
    List<CheckpointDefinitionEntity> findByProfileIdOrderByOrdinalAsc(Long profileId);
}
