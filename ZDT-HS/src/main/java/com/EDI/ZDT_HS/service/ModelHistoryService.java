package com.EDI.ZDT_HS.service;

import com.EDI.ZDT_HS.domain.ModelVersionEntity;
import com.EDI.ZDT_HS.domain.SwapEventEntity;
import com.EDI.ZDT_HS.repository.ModelVersionRepository;
import com.EDI.ZDT_HS.repository.SwapEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class ModelHistoryService {

    private static final Logger log = LoggerFactory.getLogger(ModelHistoryService.class);

    private final ModelVersionRepository versionRepo;
    private final SwapEventRepository swapRepo;

    public ModelHistoryService(ModelVersionRepository versionRepo,
                               SwapEventRepository swapRepo) {
        this.versionRepo = versionRepo;
        this.swapRepo = swapRepo;
    }

    @Transactional
    public void recordLoad(String versionId, String instanceId, String modelPath) {
        ModelVersionEntity e = new ModelVersionEntity(
                versionId, instanceId, modelPath, Instant.now());
        versionRepo.save(e);
        log.debug("History — recorded load of {} (instance={})", versionId, instanceId);
    }

    @Transactional
    public void recordClose(String versionId, String instanceId, String finalState) {
        List<ModelVersionEntity> recent = versionRepo.findByVersionIdOrderByLoadedAtDesc(versionId);
        Optional<ModelVersionEntity> match = recent.stream()
                .filter(v -> v.getInstanceId().equals(instanceId))
                .filter(v -> v.getClosedAt() == null)
                .findFirst();
        match.ifPresent(v -> {
            v.setClosedAt(Instant.now());
            v.setFinalState(finalState);
            versionRepo.save(v);
            log.debug("History — recorded close of {} (state={})", versionId, finalState);
        });
    }

    @Transactional
    public void recordSwap(String fromVersion, String toVersion) {
        String corr = MDC.get("correlationId");
        SwapEventEntity e = new SwapEventEntity(fromVersion, toVersion, Instant.now(), corr);
        swapRepo.save(e);
        log.debug("History — recorded swap {} -> {}", fromVersion, toVersion);
    }

    public List<ModelVersionEntity> recentVersions() {
        return versionRepo.findAllByOrderByLoadedAtDesc();
    }

    public List<SwapEventEntity> recentSwaps() {
        return swapRepo.findTop50ByOrderBySwappedAtDesc();
    }

    /**
     * Startup recovery: find any versions that were loaded but never closed
     * (from a previous run that crashed), mark them as abandoned.
     */
    @Transactional
    public int markAbandonedOnStartup() {
        List<ModelVersionEntity> open = versionRepo.findOpenVersions();
        int count = 0;
        for (ModelVersionEntity v : open) {
            v.setClosedAt(Instant.now());
            v.setFinalState("ABANDONED_ON_RESTART");
            versionRepo.save(v);
            count++;
        }
        if (count > 0) {
            log.warn("Startup recovery — {} version(s) abandoned from previous run", count);
        }
        return count;
    }
}
