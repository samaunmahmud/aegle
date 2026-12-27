-- Reading a random share of studies before the AI's answer is shown.
--
-- Every figure Aegle has about a live model comes from clinicians who had already seen what it
-- said. That is not a measurement of the model; it is a measurement of the model and its influence
-- together, and nothing in the data can separate them afterwards. Holding the answer back on
-- studies chosen by a coin toss can.

-- The share of eligible studies each hospital has read blind, per model. No row means none.
CREATE TABLE blind_read_settings (
    org_id     uuid NOT NULL REFERENCES organizations(id),
    model_id   uuid NOT NULL REFERENCES ai_models(id),
    share      numeric(4, 3) NOT NULL CHECK (share BETWEEN 0 AND 1),
    changed_by uuid REFERENCES users(id),
    changed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (org_id, model_id)
);

-- One row per randomised study, in both groups. The ordinary ones are recorded too: a comparison
-- needs to know who else was in the draw, not only who was picked.
CREATE TABLE blind_reads (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    org_id           uuid NOT NULL REFERENCES organizations(id),
    study_id         uuid NOT NULL UNIQUE REFERENCES studies(id) ON DELETE CASCADE,
    prediction_id    uuid NOT NULL REFERENCES predictions(id) ON DELETE CASCADE,
    model_version_id uuid NOT NULL REFERENCES model_versions(id),
    arm              text NOT NULL CHECK (arm IN ('BLIND', 'SHOWN')),
    -- The share in force at the draw. Only studies drawn at the same share are pooled: mixing
    -- shares would compare a quiet month's readings with a busy one's.
    share            numeric(4, 3) NOT NULL,
    assigned_at      timestamptz NOT NULL DEFAULT now(),
    label            text,
    reader_id        uuid REFERENCES users(id),
    released_at      timestamptz,
    -- Set when a clinician opened the answer without reading first. Always allowed, never silent.
    opened_early_reason text,
    CONSTRAINT blind_reads_release CHECK (
        CASE WHEN arm = 'SHOWN' OR released_at IS NULL
             THEN label IS NULL AND reader_id IS NULL AND released_at IS NULL AND opened_early_reason IS NULL
             ELSE reader_id IS NOT NULL AND (label IS NULL) <> (opened_early_reason IS NULL)
        END)
);
CREATE INDEX blind_reads_version ON blind_reads (org_id, model_version_id, assigned_at DESC);

-- A blind reading is only worth having if it cannot be changed once the answer has been seen, and
-- a draw is only a draw if nobody can redo it. Enforced here so no future endpoint can forget.
CREATE FUNCTION blind_reads_sealed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.released_at IS NOT NULL THEN
        RAISE EXCEPTION 'a blind reading cannot be changed once the answer has been shown';
    END IF;
    IF (NEW.id, NEW.org_id, NEW.study_id, NEW.prediction_id, NEW.model_version_id, NEW.arm, NEW.share, NEW.assigned_at)
       IS DISTINCT FROM
       (OLD.id, OLD.org_id, OLD.study_id, OLD.prediction_id, OLD.model_version_id, OLD.arm, OLD.share, OLD.assigned_at) THEN
        RAISE EXCEPTION 'the draw cannot be changed';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER blind_reads_sealed BEFORE UPDATE ON blind_reads
    FOR EACH ROW EXECUTE FUNCTION blind_reads_sealed();

-- One definition of "the answer is being held back", used by every query that could show it.
CREATE FUNCTION aegle_answer_withheld(study uuid) RETURNS boolean
LANGUAGE sql STABLE AS $$
    SELECT EXISTS (SELECT 1 FROM blind_reads b
                   WHERE b.study_id = study AND b.arm = 'BLIND' AND b.released_at IS NULL)
$$;

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['blind_read_settings', 'blind_reads'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I
                 USING (org_id = NULLIF(current_setting(''app.current_org_id'', true), '''')::uuid)
                 WITH CHECK (org_id = NULLIF(current_setting(''app.current_org_id'', true), '''')::uuid)',
            t);
    END LOOP;
END $$;

-- Dropping an inconvenient reading would bias the comparison as surely as editing one.
REVOKE DELETE, TRUNCATE ON blind_reads FROM aegle_app;
