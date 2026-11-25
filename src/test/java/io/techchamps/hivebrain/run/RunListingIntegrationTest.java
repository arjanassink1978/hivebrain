package io.techchamps.hivebrain.run;

import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.team.Team;
import io.techchamps.hivebrain.team.TeamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfig.class)
class RunListingIntegrationTest {

    @Autowired
    TeamService teams;
    @Autowired
    ProjectService projects;
    @Autowired
    RunService runs;

    Project project;
    Project otherProject;

    @BeforeEach
    void setUp() {
        Team team = teams.create("team-" + UUID.randomUUID());
        project = projects.create(team.id(), "een", null);
        otherProject = projects.create(team.id(), "twee", null);
    }

    @Test
    void listsRunsOfAProjectNewestFirst() {
        Run first = runs.start(project.id(), "Eerste", null);
        Run second = runs.start(project.id(), "Tweede", null);
        runs.start(otherProject.id(), "Ander project", null);

        List<Run> listed = runs.listForProject(project.id(), null, 20);

        assertThat(listed).extracting(Run::id).containsExactly(second.id(), first.id());
    }

    @Test
    void filtersOnStatusAndRespectsTheLimit() {
        Run done = runs.start(project.id(), "Klaar", null);
        runs.finish(done.id(), RunStatus.COMPLETED);
        Run running = runs.start(project.id(), "Bezig", null);
        runs.start(project.id(), "Nog een", null);

        assertThat(runs.listForProject(project.id(), RunStatus.COMPLETED, 20)).extracting(Run::id).containsExactly(done.id());
        assertThat(runs.listForProject(project.id(), RunStatus.RUNNING, 20)).hasSize(2).extracting(Run::id).contains(running.id());
        assertThat(runs.listForProject(project.id(), null, 2)).hasSize(2);
    }

    @Test
    void reportsAnUnknownProject() {
        assertThatThrownBy(() -> runs.listForProject(UUID.randomUUID(), null, 20)).isInstanceOf(NotFoundException.class);
    }
}
