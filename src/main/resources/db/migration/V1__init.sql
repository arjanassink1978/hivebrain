-- Hivebrain fase 1: teams, projecten, run-log en kennisbank.
-- Vectorkolom is 384 dimensies (all-MiniLM-L6-v2 formaat). Wijzigt het model van
-- dimensie, dan hoort daar een nieuwe migratie en een nieuw embedding_model bij.

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE teams (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name        TEXT        NOT NULL UNIQUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE projects (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    team_id       UUID        NOT NULL REFERENCES teams (id),
    name          TEXT        NOT NULL,
    -- Gekoppelde repositories (een of meer), bijv. [{"name":"api","path":"/repos/api"}]
    repositories  JSONB       NOT NULL DEFAULT '[]'::jsonb,
    -- Standaarddrempels volgens het functioneel ontwerp
    thresholds    JSONB       NOT NULL DEFAULT '{"mutationScore":80,"lineCoverage":80,"maxAttempts":3}'::jsonb,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (team_id, name)
);

CREATE TABLE workflow_runs (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    team_id        UUID        NOT NULL REFERENCES teams (id),
    project_id     UUID        NOT NULL REFERENCES projects (id),
    title          TEXT        NOT NULL,
    description    TEXT,
    status         TEXT        NOT NULL DEFAULT 'RUNNING',
    current_phase  TEXT,
    started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ
);
CREATE INDEX idx_runs_project ON workflow_runs (project_id, started_at DESC);

CREATE TABLE workflow_steps (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id        UUID        NOT NULL REFERENCES workflow_runs (id) ON DELETE CASCADE,
    phase         TEXT        NOT NULL,
    agent         TEXT        NOT NULL,
    attempt       INT         NOT NULL DEFAULT 1,
    status        TEXT        NOT NULL DEFAULT 'RUNNING',
    gate_outcome  JSONB,
    -- {"by": "...", "at": "...", "approved": true, "comment": "..."}
    approval      JSONB,
    started_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at   TIMESTAMPTZ
);
CREATE INDEX idx_steps_run ON workflow_steps (run_id, started_at);

-- Append-only log van alles wat er in een run gebeurt.
CREATE TABLE run_events (
    id             BIGSERIAL PRIMARY KEY,
    run_id         UUID        NOT NULL REFERENCES workflow_runs (id) ON DELETE CASCADE,
    step_id        UUID        REFERENCES workflow_steps (id) ON DELETE CASCADE,
    occurred_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    type           TEXT        NOT NULL,
    payload        JSONB       NOT NULL DEFAULT '{}'::jsonb,
    input_tokens   INT         NOT NULL DEFAULT 0,
    output_tokens  INT         NOT NULL DEFAULT 0,
    cost_usd       NUMERIC(12, 6) NOT NULL DEFAULT 0
);
CREATE INDEX idx_events_run ON run_events (run_id, id);

CREATE TABLE knowledge_items (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    team_id          UUID        NOT NULL REFERENCES teams (id),
    project_id       UUID        REFERENCES projects (id),
    scope            TEXT        NOT NULL CHECK (scope IN ('project', 'team', 'organization')),
    phase            TEXT,
    type             TEXT        NOT NULL,
    title            TEXT        NOT NULL,
    content          TEXT        NOT NULL,
    embedding        VECTOR(384) NOT NULL,
    embedding_model  TEXT        NOT NULL,
    confidence       REAL        NOT NULL DEFAULT 0.3,
    usage_count      INT         NOT NULL DEFAULT 0,
    success_count    INT         NOT NULL DEFAULT 0,
    source_run_id    UUID        REFERENCES workflow_runs (id) ON DELETE SET NULL,
    status           TEXT        NOT NULL DEFAULT 'candidate',
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    search_tsv       TSVECTOR GENERATED ALWAYS AS (
                         to_tsvector('simple', coalesce(title, '') || ' ' || coalesce(content, ''))
                     ) STORED,
    CHECK (scope <> 'project' OR project_id IS NOT NULL)
);
CREATE INDEX idx_knowledge_team_project ON knowledge_items (team_id, project_id);
CREATE INDEX idx_knowledge_filter ON knowledge_items (team_id, phase, type);
CREATE INDEX idx_knowledge_fts ON knowledge_items USING GIN (search_tsv);
CREATE INDEX idx_knowledge_embedding ON knowledge_items USING hnsw (embedding vector_cosine_ops);

-- Terugkoppeling: welk kennisitem werd gebruikt in welke run en hielp het.
CREATE TABLE knowledge_usage (
    id          BIGSERIAL PRIMARY KEY,
    item_id     UUID        NOT NULL REFERENCES knowledge_items (id) ON DELETE CASCADE,
    run_id      UUID        REFERENCES workflow_runs (id) ON DELETE SET NULL,
    step_id     UUID        REFERENCES workflow_steps (id) ON DELETE SET NULL,
    helpful     BOOLEAN     NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_usage_item ON knowledge_usage (item_id);
