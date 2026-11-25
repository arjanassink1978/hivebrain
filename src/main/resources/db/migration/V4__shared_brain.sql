-- Hivebrain draait lokaal bij elk teamlid; deze database is het gedeelde, centrale brein.

-- Wie een run startte. Er zijn geen gebruikers; dit is de naam die de lokale installatie meegeeft.
ALTER TABLE workflow_runs ADD COLUMN created_by TEXT NOT NULL DEFAULT 'onbekend';

-- Instellingen van het brein als geheel. Elke installatie controleert bij het opstarten of ze er mee overeenkomt,
-- bijvoorbeeld het embedding-model: vectoren van verschillende modellen zijn niet vergelijkbaar.
CREATE TABLE brain_settings (
    key         TEXT PRIMARY KEY,
    value       TEXT        NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
