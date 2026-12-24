-- Whether a critical finding actually reached a human being.
--
-- Aegle finds the urgent scan and puts it at the top of a worklist. Nothing until now recorded
-- what happened next, and the evidence is that what happens next is often nothing: up to a third
-- of radiology studies get no follow-up at all, and failure to communicate a finding -- rather
-- than failure to spot it -- drives a growing share of malpractice claims.
--
-- Writing the report into the record is not communication. Nothing here counts as closed until a
-- named person says, at a recorded time, that they have it.
CREATE TABLE finding_loops (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id            uuid NOT NULL REFERENCES organizations(id),
    prediction_id     uuid NOT NULL REFERENCES predictions(id) ON DELETE CASCADE,
    urgency           text NOT NULL CHECK (urgency IN ('CRITICAL', 'URGENT', 'ROUTINE')),
    -- Who it went to first. Kept even after escalation, so the record shows the whole path.
    sent_to_id        uuid REFERENCES users(id),
    sent_at           timestamptz NOT NULL DEFAULT now(),
    -- An act by a person, never inferred from the report being available or the worklist opened.
    acknowledged_by_id uuid REFERENCES users(id),
    acknowledged_at   timestamptz,
    -- A date, not a sentiment: "repeat CT in 3 months" closes far more often than "consider
    -- follow-up if clinically indicated", and only one of them can be chased.
    follow_up_due_by  date,
    follow_up_note    text,
    follow_up_done_at timestamptz,
    -- Deliberately ended, with a reason. Distinct from closed: somebody decided, rather than the
    -- loop completing.
    stood_down_at     timestamptz,
    stood_down_reason text,
    reminders_sent    integer     NOT NULL DEFAULT 0,
    last_reminder_at  timestamptz,
    escalated_at      timestamptz,
    created_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT finding_loops_once_per_prediction UNIQUE (prediction_id)
);

CREATE INDEX finding_loops_org ON finding_loops (org_id);

-- The chaser polls this: open loops, oldest first. Partial, because a shut loop is never chased
-- and the shut ones are the overwhelming majority once a department is working properly.
CREATE INDEX finding_loops_outstanding ON finding_loops (sent_at)
    WHERE acknowledged_at IS NULL AND stood_down_at IS NULL;

-- Every row belongs to one hospital, like everything else here.
ALTER TABLE finding_loops ENABLE ROW LEVEL SECURITY;
ALTER TABLE finding_loops FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON finding_loops
    USING (org_id = NULLIF(current_setting('app.current_org_id', true), '')::uuid)
    WITH CHECK (org_id = NULLIF(current_setting('app.current_org_id', true), '')::uuid);
