package com.aegle.monitoring;

import com.aegle.audit.AuditService;
import com.aegle.security.Actor;
import com.aegle.security.CurrentUserService;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * How a model is doing since it went live, counted from this organisation's own reviews.
 *
 * <p>Open to everyone signed in: a clinician deciding how much weight to give a finding has as much
 * business knowing the model has drifted as the admin who would roll it back. Nothing here names a
 * patient or a reviewer, so there is no reason to keep it from them.
 */
@RestController
@RequestMapping("/api/models")
public class PerformanceController {

    private final PerformanceService performance;
    private final CurrentUserService users;
    private final AuditService audit;

    public PerformanceController(PerformanceService performance, CurrentUserService users, AuditService audit) {
        this.performance = performance;
        this.users = users;
        this.audit = audit;
    }

    /** The version now live, which is what the catalogue page has to hand. */
    @GetMapping("/{modelId}/performance")
    public PerformanceService.Report activeVersion(@PathVariable UUID modelId) {
        Actor actor = users.require();
        return recorded(actor, "ai_model", modelId, performance.activeVersionReport(actor.orgId(), modelId));
    }

    /** A particular version, including one that has since been replaced. */
    @GetMapping("/versions/{modelVersionId}/performance")
    public PerformanceService.Report version(@PathVariable UUID modelVersionId) {
        Actor actor = users.require();
        return recorded(actor, "model_version", modelVersionId, performance.report(actor.orgId(), modelVersionId));
    }

    private PerformanceService.Report recorded(Actor actor, String kind, UUID id, PerformanceService.Report report) {
        audit.record(actor.orgId(), actor.userId(), "MODEL_PERFORMANCE_VIEWED", kind, id.toString(),
                Map.of("state", report.sentinel() == null ? "NO_BASELINE" : report.sentinel().state().name()));
        return report;
    }
}
