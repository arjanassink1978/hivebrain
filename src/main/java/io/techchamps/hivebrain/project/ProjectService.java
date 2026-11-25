package io.techchamps.hivebrain.project;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.common.Rows;
import io.techchamps.hivebrain.team.TeamService;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class ProjectService {

    private static final String COLUMNS = "id, team_id, name, repositories, thresholds, created_at";

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final TeamService teams;

    public ProjectService(JdbcClient jdbc, ObjectMapper mapper, TeamService teams) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.teams = teams;
    }

    public Project create(UUID teamId, String name, List<Project.RepositoryRef> repositories) {
        teams.get(teamId);
        List<Project.RepositoryRef> repos = repositories == null ? List.of() : repositories;
        return jdbc.sql("INSERT INTO projects (team_id, name, repositories) VALUES (:team, :name, :repos::jsonb) RETURNING " + COLUMNS)
                .param("team", teamId)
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

    public List<Project> listForTeam(UUID teamId) {
        teams.get(teamId);
        return jdbc.sql("SELECT " + COLUMNS + " FROM projects WHERE team_id = :team ORDER BY name")
                .param("team", teamId)
                .query(rowMapper())
                .list();
    }

    private RowMapper<Project> rowMapper() {
        return (rs, i) -> {
            JsonNode repos = Rows.json(mapper, rs, "repositories");
            JsonNode thresholds = Rows.json(mapper, rs, "thresholds");
            return new Project(
                    Rows.uuid(rs, "id"),
                    Rows.uuid(rs, "team_id"),
                    rs.getString("name"),
                    mapper.convertValue(repos, new TypeReference<List<Project.RepositoryRef>>() {
                    }),
                    mapper.convertValue(thresholds, Project.Thresholds.class),
                    Rows.instant(rs, "created_at"));
        };
    }
}
