package com.aegle.loop;

import com.aegle.security.ClinicianOnly;
import com.aegle.security.CurrentUserService;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

/**
 * Closing the loop on a critical finding.
 *
 * <p>There is no endpoint that marks a loop acknowledged on somebody's behalf, and none that
 * infers it from a report being opened. Acknowledgement is an act by the person doing it, which
 * is the only version of it worth recording.
 */
@RestController
@RequestMapping("/api/findings")
@ClinicianOnly
public class LoopController {

    private final LoopService loops;
    private final CurrentUserService users;

    public LoopController(LoopService loops, CurrentUserService users) {
        this.loops = loops;
        this.users = users;
    }

    public record FollowUpRequest(LocalDate dueBy, String note) {
    }

    public record StandDownRequest(String reason) {
    }

    /** What is outstanding, what shut recently, and how the department is doing. */
    @GetMapping("/loops")
    public LoopService.Board board(@RequestParam(defaultValue = "30") int days) {
        return loops.board(users.require(), Math.max(1, Math.min(days, 365)));
    }

    /** "I have this." The only way a loop is acknowledged. */
    @PostMapping("/loops/{id}/acknowledge")
    public LoopService.View acknowledge(@PathVariable UUID id) {
        return loops.acknowledge(users.require(), id);
    }

    /** What has to happen next, and by when. A date, because a sentiment cannot be chased. */
    @PostMapping("/loops/{id}/follow-up")
    public LoopService.View recommend(@PathVariable UUID id, @RequestBody FollowUpRequest request) {
        return loops.recommendFollowUp(users.require(), id, request.dueBy(), request.note());
    }

    /** The follow-up happened. The only thing that shuts a loop that asked for one. */
    @PostMapping("/loops/{id}/follow-up/done")
    public LoopService.View followUpDone(@PathVariable UUID id) {
        return loops.followUpDone(users.require(), id);
    }

    /** Ends a loop deliberately. Needs a reason, and is recorded as a decision, not a completion. */
    @PostMapping("/loops/{id}/stand-down")
    public LoopService.View standDown(@PathVariable UUID id, @RequestBody StandDownRequest request) {
        return loops.standDown(users.require(), id, request.reason());
    }
}
