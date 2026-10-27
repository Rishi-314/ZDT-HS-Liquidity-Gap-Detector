package com.EDI.ZDT_HS.repository;

import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface GovernedVersionRepository
        extends JpaRepository<GovernedVersionEntity, String> {
    List<GovernedVersionEntity> findAllByOrderByRegisteredAtDesc();
}
