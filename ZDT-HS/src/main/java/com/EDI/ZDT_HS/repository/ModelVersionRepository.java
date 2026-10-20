package com.EDI.ZDT_HS.repository;

import com.EDI.ZDT_HS.domain.ModelVersionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ModelVersionRepository extends JpaRepository<ModelVersionEntity, Long> {

    List<ModelVersionEntity> findByVersionIdOrderByLoadedAtDesc(String versionId);

    Optional<ModelVersionEntity> findTopByVersionIdOrderByLoadedAtDesc(String versionId);

    @Query("SELECT m FROM ModelVersionEntity m WHERE m.closedAt IS NULL ORDER BY m.loadedAt DESC")
    List<ModelVersionEntity> findOpenVersions();

    @Query("SELECT m FROM ModelVersionEntity m ORDER BY m.loadedAt DESC")
    List<ModelVersionEntity> findAllByOrderByLoadedAtDesc();
}
