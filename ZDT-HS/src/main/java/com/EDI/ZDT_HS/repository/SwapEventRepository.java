package com.EDI.ZDT_HS.repository;

import com.EDI.ZDT_HS.domain.SwapEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface SwapEventRepository extends JpaRepository<SwapEventEntity, Long> {

    List<SwapEventEntity> findTop50ByOrderBySwappedAtDesc();
}
