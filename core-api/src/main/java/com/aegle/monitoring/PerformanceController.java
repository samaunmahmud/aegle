package com.aegle.monitoring;

import com.aegle.security.CurrentUserService;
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
    private final DriftService drift;
    private final CurrentUserService users;

    public PerformanceController(PerformanceService performance, DriftService drift, CurrentUserService users) {
        this.performance = performance;
        this.drift = drift;
        this.users = users;
    }

    /** The version now live, which is what the catalogue page has to hand. */
    @GetMapping("/{modelId}/performance")
    public PerformanceService.Report activeVersion(@PathVariable UUID modelId) {
        return performance.activeVersionReport(users.require(), modelId);
    }

    /** A particular version, including one that has since been replaced. */
    @GetMapping("/versions/{modelVersionId}/performance")
    public PerformanceService.Report version(@PathVariable UUID modelVersionId) {
        return performance.report(users.require(), modelVersionId);
    }

    /**
     * Whether the data arriving still looks like the data this version started on.
     *
     * <p>Uses no outcomes at all, so it answers before anybody knows whether a prediction was
     * right. It cannot say the model got worse — only that the conditions have moved, which is a
     * reason to read the performance report above it.
     */
    @GetMapping("/{modelId}/drift")
    public DriftService.DriftReport activeVersionDrift(@PathVariable UUID modelId) {
        return drift.activeVersion(users.require(), modelId);
    }

    /** A particular version, including one that has since been replaced. */
    @GetMapping("/versions/{modelVersionId}/drift")
    public DriftService.DriftReport versionDrift(@PathVariable UUID modelVersionId) {
        return drift.report(users.require(), modelVersionId);
    }
}
