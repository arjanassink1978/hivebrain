package io.techchamps.hivebrain.project;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.common.Rows;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class ProjectService {

    private static final String COLUMNS = "id, name, repositories, thresholds, created_at";

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public ProjectService(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public Project create(String name, List<Project.RepositoryRef> repositories) {
        List<Project.RepositoryRef> repos = repositories == null ? List.of() : repositories;
        return jdbc.sql("INSERT INTO projects (name, repositories) VALUES (:name, :repos::jsonb) RETURNING " + COLUMNS)
                .param("name", name)
                .param("repos", Rows.toJson(mapper, repos))
                .query(rowMapper())
                .single();
    }

    public Project get(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM projects WHERE id = :id")
                .param("id", id)
                .query(rowMapper())
                .optional()
                .orElseThrow(() -> new NotFoundException("Project", id));
    }

    public List<Project> list() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM projects ORDER BY name")
                .query(rowMapper())
                .list();
    }

    private RowMapper<Project> rowMapper() {
        return (rs, i) -> {
            JsonNode repos = Rows.json(mapper, rs, "repositories");
            JsonNode thresholds = Rows.json(mapper, rs, "thresholds");
            return new Project(
                    Rows.uuid(rs, "id"),
                    rs.getString("name"),
                    mapper.convertValue(repos, new TypeReference<List<Project.RepositoryRef>>() {
                    }),
                    mapper.convertValue(thresholds, Project.Thresholds.class),
                    Rows.instant(rs, "created_at"));
        };
    }
}
