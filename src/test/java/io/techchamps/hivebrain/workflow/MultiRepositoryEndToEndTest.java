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
 * Eén run over twee repositories: elke fase draait in de repositories waar hij bij hoort, met één goedkeuring per fase.
 * Beide repositories zijn hier een frontend, dus de fasen die alleen bij een Java-backend horen zijn niet van toepassing.
 */
@SpringBootTest
@Import({TestcontainersConfig.class, MultiRepositoryEndToEndTest.Fakes.class})
class MultiRepositoryEndToEndTest {

    static Path web;
    static Path admin;
    static final java.util.Map<String, Path> remotes = new java.util.HashMap<>();

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeAgentRuntime fakeAgent() {
            return new FakeAgentRuntime();
        }
    }

    @DynamicPropertySource
    static void repositories(DynamicPropertyRegistry registry) throws IOException {
        web = Files.createTempDirectory("hivebrain-web");
        admin = Files.createTempDirectory("hivebrain-admin");
        registry.add("hivebrain.repositories.web", () -> web.toString());
        registry.add("hivebrain.repositories.admin", () -> admin.toString());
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
        init(web, "web");
        init(admin, "admin");
        project = projects.create("suite", List.of(
                new Project.RepositoryRef("web", "git@example.com:acme/web.git"),
                new Project.RepositoryRef("admin", "git@example.com:acme/admin.git")));
    }

    @Test
    void oneRunWorksInEveryRepositoryItsPhasesApplyToWithOneApprovalPerPhase() {
        Run run = runs.start(project.id(), "Uitloggen", "Een uitlogknop in beide applicaties");
        runs.setPlan(run.id(), Plan.forRepositories(List.of("web", "admin")).toJson(new com.fasterxml.jackson.databind.ObjectMapper()));

        for (Phase phase : Phase.pipeline()) {
            Step step = executor.startAndWait(run.id(), "web");
            assertThat(step.phase()).isEqualTo(phase.name());
            assertThat(step.status()).as("fase %s: %s", phase, step.gateOutcome()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
            if (phase == Phase.CODE || phase == Phase.UNIT) {
                assertThat(step.commits().fieldNames()).toIterable().containsExactlyInAnyOrder("web", "admin");
                assertThat(step.gateOutcome().get("repositories").fieldNames()).toIterable().containsExactlyInAnyOrder("web", "admin");
            }
            if (phase == Phase.CODE) {
                // Na de fase staat dezelfde branch in elke repository op de remote, zodat een collega verder kan.
                for (String name : List.of("web", "admin")) {
                    assertThat(new GitRepo(remotes.get(name)).git("branch", "--list", run.branch()))
                            .as("branch op de remote van %s", name).contains(run.branch());
                }
            }
            workflow.approve(step.id(), null);
        }

        assertThat(runs.getRun(run.id()).status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(runs.detail(run.id()).steps()).hasSize(Phase.pipeline().size());
        // Ontwerp één keer, code en unit tests elk in beide repositories.
        assertThat(agent.calls).hasSize(5);
        assertThat(agent.calls).extracting(c -> c.workDir().getFileName().toString()).filteredOn(n -> n.startsWith("hivebrain-web"))
                .hasSize(3);
        assertThat(agent.calls).extracting(c -> c.workDir().getFileName().toString()).filteredOn(n -> n.startsWith("hivebrain-admin"))
                .hasSize(2);
        assertThat(new GitRepo(admin).head()).isNotBlank();
        assertThat(Files.exists(admin.resolve("src/logout.js"))).isTrue();
        assertThat(Files.exists(web.resolve("src/logout.js"))).isTrue();
    }

    private static void init(Path dir, String name) throws IOException {
        try (var files = Files.walk(dir)) {
            files.sorted(java.util.Comparator.reverseOrder()).filter(p -> !p.equals(dir)).forEach(p -> p.toFile().delete());
        }
        Files.writeString(dir.resolve("package.json"), "{\"name\":\"" + name + "\",\"version\":\"1.0.0\",\"private\":true,"
                + "\"scripts\":{\"build\":\"node -e \\\"console.log('build ok')\\\"\","
                + "\"test\":\"node -e \\\"console.log('tests ok')\\\"\"}}");
        Files.writeString(dir.resolve(".gitignore"), "node_modules/\n");
        GitRepo git = new GitRepo(dir);
        git.git("init", "-q", "-b", "main");
        git.commitAll("start");
        Path remote = Files.createTempDirectory("hivebrain-remote-" + name);
        new GitRepo(remote).git("init", "-q", "--bare");
        git.git("remote", "add", "origin", remote.toString());
        remotes.put(name, remote);
    }

    private static boolean npmAvailable() {
        try {
            return new ProcessBuilder("npm", "--version").redirectErrorStream(true).start().waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
