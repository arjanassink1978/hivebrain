-- Een run kan door meerdere teamleden achter elkaar worden uitgevoerd, elk op de eigen machine.

-- Repositories worden centraal vastgelegd met hun remote-URL. Het lokale pad verschilt per machine en staat in de
-- configuratie van elke installatie, niet in het gedeelde brein.
UPDATE projects
SET repositories = coalesce((
    SELECT jsonb_agg(jsonb_build_object('name', repo ->> 'name', 'remoteUrl', repo ->> 'remoteUrl'))
    FROM jsonb_array_elements(repositories) AS repo
), '[]'::jsonb);

-- De branch waarop de run in de repositories werkt, zodat een volgend teamlid de code kan ophalen.
ALTER TABLE workflow_runs ADD COLUMN branch TEXT;

-- Wie een stap uitvoerde, en op welke commit per repository de stap eindigde.
ALTER TABLE workflow_steps ADD COLUMN performed_by TEXT NOT NULL DEFAULT 'onbekend';
ALTER TABLE workflow_steps ADD COLUMN commits JSONB NOT NULL DEFAULT '{}'::jsonb;

-- Per run maximaal een open stap: wie een fase start, heeft hem. Een nieuwe fase kan pas starten als de vorige is
-- afgerond (goedgekeurd, afgekeurd of mislukt). Dit werkt als slot als twee teamleden tegelijk beginnen.
CREATE UNIQUE INDEX uq_one_open_step_per_run ON workflow_steps (run_id)
    WHERE status IN ('RUNNING', 'WAITING_FOR_APPROVAL');
