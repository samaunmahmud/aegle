package com.aegle.followup;

import com.aegle.security.ClinicianOnly;
import com.aegle.security.CurrentUserService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Whether the follow-ups somebody recommended have actually arrived.
 *
 * <p>Asks the imaging record rather than asking a person, because the person who would tick the box
 * is not in the room when the scan happens.
 */
@RestController
@RequestMapping("/api/findings/follow-ups")
@ClinicianOnly
public class FollowUpController {

    private final FollowUpService followUps;
    private final CurrentUserService users;

    public FollowUpController(FollowUpService followUps, CurrentUserService users) {
        this.followUps = followUps;
        this.users = users;
    }

    /** Every outstanding recommendation, the most overdue first. */
    @GetMapping
    public FollowUpService.Board board() {
        return followUps.board(users.require());
    }
}
