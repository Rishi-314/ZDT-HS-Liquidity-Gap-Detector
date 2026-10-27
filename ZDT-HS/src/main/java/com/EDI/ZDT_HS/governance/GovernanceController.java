package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.domain.AuditEventEntity;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.repository.AuditEventRepository;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/governance")
public class GovernanceController {
    private final GovernanceService service;
    private final AuditVerifier verifier;
    private final AuditEventRepository auditRepo;

    public GovernanceController(
            GovernanceService service,
            AuditVerifier verifier,
            AuditEventRepository auditRepo) {
        this.service = service;
        this.verifier = verifier;
        this.auditRepo = auditRepo;
    }

    @PostMapping("/versions")
    public GovernedVersionEntity register(
            @RequestParam String versionId,
            @RequestParam String path,
            @RequestParam String actor,
            @RequestParam(required = false) String reason) throws Exception {
        return service.register(versionId, path, actor, reason);
    }

    @PostMapping("/versions/{id}/validate")
    public GovernedVersionEntity validate(
            @PathVariable String id, @RequestParam String actor) {
        return service.validate(id, actor);
    }

    @PostMapping("/versions/{id}/approve")
    public GovernedVersionEntity approve(
            @PathVariable String id,
            @RequestParam String actor,
            @RequestParam(required = false) String comment) {
        return service.approve(id, actor, comment);
    }

    @PostMapping("/versions/{id}/reject")
    public GovernedVersionEntity reject(
            @PathVariable String id,
            @RequestParam String actor,
            @RequestParam String reason) {
        return service.reject(id, actor, reason);
    }

    @GetMapping("/versions")
    public List<GovernedVersionEntity> list() {
        return service.list();
    }

    @GetMapping("/versions/{id}")
    public GovernedVersionEntity get(@PathVariable String id) {
        return service.get(id);
    }

    @GetMapping("/audit")
    public List<AuditEventEntity> audit() {
        return auditRepo.findAllByOrderBySeqAsc();
    }

    @GetMapping("/audit/verify")
    public AuditVerifier.VerifyResult verify() {
        return verifier.verify();
    }
}
