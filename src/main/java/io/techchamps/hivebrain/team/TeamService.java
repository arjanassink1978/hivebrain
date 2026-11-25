package io.techchamps.hivebrain.team;

import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.common.Rows;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class TeamService {

    private final JdbcClient jdbc;

    public TeamService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Team create(String name) {
        return jdbc.sql("INSERT INTO teams (name) VALUES (:name) RETURNING id, name, created_at")
                .param("name", name)
                .query((rs, i) -> new Team(Rows.uuid(rs, "id"), rs.getString("name"), Rows.instant(rs, "created_at")))
                .single();
    }

    public Team get(UUID id) {
        return jdbc.sql("SELECT id, name, created_at FROM teams WHERE id = :id")
                .param("id", id)
                .query((rs, i) -> new Team(Rows.uuid(rs, "id"), rs.getString("name"), Rows.instant(rs, "created_at")))
                .optional()
                .orElseThrow(() -> new NotFoundException("Team", id));
    }

    public List<Team> list() {
        return jdbc.sql("SELECT id, name, created_at FROM teams ORDER BY name")
                .query((rs, i) -> new Team(Rows.uuid(rs, "id"), rs.getString("name"), Rows.instant(rs, "created_at")))
                .list();
    }
}
