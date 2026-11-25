-- Hivebrain werkt met één team over meerdere repositories. Het team-concept vervalt:
-- projecten zijn globaal uniek en kennis heeft nog maar twee bereiken, project en globaal.

-- Kennis: team- en organisatiebreed worden globaal.
ALTER TABLE knowledge_items DROP CONSTRAINT knowledge_items_scope_check;
UPDATE knowledge_items SET scope = 'global' WHERE scope IN ('team', 'organization');
ALTER TABLE knowledge_items ADD CONSTRAINT knowledge_items_scope_check CHECK (scope IN ('project', 'global'));
-- Globale kennis hoort bij geen enkel project.
UPDATE knowledge_items SET project_id = NULL WHERE scope = 'global';
ALTER TABLE knowledge_items ADD CONSTRAINT knowledge_global_without_project CHECK (scope <> 'global' OR project_id IS NULL);

-- Het weghalen van een kolom verwijdert ook de indexen waar ze in zitten; die maken we opnieuw aan.
ALTER TABLE knowledge_items DROP COLUMN team_id;
CREATE INDEX idx_knowledge_project ON knowledge_items (project_id);
CREATE INDEX idx_knowledge_filter ON knowledge_items (phase, type);

ALTER TABLE workflow_runs DROP COLUMN team_id;

ALTER TABLE projects DROP COLUMN team_id;
ALTER TABLE projects ADD CONSTRAINT projects_name_key UNIQUE (name);

DROP TABLE teams;
