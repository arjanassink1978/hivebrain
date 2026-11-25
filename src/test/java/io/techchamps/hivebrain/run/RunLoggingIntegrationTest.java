package io.techchamps.hivebrain.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunDetail;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Gate fase 1: een run wordt volledig gelogd. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class RunLoggingIntegrationTest {

    @Autowired
    DatabaseReset reset;
    @Autowired
    ProjectService projects;
    @Autowired
    RunService runs;
    @Autowired
    ObjectMapper mapper;
    @Value("${hivebrain.user}")
    String configuredUser;

    Project project;

    @BeforeEach
    void setUp() {
        reset.run();
        project = projects.create("project", List.of(new Project.RepositoryRef("api", "git@github.com:acme/api.git")));
    }

    @Test
    void projectStartsWithDefaultThresholds() {
        assertThat(project.thresholds()).isEqualTo(new Project.Thresholds(80, 80, 3));
        assertThat(project.repositories()).containsExactly(new Project.RepositoryRef("api", "git@github.com:acme/api.git"));
    }

    @Test
    void logsTheCompleteRunInOrderWithTotals() {
        Run run = runs.start(project.id(), "Nieuwe endpoint", "GET /orders");

        Step code = runs.startStep(run.id(), "CODE", "developer");
        runs.addEvent(run.id(), code.id(), "llm.call", mapper.createObjectNode().put("model", "claude"),
                1200, 300, new BigDecimal("0.012000"));
        runs.addEvent(run.id(), code.id(), "tool.call", mapper.createObjectNode().put("tool", "build"),
                0, 0, null);
        runs.updateStep(code.id(), StepStatus.WAITING_FOR_APPROVAL,
                mapper.createObjectNode().put("build", "ok"), null, null);
        runs.updateStep(code.id(), StepStatus.APPROVED, null,
                mapper.createObjectNode().put("by", "arjan").put("approved", true), null);
        runs.addEvent(run.id(), null, "llm.call", null, 800, 200, new BigDecimal("0.008000"));
        runs.finish(run.id(), RunStatus.COMPLETED);

        RunDetail detail = runs.detail(run.id());

        assertThat(detail.run().status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(detail.run().finishedAt()).isNotNull();
        assertThat(detail.run().currentPhase()).isEqualTo("CODE");
        assertThat(detail.events()).extracting(e -> e.type()).containsExactly(
                "run.started", "step.started", "llm.call", "tool.call",
                "step.waiting_for_approval", "step.approved", "llm.call", "run.finished");
        assertThat(detail.events()).extracting(e -> e.id()).isSorted();
        assertThat(detail.totals().events()).isEqualTo(8);
        assertThat(detail.totals().inputTokens()).isEqualTo(2000);
        assertThat(detail.totals().outputTokens()).isEqualTo(500);
        assertThat(detail.totals().costUsd()).isEqualByComparingTo("0.020000");

        Step stored = detail.steps().getFirst();
        assertThat(stored.status()).isEqualTo(StepStatus.APPROVED);
        assertThat(stored.finishedAt()).isNotNull();
        assertThat(stored.gateOutcome().get("build").asText()).isEqualTo("ok");
        assertThat(stored.approval().get("by").asText()).isEqualTo("arjan");
    }

    @Test
    void recordsWhoStartedTheRun() {
        Run run = runs.start(project.id(), "Titel", null);

        assertThat(run.createdBy()).isEqualTo(configuredUser).isNotBlank();
        assertThat(runs.getRun(run.id()).createdBy()).isEqualTo(configuredUser);
    }

    @Test
    void numbersAttemptsPerPhase() {
        Run run = runs.start(project.id(), "Titel", null);

        Step first = runs.startStep(run.id(), "UNIT", "unit-test-agent");
        runs.updateStep(first.id(), StepStatus.REJECTED, null, mapper.createObjectNode().put("comment", "meer randgevallen"), null);
        Step second = runs.startStep(run.id(), "UNIT", "unit-test-agent");
        runs.updateStep(second.id(), StepStatus.APPROVED, null, null, null);
        Step other = runs.startStep(run.id(), "COMPONENT", "component-test-agent");

        assertThat(first.attempt()).isEqualTo(1);
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(other.attempt()).isEqualTo(1);
    }

    @Test
    void refusesWorkOnAFinishedRun() {
        Run run = runs.start(project.id(), "Titel", null);
        runs.finish(run.id(), RunStatus.ABORTED);

        assertThatThrownBy(() -> runs.startStep(run.id(), "CODE", "developer"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> runs.finish(run.id(), RunStatus.COMPLETED))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesToCloseARunWithoutFinalStatus() {
        Run run = runs.start(project.id(), "Titel", null);

        assertThatThrownBy(() -> runs.finish(run.id(), RunStatus.RUNNING))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesEventForStepOfAnotherRun() {
        Run run = runs.start(project.id(), "Een", null);
        Run other = runs.start(project.id(), "Twee", null);
        Step step = runs.startStep(other.id(), "CODE", "developer");

        assertThatThrownBy(() -> runs.addEvent(run.id(), step.id(), "llm.call", null, 0, 0, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
