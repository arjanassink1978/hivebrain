package io.techchamps.hivebrain;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Leegt alle tabellen. Globale kennis is zichtbaar voor elk project, dus tests die kennis aanmaken mogen elkaar
 * niet beïnvloeden; elke test begint daarom met een lege database.
 */
public class DatabaseReset {

    private final JdbcClient jdbc;

    public DatabaseReset(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void run() {
        jdbc.sql("TRUNCATE knowledge_usage, knowledge_items, artifacts, run_events, workflow_steps, "
                + "workflow_runs, projects CASCADE").update();
    }
}
