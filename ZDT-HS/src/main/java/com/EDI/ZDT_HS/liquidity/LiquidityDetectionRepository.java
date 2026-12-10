package com.EDI.ZDT_HS.liquidity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LiquidityDetectionRepository extends JpaRepository<LiquidityDetectionEntity, Long> {
    List<LiquidityDetectionEntity> findTop50ByOrderByDetectedAtDesc();
    long countByDecision(String decision);
}
