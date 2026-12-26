package com.aegle.blindread;

import com.aegle.security.ClinicianOnly;
import com.aegle.security.CurrentUserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Reading a study before the AI's answer is shown, and what those readings add up to. */
@RestController
public class BlindReadController {

    public record Reading(@NotBlank @Size(max = 64) String label) {}

    public record Reason(@NotBlank @Size(max = 500) String reason) {}

    public record ShareSetting(@NotNull BigDecimal share) {}

    private final BlindReadService blindReads;
    private final CurrentUserService users;

    public BlindReadController(BlindReadService blindReads, CurrentUserService users) {
        this.blindReads = blindReads;
        this.users = users;
    }

    @PostMapping("/api/studies/{id}/blind-read")
    @ClinicianOnly
    public BlindReadService.BlindView read(@PathVariable UUID id, @Valid @RequestBody Reading body) {
        return blindReads.read(users.require(), id, body.label());
    }

    @PostMapping("/api/studies/{id}/blind-read/open-early")
    @ClinicianOnly
    public BlindReadService.BlindView openEarly(@PathVariable UUID id, @Valid @RequestBody Reason body) {
        return blindReads.openEarly(users.require(), id, body.reason());
    }

    /** Open to everyone signed in, like the other figures on a model. Names no patient and no reader. */
    @GetMapping("/api/models/{modelId}/blind-reads")
    public BlindReadService.Results results(@PathVariable UUID modelId) {
        return blindReads.results(users.require(), modelId);
    }

    @PutMapping("/api/models/{modelId}/blind-reads")
    @PreAuthorize("hasRole('ADMIN')")
    public BlindReadService.Results setShare(@PathVariable UUID modelId, @Valid @RequestBody ShareSetting body) {
        var actor = users.require();
        blindReads.setShare(actor, modelId, body.share());
        return blindReads.results(actor, modelId);
    }
}
