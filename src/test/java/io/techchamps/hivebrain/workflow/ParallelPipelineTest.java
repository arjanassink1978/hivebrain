package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.agent.AgentRequest;
import io.techchamps.hivebrain.agent.AgentResult;
import io.techchamps.hivebrain.git.GitRepo;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunService;
import io.techchamps.hivebrain.workflow.NextAction.Type;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Een run waarin Hivebrain zelf een parallel plan voorstelt: pas na bevestiging draaien code en API-tests tegelijk, elk in
 * een eigen worktree, en daarna unit- en componenttests. Maven, JaCoCo, PIT en git zijn echt; de agent is nep.
 */
@SpringBootTest
@Import({TestcontainersConfig.class, ParallelPipelineTest.Fakes.class})
class ParallelPipelineTest {

    static Path repoDir;

    /** De nep-agent beantwoordt ook de planner: beide parallelle combinaties zijn goed. */
    static class PlanningAgent extends FakeAgentRuntime {
        @Override
        public synchronized AgentResult run(AgentRequest request) {
            if (request.systemPrompt().contains("Je plant het werk")) {
                calls.add(request);
                return new AgentResult(true, "{\"parallelCodeAndApiTests\": true, \"parallelUnitAndComponentTests\": true, "
                        + "\"reason\": \"API staat vast en de feature heeft meerdere klassen\"}", "fake-planner", 10, 5, 0.001, null);
            }
            return super.run(request);
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeAgentRuntime fakeAgent() {
            return new PlanningAgent();
        }
    }

    @DynamicPropertySource
    static void repository(DynamicPropertyRegistry registry) throws IOException {
        repoDir = Files.createTempDirectory("hivebrain-parallel");
        registry.add("hivebrain.repositories.sample", () -> repoDir.toString());
    }

    @Autowired DatabaseReset reset;
    @Autowired ProjectService projects;
    @Autowired RunService runs;
    @Autowired PhaseExecutor executor;
    @Autowired WorkflowService workflow;
    @Autowired FakeAgentRuntime agent;

    Project project;

    @BeforeEach
    void setUp() throws IOException {
        reset.run();
        agent.calls.clear();
        agent.failNextUnitTests = false;
        resetRepository();
        project = projects.create("sample", List.of(new Project.RepositoryRef("sample", "git@example.com:acme/sample.git")));
    }

    @Test
    void hivebrainProposesAParallelPlanAndOnlyRunsItAfterConfirmation() {
        Run run = runs.start(project.id(), "Verzendkosten", "Gratis verzending vanaf 50 euro");

        // Ontwerp gaat zoals altijd; bij de goedkeuring stelt Hivebrain een plan voor.
        Step design = executor.startAndWait(run.id(), null);
        workflow.approve(design.id(), null);

        assertThat(workflow.next(run.id()).type()).isEqualTo(Type.AWAIT_PLAN);
        assertThat(workflow.next(run.id()).message()).contains("CODE | API_FLOW", "UNIT | COMPONENT", "meerdere klassen");
        assertThatThrownBy(() -> executor.startAllAndWait(run.id(), null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("niets uit te voeren");
        assertThat(runs.detail(run.id()).events()).extracting(e -> e.type()).contains("plan.proposed");

        workflow.confirmPlan(run.id(), true, "prima");
        assertThat(workflow.nextAll(run.id())).extracting(NextAction::phase).containsExactly(Phase.CODE, Phase.API_FLOW);

        // Code en API-tests tegelijk: allebei klaar, samengevoegd, en de worktrees zijn opgeruimd.
        List<Step> first = executor.startAllAndWait(run.id(), null);
        assertThat(first).extracting(Step::phase).containsExactly("CODE", "API_FLOW");
        assertThat(first).allSatisfy(s -> assertThat(s.status()).as("%s: %s", s.phase(), s.gateOutcome())
                .isEqualTo(StepStatus.WAITING_FOR_APPROVAL));
        assertThat(repoDir.resolve("src/main/java/demo/Shipping.java")).exists();
        assertThat(repoDir.resolve("src/test/java/demo/FlowSmokeTest.java")).exists();
        GitRepo git = new GitRepo(repoDir);
        assertThat(git.isClean()).isTrue();
        assertThat(git.currentBranch()).isEqualTo(run.branch());
        assertThat(git.branchExists(run.branch() + "-code")).isFalse();
        assertThat(git.git("worktree", "list").lines().count()).isEqualTo(1);

        // Eén besluit voor de groep; daarna unit- en componenttests tegelijk.
        first.forEach(s -> workflow.approve(s.id(), null));
        assertThat(workflow.nextAll(run.id())).extracting(NextAction::phase).containsExactly(Phase.UNIT, Phase.COMPONENT);
        List<Step> second = executor.startAllAndWait(run.id(), null);
        assertThat(second).allSatisfy(s -> assertThat(s.status()).as("%s: %s", s.phase(), s.gateOutcome())
                .isEqualTo(StepStatus.WAITING_FOR_APPROVAL));
        second.forEach(s -> workflow.approve(s.id(), null));

        // Mutation draait daarna op zichzelf, met alle tests erbij.
        Step mutation = executor.startAndWait(run.id(), null);
        assertThat(mutation.phase()).isEqualTo("MUTATION");
        assertThat(mutation.status()).as("%s", mutation.gateOutcome()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
        workflow.approve(mutation.id(), null);

        assertThat(runs.getRun(run.id()).status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(runs.detail(run.id()).steps()).hasSize(6).allSatisfy(s -> assertThat(s.status()).isEqualTo(StepStatus.APPROVED));
    }

    @Test
    void choosingSequentialRunsThePhasesOneByOne() {
        Run run = runs.start(project.id(), "Verzendkosten", null);
        workflow.approve(executor.startAndWait(run.id(), null).id(), null);

        workflow.confirmPlan(run.id(), false, null);

        assertThat(workflow.nextAll(run.id())).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo(Type.START);
            assertThat(a.phase()).isEqualTo(Phase.CODE);
        });
        assertThatThrownBy(() -> workflow.confirmPlan(run.id(), true, null)).hasMessageContaining("geen voorstel");
    }

    private static void resetRepository() throws IOException {
        try (Stream<Path> files = Files.walk(repoDir)) {
            files.sorted(java.util.Comparator.reverseOrder()).filter(p -> !p.equals(repoDir)).forEach(p -> p.toFile().delete());
        }
        Path source = Path.of("src/test/resources/sample-project");
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : (Iterable<Path>) files.filter(p -> !p.toString().contains("/target"))::iterator) {
                Path target = repoDir.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(file, target);
                }
            }
        }
        Files.writeString(repoDir.resolve(".gitignore"), "target/\n");
        GitRepo git = new GitRepo(repoDir);
        git.git("init", "-q", "-b", "main");
        git.commitAll("start");
    }
}
