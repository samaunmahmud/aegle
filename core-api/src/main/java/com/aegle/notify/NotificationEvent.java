package com.aegle.notify;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One thing that happened and that a signed-in clinician may need to know about now.
 *
 * Carries no patient identifier by design: it names the kind of thing, the organisation, and
 * the id of the record. The client then fetches that record through the ordinary API, where
 * the read is access-controlled and written to the audit log exactly as it would be if the
 * clinician had clicked refresh.
 */
public record NotificationEvent(
        UUID orgId,
        long eventNumber,
        String topic,
        String focusType,
        UUID focusId,
        JsonNode context,
        OffsetDateTime occurredAt) {

    /** A study has been read by a model and has joined (or moved up) the worklist. */
    public static final String TOPIC_STUDY_TRIAGED = "study-triaged";

    /** A model could not read a study; it needs a human to look at why. */
    public static final String TOPIC_STUDY_FAILED = "study-failed";

    /** A clinician signed a finding, so the case has left the unread pile. */
    public static final String TOPIC_STUDY_REVIEWED = "study-reviewed";

    /** A colleague asked something, or answered. */
    public static final String TOPIC_CONSULT_MESSAGE = "consult-message";
}
