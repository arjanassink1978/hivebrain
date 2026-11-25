-- Een run kan fasen tegelijk uitvoeren. Hivebrain stelt een uitvoeringsplan voor dat een teamlid bevestigt.
ALTER TABLE workflow_runs ADD COLUMN plan JSONB;

-- Het slot "een open stap per run" wordt een slot per fase: dezelfde fase kan niet dubbel lopen, maar fasen die in het
-- plan tegelijk mogen draaien wel. Dat een volgende stap pas begint na de vorige bewaakt de engine.
DROP INDEX uq_one_open_step_per_run;
CREATE UNIQUE INDEX uq_one_open_step_per_phase ON workflow_steps (run_id, phase)
    WHERE status IN ('RUNNING', 'WAITING_FOR_APPROVAL');
