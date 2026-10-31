package com.EDI.ZDT_HS.assessment.repository;

import com.EDI.ZDT_HS.assessment.domain.FrameworkProfileEntity;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FrameworkProfileRepository extends JpaRepository<FrameworkProfileEntity, Long> {
    Optional<FrameworkProfileEntity> findByCategoryAndActiveTrue(ModelCategory category);
    Optional<FrameworkProfileEntity> findByCategoryAndUseCaseOverlayAndActiveTrue(ModelCategory category, String useCaseOverlay);
    List<FrameworkProfileEntity> findByActiveTrue();
}
