-- Durable log of the events the app pushes to signed-in clinicians.
--
-- Why a table and not just an in-process bus: a browser that loses its connection has to be
-- able to ask "what did I miss?" and get an answer, and several API instances each hold a
-- different set of open connections. Writing the event in the same transaction as the change
-- that caused it means an event is never published for work that was rolled back, and never
-- lost for work that was committed.
--
-- `event_number` is per organisation and contiguous, which is what lets a client notice a gap
-- (it received 21 then 23) rather than silently missing a critical finding. Contiguity is
-- bought with a row lock per organisation on the counter below; at a hospital department's
-- event rate that is cheaper than the alternatives and much easier to reason about.

CREATE TABLE notification_counters (
    org_id            uuid PRIMARY KEY REFERENCES organizations(id),
    last_event_number bigint NOT NULL DEFAULT 0
);

CREATE TABLE notification_events (
    org_id       uuid   NOT NULL REFERENCES organizations(id),
    event_number bigint NOT NULL,
    topic        text   NOT NULL CHECK (topic ~ '^[a-z0-9-]{1,64}$'),
    focus_type   text   NOT NULL CHECK (focus_type ~ '^[A-Za-z]{1,32}$'),
    focus_id     uuid   NOT NULL,
    -- Routing and display only. Never patient identifiers: a notification says "a case in
    -- radiology became critical", and the client fetches the case through the audited API.
    context      jsonb  NOT NULL DEFAULT '{}'::jsonb,
    occurred_at  timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (org_id, event_number)
);

-- The only query shape: "everything for this organisation after event N, oldest first".
CREATE INDEX notification_events_replay ON notification_events (org_id, event_number);

-- Events are swept out on a schedule; a client offline longer than the retention window is
-- told to reload rather than given a partial history.
CREATE INDEX notification_events_age ON notification_events (occurred_at);

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['notification_counters', 'notification_events'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I
                 USING (org_id = NULLIF(current_setting(''app.current_org_id'', true), '''')::uuid)
                 WITH CHECK (org_id = NULLIF(current_setting(''app.current_org_id'', true), '''')::uuid)',
            t);
    END LOOP;
END $$;
