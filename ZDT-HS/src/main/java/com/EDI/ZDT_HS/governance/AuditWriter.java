package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.domain.AuditEventEntity;
import com.EDI.ZDT_HS.repository.AuditEventRepository;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.TreeMap;

@Component
public class AuditWriter {
    public static final String GENESIS = "0".repeat(64);

    private final AuditEventRepository repo;
    private final ObjectMapper mapper;
    private final TransactionTemplate txTemplate;

    public AuditWriter(AuditEventRepository repo, ObjectMapper mapper) {
        this(repo, mapper, null);
    }

    @Autowired
    public AuditWriter(
            AuditEventRepository repo,
            ObjectMapper mapper,
            PlatformTransactionManager txManager) {
        this.repo = repo;
        this.mapper = mapper.rebuild()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .build();
        if (txManager != null) {
            TransactionTemplate tt = new TransactionTemplate(txManager);
            tt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.txTemplate = tt;
        } else {
            this.txTemplate = null;
        }
    }

    public synchronized AuditEventEntity append(
            String eventType, String versionId, String actor,
            Map<String, Object> payload) {
        if (txTemplate != null) {
            // Execute and commit the transaction inside the synchronized block so concurrent
            // writers (e.g., SelfHealingService daemon) never interleave seq/prevHash commits.
            return txTemplate.execute(status -> appendInternal(eventType, versionId, actor, payload));
        }
        return appendInternal(eventType, versionId, actor, payload);
    }

    private AuditEventEntity appendInternal(
            String eventType, String versionId, String actor,
            Map<String, Object> payload) {
        try {
            var latest = repo.lockLatest();
            if (latest.isEmpty()) {
                latest = repo.findTopByOrderBySeqDesc();
            }
            long seq = latest.map(e -> e.getSeq() + 1).orElse(1L);
            String previous = latest.map(AuditEventEntity::getHash)
                                    .orElse(GENESIS);

            String json = mapper.writeValueAsString(
                payload == null ? Map.of() : new TreeMap<>(payload));

            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            String correlationId = MDC.get("correlationId");

            AuditEventEntity event = new AuditEventEntity();
            event.setSeq(seq);
            event.setTimestamp(now);
            event.setEventType(eventType);
            event.setVersionId(versionId);
            event.setActor(actor);
            event.setCorrelationId(correlationId);
            event.setPayload(json);
            event.setPrevHash(previous);
            event.setHash(computeHash(previous, seq, now, eventType,
                versionId, actor, correlationId, json));

            return repo.saveAndFlush(event);
        } catch (Exception ex) {
            throw new AuditException("Audit append failed", ex);
        }
    }

    public static String computeHash(
            String prevHash, long seq, Instant timestamp,
            String eventType, String versionId, String actor,
            String correlationId, String payload) {
        String canonical = String.join("|",
            prevHash,
            Long.toString(seq),
            timestamp.toString(),
            eventType,
            versionId == null ? "" : versionId,
            actor == null ? "" : actor,
            correlationId == null ? "" : correlationId,
            payload == null ? "" : payload);

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte b : digest) {
                result.append(String.format("%02x", b & 0xff));
            }
            return result.toString();
        } catch (Exception ex) {
            throw new AuditException("SHA-256 unavailable", ex);
        }
    }

    public static class AuditException extends RuntimeException {
        public AuditException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
