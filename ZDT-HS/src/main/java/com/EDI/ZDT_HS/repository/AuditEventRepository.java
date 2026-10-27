package com.EDI.ZDT_HS.repository;

import com.EDI.ZDT_HS.domain.AuditEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface AuditEventRepository
        extends JpaRepository<AuditEventEntity, Long> {
    Optional<AuditEventEntity> findTopByOrderBySeqDesc();
    List<AuditEventEntity> findAllByOrderBySeqAsc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query(
        "select e from AuditEventEntity e where e.seq = " +
        "(select max(x.seq) from AuditEventEntity x)")
    Optional<AuditEventEntity> lockLatest();
}
