package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.domain.AuditEventEntity;
import com.EDI.ZDT_HS.repository.AuditEventRepository;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
public class AuditVerifier {
    private final AuditEventRepository repo;

    public AuditVerifier(AuditEventRepository repo) {
        this.repo = repo;
    }

    public VerifyResult verify() {
        List<AuditEventEntity> events = repo.findAllByOrderBySeqAsc();
        String previous = AuditWriter.GENESIS;
        long expected = 1;

        for (AuditEventEntity e : events) {
            if (e.getSeq() != expected) {
                return new VerifyResult(false, e.getSeq(),
                    "sequence gap: expected " + expected);
            }

            if (!previous.equals(e.getPrevHash())) {
                return new VerifyResult(false, e.getSeq(),
                    "previous hash mismatch");
            }

            String calculated = AuditWriter.computeHash(
                e.getPrevHash(), e.getSeq(), e.getTimestamp(),
                e.getEventType(), e.getVersionId(), e.getActor(),
                e.getCorrelationId(), e.getPayload());

            if (!calculated.equals(e.getHash())) {
                return new VerifyResult(false, e.getSeq(),
                    "hash mismatch");
            }

            previous = e.getHash();
            expected++;
        }

        return new VerifyResult(true, expected - 1, "chain OK");
    }

    public record VerifyResult(boolean ok, long lastSeq, String message) {}
}
