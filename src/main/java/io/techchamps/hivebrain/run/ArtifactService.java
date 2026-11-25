package io.techchamps.hivebrain.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.common.Rows;
import io.techchamps.hivebrain.run.RunModels.Artifact;
import io.techchamps.hivebrain.run.RunModels.ArtifactSummary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Service
public class ArtifactService {

    /** Maximale grootte van de inhoud in tekens; grotere resultaten horen in een bestandsopslag, niet in de database. */
    static final int MAX_CONTENT_CHARS = 1_000_000;

    private static final String COLUMNS =
            "id, run_id, step_id, phase, type, name, version, content_type, content, created_at";
    private static final String SUMMARY_COLUMNS = "id, run_id, step_id, phase, type, name, version, content_type, "
            + "octet_length(content) AS size_bytes, created_at";

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final RunService runs;

    public ArtifactService(JdbcClient jdbc, ObjectMapper mapper, RunService runs) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.runs = runs;
    }

    /** Bewaart een artefact als nieuwe versie onder zijn naam en logt een event in de run. */
    @Transactional
    public Artifact add(UUID runId, UUID stepId, String phase, String type, String name,
                        String contentType, String content) {
        runs.getRun(runId);
        if (stepId != null && !runs.getStep(stepId).runId().equals(runId)) {
            throw new IllegalArgumentException("Stap " + stepId + " hoort niet bij run " + runId);
        }
        if (content == null || content.isEmpty()) {
            throw new IllegalArgumentException("Inhoud van een artefact mag niet leeg zijn");
        }
        if (content.length() > MAX_CONTENT_CHARS) {
            throw new IllegalArgumentException("Inhoud is te groot: maximaal " + MAX_CONTENT_CHARS + " tekens");
        }
        Artifact artifact = jdbc.sql("INSERT INTO artifacts (run_id, step_id, phase, type, name, version, content_type, content) "
                        + "VALUES (:run, :step, :phase, :type, :name, "
                        + "(SELECT coalesce(max(version), 0) + 1 FROM artifacts WHERE run_id = :run AND name = :name), "
                        + ":contentType, :content) RETURNING " + COLUMNS)
                .param("run", runId)
                .param("step", stepId)
                .param("phase", phase)
                .param("type", type)
                .param("name", name)
                .param("contentType", contentType == null || contentType.isBlank() ? "text/plain" : contentType)
                .param("content", content)
                .query((rs, i) -> map(rs))
                .single();

        ObjectNode payload = mapper.createObjectNode()
                .put("artifactId", artifact.id().toString())
                .put("type", type)
                .put("name", name)
                .put("version", artifact.version())
                .put("sizeBytes", content.getBytes(StandardCharsets.UTF_8).length);
        runs.addEvent(runId, stepId, "artifact.created", payload, 0, 0, BigDecimal.ZERO);
        return artifact;
    }

    public Artifact get(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM artifacts WHERE id = :id")
                .param("id", id)
                .query((rs, i) -> map(rs))
                .optional()
                .orElseThrow(() -> new NotFoundException("Artefact", id));
    }

    /** Overzicht van de artefacten van een run, zonder inhoud. Optioneel gefilterd op naam. */
    public List<ArtifactSummary> list(UUID runId, String name) {
        runs.getRun(runId);
        return jdbc.sql("SELECT " + SUMMARY_COLUMNS + " FROM artifacts WHERE run_id = :run "
                        + "AND (CAST(:name AS text) IS NULL OR name = CAST(:name AS text)) ORDER BY created_at, id")
                .param("run", runId)
                .param("name", name)
                .query((rs, i) -> new ArtifactSummary(
                        Rows.uuid(rs, "id"), Rows.uuid(rs, "run_id"), Rows.uuid(rs, "step_id"),
                        rs.getString("phase"), rs.getString("type"), rs.getString("name"), rs.getInt("version"),
                        rs.getString("content_type"), rs.getLong("size_bytes"), Rows.instant(rs, "created_at")))
                .list();
    }

    private static Artifact map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Artifact(
                Rows.uuid(rs, "id"), Rows.uuid(rs, "run_id"), Rows.uuid(rs, "step_id"),
                rs.getString("phase"), rs.getString("type"), rs.getString("name"), rs.getInt("version"),
                rs.getString("content_type"), rs.getString("content"), Rows.instant(rs, "created_at"));
    }
}
