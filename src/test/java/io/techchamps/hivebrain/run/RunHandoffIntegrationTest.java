package io.techchamps.hivebrain.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.OpenWork;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Een run kan door meerdere teamleden achter elkaar worden uitgevoerd, elk op de eigen machine. Deze tests borgen
 * dat de overdracht via het gedeelde brein klopt.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class RunHandoffIntegrationTest {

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
        project = projects.create("project", null);
    }

    @Test
    void everyRunGetsABranchNameForTheNextTeamMember() {
        Run run = runs.start(project.id(), "Nieuwe orders-endpoint", null);

        assertThat(run.branch()).startsWith("hivebrain/" + run.id().toString().substring(0, 8) + "-")
                .endsWith("nieuwe-orders-endpoint");
        assertThat(runs.getRun(run.id()).branch()).isEqualTo(run.branch());
    }

    @Test
    void buildsReadableBranchNamesFromAnyTitle() {
        UUID id = UUID.fromString("12345678-aaaa-bbbb-cccc-1234567890ab");

        assertThat(RunService.branchName(id, "Café: betalen met iDEAL!")).isEqualTo("hivebrain/12345678-cafe-betalen-met-ideal");
        assertThat(RunService.branchName(id, "   ")).isEqualTo("hivebrain/12345678-run");
        assertThat(RunService.branchName(id, null)).isEqualTo("hivebrain/12345678-run");
        assertThat(RunService.branchName(id, "x".repeat(100))).hasSize("hivebrain/12345678-".length() + 40);
    }

    @Test
    void aStepRecordsWhoPerformedItAndWhichCommitsItEndedOn() {
        Run run = runs.start(project.id(), "Titel", null);
        Step step = runs.startStep(run.id(), "CODE", "developer");

        runs.updateStep(step.id(), StepStatus.RUNNING, null, null, mapper.createObjectNode().put("api", "abc123"));
        Step updated = runs.updateStep(step.id(), StepStatus.WAITING_FOR_APPROVAL, null, null,
                mapper.createObjectNode().put("web", "def456"));

        assertThat(step.performedBy()).isEqualTo(configuredUser);
        // Opeenvolgende updates vullen elkaar aan in plaats van elkaar te vervangen.
        assertThat(updated.commits().get("api").asText()).isEqualTo("abc123");
        assertThat(updated.commits().get("web").asText()).isEqualTo("def456");
    }

    @Test
    void fillsInWhoApprovedAndWhenWhenTheCallerLeavesItOut() {
        Run run = runs.start(project.id(), "Titel", null);
        Step step = runs.startStep(run.id(), "CODE", "developer");

        Step approved = runs.updateStep(step.id(), StepStatus.APPROVED, null,
                mapper.createObjectNode().put("approved", true).put("comment", "ziet er goed uit"), null);

        assertThat(approved.approval().get("by").asText()).isEqualTo(configuredUser);
        assertThat(approved.approval().get("at").asText()).isNotBlank();
        assertThat(approved.approval().get("comment").asText()).isEqualTo("ziet er goed uit");
    }

    @Test
    void aRunHasAtMostOneOpenStepAndTheNextPhaseWaitsForTheCurrentOne() {
        Run run = runs.start(project.id(), "Titel", null);
        Step code = runs.startStep(run.id(), "CODE", "developer");

        assertThatThrownBy(() -> runs.startStep(run.id(), "UNIT", "unit-test-agent"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("open stap").hasMessageContaining("CODE");

        // Ook een stap die wacht op goedkeuring houdt de run open.
        runs.updateStep(code.id(), StepStatus.WAITING_FOR_APPROVAL, null, null, null);
        assertThatThrownBy(() -> runs.startStep(run.id(), "UNIT", "unit-test-agent"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("WAITING_FOR_APPROVAL");

        runs.updateStep(code.id(), StepStatus.APPROVED, null, null, null);
        assertThat(runs.startStep(run.id(), "UNIT", "unit-test-agent").phase()).isEqualTo("UNIT");
    }

    @Test
    void whenSeveralTeamMembersStartAPhaseAtTheSameTimeExactlyOneWins() throws Exception {
        Run run = runs.start(project.id(), "Titel", null);
        int contenders = 6;
        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> attempts = new ArrayList<>();
            for (int i = 0; i < contenders; i++) {
                String agent = "developer-" + i;
                attempts.add(pool.submit(() -> {
                    go.await();
                    try {
                        return runs.startStep(run.id(), "CODE", agent);
                    } catch (IllegalStateException e) {
                        return e;
                    }
                }));
            }
            go.countDown();

            int winners = 0;
            int refused = 0;
            for (Future<Object> attempt : attempts) {
                Object result = attempt.get();
                if (result instanceof Step) {
                    winners++;
                } else {
                    refused++;
                }
            }

            assertThat(winners).isEqualTo(1);
            assertThat(refused).isEqualTo(contenders - 1);
            assertThat(runs.detail(run.id()).steps()).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aFinishedStepCannotBeChangedAnymore() {
        Run run = runs.start(project.id(), "Titel", null);
        Step step = runs.startStep(run.id(), "CODE", "developer");
        runs.updateStep(step.id(), StepStatus.APPROVED, null, null, null);

        assertThatThrownBy(() -> runs.updateStep(step.id(), StepStatus.REJECTED, null, null, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("afgerond");
    }

    @Test
    void aRunCannotBeCompletedWhileAStepIsStillOpen() {
        Run run = runs.start(project.id(), "Titel", null);
        Step step = runs.startStep(run.id(), "CODE", "developer");

        assertThatThrownBy(() -> runs.finish(run.id(), RunStatus.COMPLETED))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("open stap");

        runs.updateStep(step.id(), StepStatus.APPROVED, null, null, null);
        assertThat(runs.finish(run.id(), RunStatus.COMPLETED).status()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void openWorkShowsRunningRunsWithTheirOpenStep() {
        Run waiting = runs.start(project.id(), "Wacht op goedkeuring", null);
        Step step = runs.startStep(waiting.id(), "CODE", "developer");
        runs.updateStep(step.id(), StepStatus.WAITING_FOR_APPROVAL, null, null, null);
        Run ready = runs.start(project.id(), "Klaar voor volgende fase", null);
        Run done = runs.start(project.id(), "Afgerond", null);
        runs.finish(done.id(), RunStatus.COMPLETED);

        List<OpenWork> work = runs.openWork(50);

        assertThat(work).extracting(w -> w.run().id()).containsExactlyInAnyOrder(waiting.id(), ready.id());
        OpenWork waitingWork = work.stream().filter(w -> w.run().id().equals(waiting.id())).findFirst().orElseThrow();
        assertThat(waitingWork.openStep().status()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
        assertThat(waitingWork.openStep().phase()).isEqualTo("CODE");
        OpenWork readyWork = work.stream().filter(w -> w.run().id().equals(ready.id())).findFirst().orElseThrow();
        assertThat(readyWork.openStep()).isNull();
    }

    @Test
    void listsRunsAcrossProjectsFilteredByWhoStartedThem() {
        Project other = projects.create("ander", null);
        runs.start(project.id(), "Een", null);
        runs.start(other.id(), "Twee", null);

        assertThat(runs.list(null, null, null, 20)).hasSize(2);
        assertThat(runs.list(null, null, configuredUser, 20)).hasSize(2);
        assertThat(runs.list(null, null, "iemand-anders", 20)).isEmpty();
        assertThat(runs.list(other.id(), null, null, 20)).hasSize(1);
    }
}
