package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Een frontend-repository (package.json, geen pom) gaat door ontwerp, code en tests met npm als controle, met een
 * nep-agent. De run is klaar na de testfase: een frontend heeft geen componenttests, API-flow of mutation testing.
 */
@SpringBootTest
@Import({TestcontainersConfig.class, FrontendPipelineEndToEndTest.Fakes.class})
class FrontendPipelineEndToEndTest {

    static Path repoDir;

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeAgentRuntime fakeAgent() {
            return new FakeAgentRuntime();
        }
    }

    @DynamicPropertySource
    static void repository(DynamicPropertyRegistry registry) throws IOException {
        repoDir = Files.createTempDirectory("hivebrain-web");
        registry.add("hivebrain.repositories.web", () -> repoDir.toString());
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
        assumeTrue(npmAvailable(), "npm is niet beschikbaar");
        reset.run();
        agent.calls.clear();
        try (var files = Files.walk(repoDir)) {
            files.sorted(java.util.Comparator.reverseOrder()).filter(p -> !p.equals(repoDir)).forEach(p -> p.toFile().delete());
        }
        Files.writeString(repoDir.resolve("package.json"), "{\"name\":\"web\",\"version\":\"1.0.0\",\"private\":true,"
                + "\"scripts\":{\"build\":\"node -e \\\"console.log('build ok')\\\"\","
                + "\"test\":\"node -e \\\"console.log('tests ok')\\\"\"}}");
        Files.writeString(repoDir.resolve(".gitignore"), "node_modules/\n");
        GitRepo git = new GitRepo(repoDir);
        git.git("init", "-q", "-b", "main");
        git.commitAll("start");
        project = projects.create("web", List.of(new Project.RepositoryRef("web", "git@example.com:acme/web.git")));
    }

    @Test
    void aFrontendRunGoesThroughDesignCodeAndTestsWithItsOwnSkillsAndGates() {
        Run run = runs.start(project.id(), "Uitlogknop", "Een knop die de gebruiker uitlogt");
        runs.setPlan(run.id(), Plan.forKind(RepositoryKind.detect(repoDir)).toJson(new com.fasterxml.jackson.databind.ObjectMapper()));

        for (Phase phase : RepositoryKind.FRONTEND.pipeline()) {
            assertThat(workflow.next(run.id())).extracting(NextAction::type, NextAction::phase)
                    .containsExactly(Type.START, phase);
            Step step = executor.startAndWait(run.id(), null);
            assertThat(step.status()).as("fase %s: %s", phase, step.gateOutcome()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
            workflow.approve(step.id(), null);
        }

        assertThat(runs.getRun(run.id()).status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(workflow.next(run.id()).type()).isEqualTo(Type.COMPLETE);
        assertThat(runs.detail(run.id()).steps()).hasSize(3);

        // De agents kregen de frontend-skills, en de testbestanden zijn als tests herkend.
        assertThat(agent.calls).extracting(c -> c.systemPrompt()).anyMatch(s -> s.contains("Frontend-code schrijven"))
                .anyMatch(s -> s.contains("Frontend-tests schrijven"));
        var events = runs.detail(run.id()).events();
        assertThat(events).filteredOn(e -> e.type().equals("gate.result")).extracting(e -> e.payload().get("label").asText())
                .containsExactly("npm run build", "npm test");
        assertThat(events).filteredOn(e -> e.type().equals("phase.result") && e.payload().get("phase").asText().equals("UNIT"))
                .singleElement().satisfies(e -> assertThat(e.payload().get("testCount").asInt()).isEqualTo(1));
    }

    private static boolean npmAvailable() {
        try {
            return new ProcessBuilder("npm", "--version").redirectErrorStream(true).start().waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
