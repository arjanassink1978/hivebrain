-- Artefacten van een run (ontwerp, diff, testrapport, mutatierapport, ...), versie per naam.
CREATE TABLE artifacts (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id        UUID        NOT NULL REFERENCES workflow_runs (id) ON DELETE CASCADE,
    step_id       UUID        REFERENCES workflow_steps (id) ON DELETE SET NULL,
    phase         TEXT,
    type          TEXT        NOT NULL,
    name          TEXT        NOT NULL,
    version       INT         NOT NULL,
    content_type  TEXT        NOT NULL DEFAULT 'text/plain',
    content       TEXT        NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (run_id, name, version)
);
CREATE INDEX idx_artifacts_run ON artifacts (run_id, created_at, id);

-- Levenscyclus van kennis: nieuwe kennis is een kandidaat, bewezen kennis is actief, de rest wordt gearchiveerd.
ALTER TABLE knowledge_items
    ADD CONSTRAINT knowledge_status_check CHECK (status IN ('candidate', 'active', 'archived'));
