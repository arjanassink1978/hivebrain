package io.techchamps.hivebrain.run;

import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Artifact;
import io.techchamps.hivebrain.run.RunModels.ArtifactSummary;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunDetail;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.team.Team;
import io.techchamps.hivebrain.team.TeamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfig.class)
class ArtifactIntegrationTest {

    @Autowired
    TeamService teams;
    @Autowired
    ProjectService projects;
    @Autowired
    RunService runs;
    @Autowired
    ArtifactService artifacts;

    Run run;

    @BeforeEach
    void setUp() {
        Team team = teams.create("team-" + UUID.randomUUID());
        Project project = projects.create(team.id(), "project", null);
        run = runs.start(project.id(), "Titel", null);
    }

    @Test
    void storesAnArtifactAndLogsAnEventInTheRun() {
        Step step = runs.startStep(run.id(), "CODE", "developer");

        Artifact artifact = artifacts.add(run.id(), step.id(), "CODE", "diff", "feature.diff",
                "text/x-diff", "--- a\n+++ b\n+nieuwe regel");

        assertThat(artifact.version()).isEqualTo(1);
        assertThat(artifacts.get(artifact.id()).content()).contains("nieuwe regel");
        RunDetail detail = runs.detail(run.id());
        assertThat(detail.events()).extracting(e -> e.type()).contains("artifact.created");
        var event = detail.events().stream().filter(e -> e.type().equals("artifact.created")).findFirst().orElseThrow();
        assertThat(event.stepId()).isEqualTo(step.id());
        assertThat(event.payload().get("name").asText()).isEqualTo("feature.diff");
        assertThat(event.payload().get("version").asInt()).isEqualTo(1);
    }

    @Test
    void numbersVersionsPerNameWithinARun() {
        Artifact first = artifacts.add(run.id(), null, "DESIGN", "design", "ontwerp", null, "versie een");
        Artifact second = artifacts.add(run.id(), null, "DESIGN", "design", "ontwerp", null, "versie twee");
        Artifact other = artifacts.add(run.id(), null, "UNIT", "test-report", "rapport", null, "ok");

        assertThat(first.version()).isEqualTo(1);
        assertThat(second.version()).isEqualTo(2);
        assertThat(other.version()).isEqualTo(1);
        assertThat(first.contentType()).isEqualTo("text/plain");
    }

    @Test
    void listsSummariesWithoutContentAndCanFilterByName() {
        artifacts.add(run.id(), null, "DESIGN", "design", "ontwerp", null, "1234567890");
        artifacts.add(run.id(), null, "UNIT", "test-report", "rapport", null, "ok");

        assertThat(artifacts.list(run.id(), null)).hasSize(2);
        assertThat(artifacts.list(run.id(), "ontwerp")).singleElement().satisfies(summary -> {
            assertThat(summary.name()).isEqualTo("ontwerp");
            assertThat(summary.sizeBytes()).isEqualTo(10);
        });
        assertThat(ArtifactSummary.class.getRecordComponents()).extracting(c -> c.getName()).doesNotContain("content");
    }

    @Test
    void refusesInvalidInput() {
        Run other = runs.start(run.projectId(), "Andere", null);
        Step foreignStep = runs.startStep(other.id(), "CODE", "developer");

        assertThatThrownBy(() -> artifacts.add(run.id(), null, null, "design", "x", null, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> artifacts.add(run.id(), null, null, "design", "x", null,
                "a".repeat(ArtifactService.MAX_CONTENT_CHARS + 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("te groot");
        assertThatThrownBy(() -> artifacts.add(run.id(), foreignStep.id(), null, "design", "x", null, "inhoud"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reportsMissingRunsAndArtifacts() {
        assertThatThrownBy(() -> artifacts.add(UUID.randomUUID(), null, null, "design", "x", null, "inhoud"))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> artifacts.get(UUID.randomUUID())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> artifacts.list(UUID.randomUUID(), null)).isInstanceOf(NotFoundException.class);
    }
}
