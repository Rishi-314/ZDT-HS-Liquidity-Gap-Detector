package com.EDI.ZDT_HS.liquidity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ModelChangeEventRepository extends JpaRepository<ModelChangeEventEntity, Long> {
    List<ModelChangeEventEntity> findTop100ByOrderByDetectedAtDesc();
    List<ModelChangeEventEntity> findTop100ByCategoryOrderByDetectedAtDesc(String category);
    long countByAcknowledgedFalse();
    List<ModelChangeEventEntity> findByAcknowledgedFalse();
}
