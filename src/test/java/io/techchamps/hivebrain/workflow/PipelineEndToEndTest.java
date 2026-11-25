package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.git.GitRepo;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeService;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.RunStatus;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunService;
import io.techchamps.hivebrain.run.ArtifactService;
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
 * De gate van fase 2: een feature gaat door alle fasen op een voorbeeldproject, met een nep-agent in plaats van een
 * echt taalmodel. Maven, JaCoCo, PIT en git zijn echt.
 */
@SpringBootTest
@Import({TestcontainersConfig.class, PipelineEndToEndTest.Fakes.class})
class PipelineEndToEndTest {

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
        repoDir = Files.createTempDirectory("hivebrain-sample");
        registry.add("hivebrain.repositories.sample", () -> repoDir.toString());
        registry.add("hivebrain.workflow.parallel-planning", () -> "false");   // deze test loopt de vaste volgorde
    }

    @Autowired DatabaseReset reset;
    @Autowired ProjectService projects;
    @Autowired RunService runs;
    @Autowired ArtifactService artifacts;
    @Autowired PhaseExecutor executor;
    @Autowired WorkflowService workflow;
    @Autowired FakeAgentRuntime agent;
    @Autowired KnowledgeService knowledge;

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
    void aFeatureGoesThroughAllPhasesAndTheMutationLoopRaisesTheScore() {
        Run run = runs.start(project.id(), "Verzendkosten", "Gratis verzending vanaf 50 euro");

        for (Phase phase : Phase.pipeline()) {
            assertThat(workflow.next(run.id())).extracting(NextAction::type, NextAction::phase)
                    .containsExactly(Type.START, phase);
            Step step = executor.startAndWait(run.id(), null);
            assertThat(step.phase()).isEqualTo(phase.name());
            assertThat(step.status()).as("fase %s: %s", phase, step.gateOutcome()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
            assertThat(workflow.next(run.id()).type()).isEqualTo(Type.AWAIT_APPROVAL);
            workflow.approve(step.id(), "ziet er goed uit");
        }

        assertThat(runs.getRun(run.id()).status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(workflow.next(run.id()).type()).isEqualTo(Type.COMPLETE);

        var detail = runs.detail(run.id());
        assertThat(detail.steps()).hasSize(Phase.pipeline().size())
                .allSatisfy(s -> assertThat(s.status()).isEqualTo(StepStatus.APPROVED));

        Step unit = step(detail.steps(), Phase.UNIT);
        assertThat(unit.gateOutcome().get("lineCoverage").asDouble()).isGreaterThanOrEqualTo(80.0);

        // PIT draait twee keer: eerst te weinig, daarna haalt de mutation-agent de drempel.
        JsonNode mutation = step(detail.steps(), Phase.MUTATION).gateOutcome();
        assertThat(mutation.get("iterations").asInt()).isEqualTo(2);
        assertThat(mutation.get("mutationScore").asDouble()).isGreaterThanOrEqualTo(80.0);
        assertThat(artifacts.list(run.id(), "mutation-rapport")).hasSize(2);
        assertThat(artifacts.list(run.id(), "ontwerp")).hasSize(1);

        // Code en tests staan als commits op de runbranch.
        GitRepo git = new GitRepo(repoDir);
        assertThat(git.currentBranch()).isEqualTo(run.branch());
        assertThat(git.isClean()).isTrue();
        assertThat(step(detail.steps(), Phase.CODE).commits().get("sample").asText()).hasSize(40);

        // De agents kregen hun eigen skill, en tokens en kosten staan in het log.
        // Vijf fasen roepen de agent één keer aan; mutation alleen als de score te laag is (hier één keer).
        assertThat(agent.calls).hasSize(Phase.pipeline().size());
        assertThat(detail.totals().costUsd().doubleValue()).isGreaterThan(0.0);
    }

    @Test
    void aFailedGateGivesARetryWithFeedbackAndEscalatesAfterTheMaximum() {
        Run run = runs.start(project.id(), "Verzendkosten", null);
        approveThrough(run, Phase.CODE);

        agent.failNextUnitTests = true;
        Step failed = executor.startAndWait(run.id(), null);
        assertThat(failed.status()).isEqualTo(StepStatus.FAILED);
        assertThat(failed.gateOutcome().get("summary").asText()).contains("Tests falen");

        NextAction retry = workflow.next(run.id());
        assertThat(retry.type()).isEqualTo(Type.RETRY);
        assertThat(retry.attempt()).isEqualTo(2);

        // De tweede poging krijgt de reden van de eerste mee.
        agent.calls.clear();
        Step second = executor.startAndWait(run.id(), null);
        assertThat(second.status()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
        assertThat(agent.calls.getFirst().prompt()).contains("Feedback op de vorige poging", "Tests falen");

        // Afkeuren geeft de volgende poging; na drie pogingen escaleert het.
        workflow.reject(second.id(), "te weinig scenario's");
        Step third = executor.startAndWait(run.id(), null);
        assertThat(agent.calls.getLast().prompt()).contains("te weinig scenario's");
        workflow.reject(third.id(), "nog steeds niet");

        assertThat(workflow.next(run.id()).type()).isEqualTo(Type.ESCALATE);
        assertThatThrownBy(() -> executor.startAndWait(run.id(), null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("niets uit te voeren");
    }

    @Test
    void onlyAStepThatWaitsCanBeDecidedAndARunningStepCanBeAbandoned() {
        Run run = runs.start(project.id(), "Verzendkosten", null);
        Step running = runs.startStep(run.id(), Phase.DESIGN.name(), Phase.DESIGN.agent());

        assertThatThrownBy(() -> workflow.approve(running.id(), null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> executor.startAndWait(run.id(), null)).isInstanceOf(IllegalStateException.class);

        Step abandoned = workflow.abandon(running.id(), "laptop dichtgeklapt");
        assertThat(abandoned.status()).isEqualTo(StepStatus.FAILED);
        assertThat(workflow.next(run.id())).extracting(NextAction::type, NextAction::attempt).containsExactly(Type.RETRY, 2);
    }

    @Test
    void knowledgeIsGivenToTheAgentAndItsConfidenceFollowsTheOutcome() {
        KnowledgeItem tip = activeTip("Verzendkosten regels", "Gratis verzending vanaf 50 euro, daaronder 4,95 verzendkosten");
        KnowledgeItem candidate = knowledge.add(new NewKnowledge(project.id(), Scope.PROJECT, null, "convention",
                "Verzendkosten kandidaat", "Nog niet goedgekeurde verzendkosten tip", null));
        Run run = runs.start(project.id(), "Verzendkosten", null);

        Step design = executor.startAndWait(run.id(), null);

        String prompt = agent.calls.getFirst().prompt();
        assertThat(prompt).contains("Kennis uit het brein").contains("Verzendkosten regels")
                .doesNotContain("Verzendkosten kandidaat");
        assertThat(knowledge.get(tip.id()).usageCount()).isZero();

        workflow.approve(design.id(), null);

        KnowledgeItem approved = knowledge.get(tip.id());
        assertThat(approved.usageCount()).isEqualTo(1);
        assertThat(approved.successCount()).isEqualTo(1);
        assertThat(approved.confidence()).isGreaterThan(0.3f);
        assertThat(knowledge.get(candidate.id()).usageCount()).isZero();
        assertThat(runs.detail(run.id()).events()).extracting(e -> e.type()).contains("knowledge.feedback");

        // Keurt het teamlid af, dan hielp het niet: het gebruik telt, het succes niet.
        Step code = executor.startAndWait(run.id(), null);
        workflow.reject(code.id(), "Gebruik BigDecimal voor bedragen");

        KnowledgeItem rejected = knowledge.get(tip.id());
        assertThat(rejected.usageCount()).isEqualTo(2);
        assertThat(rejected.successCount()).isEqualTo(1);
        assertThat(rejected.confidence()).isLessThan(approved.confidence());
        assertThat(knowledge.list(project.id(), null, null, "lesson", 10)).isEmpty();   // zonder verzoek geen les
    }

    @Test
    void aFailedGateCountsAsNotHelpfulToo() {
        KnowledgeItem tip = activeTip("Verzendkosten regels", "Gratis verzending vanaf 50 euro, daaronder 4,95 verzendkosten");
        Run run = runs.start(project.id(), "Verzendkosten", null);
        approveThrough(run, Phase.CODE);
        assertThat(knowledge.get(tip.id()).successCount()).isEqualTo(2);

        agent.failNextUnitTests = true;
        Step failed = executor.startAndWait(run.id(), null);

        assertThat(failed.status()).isEqualTo(StepStatus.FAILED);
        KnowledgeItem after = knowledge.get(tip.id());
        assertThat(after.usageCount()).isEqualTo(3);
        assertThat(after.successCount()).isEqualTo(2);
    }

    @Test
    void aRejectedDesignGivesItsReasonToTheNextDesignAttempt() {
        Run run = runs.start(project.id(), "Uitloggen", null);
        Step design = executor.startAndWait(run.id(), null);
        workflow.reject(design.id(), "Zonder geldig token moet logout 401 geven");

        agent.calls.clear();
        executor.startAndWait(run.id(), null);

        assertThat(agent.calls.getFirst().prompt()).contains("Zonder geldig token moet logout 401 geven");
    }

    @Test
    void aRejectionIsOnlySavedAsALessonWhenTheTeamMemberAsksForIt() {
        Run run = runs.start(project.id(), "Verzendkosten", null);
        Step design = executor.startAndWait(run.id(), null);

        workflow.reject(design.id(), "Beschrijf ook wat er bij exact 50 euro gebeurt", true);

        List<KnowledgeItem> lessons = knowledge.list(project.id(), null, null, "lesson", 10);
        assertThat(lessons).hasSize(1);
        KnowledgeItem lesson = lessons.getFirst();
        assertThat(lesson.status()).isEqualTo("active");
        assertThat(lesson.scope()).isEqualTo(Scope.PROJECT);
        assertThat(lesson.phase()).isEqualTo("DESIGN");
        assertThat(lesson.title()).startsWith("Afkeuring in DESIGN:");
        assertThat(lesson.content()).contains("bij exact 50 euro").contains("Verzendkosten");
        assertThat(lesson.sourceRunId()).isEqualTo(run.id());
        assertThat(runs.detail(run.id()).events()).extracting(e -> e.type()).contains("knowledge.learned");

        // De volgende poging van een fase krijgt de les mee, ook van een andere run in dit project.
        Run next = runs.start(project.id(), "Verzendkosten per land", null);
        agent.calls.clear();
        executor.startAndWait(next.id(), null);
        assertThat(agent.calls.getFirst().prompt()).contains("Afkeuring in DESIGN");
    }

    @Test
    void aFailedControlThatLaterPassesBecomesAProposedLessonThatAgentsDoNotGetYet() {
        Run run = runs.start(project.id(), "Verzendkosten", null);
        approveThrough(run, Phase.CODE);

        agent.failNextUnitTests = true;
        Step failed = executor.startAndWait(run.id(), null);

        assertThat(failed.status()).isEqualTo(StepStatus.FAILED);
        assertThat(knowledge.list(project.id(), null, null, "lesson", 10)).isEmpty();   // nog niets geleerd

        Step second = executor.startAndWait(run.id(), null);

        assertThat(second.status()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
        List<KnowledgeItem> proposals = knowledge.list(project.id(), "candidate", null, "lesson", 10);
        assertThat(proposals).hasSize(1);
        KnowledgeItem lesson = proposals.getFirst();
        assertThat(lesson.title()).startsWith("Controle faalde in UNIT:");
        assertThat(lesson.content()).contains("poging 1").contains("Poging 2 slaagde").contains("Verzendkosten");
        assertThat(lesson.phase()).isEqualTo("UNIT");
        assertThat(lesson.sourceRunId()).isEqualTo(run.id());
        assertThat(runs.detail(run.id()).events()).extracting(e -> e.type()).contains("knowledge.proposed");

        // Een kandidaat telt niet mee voor agents: eerst moet een teamlid hem activeren.
        assertThat(knowledge.search(project.id(), "Verzendkosten UNIT tests", "UNIT", null, 5, true)).isEmpty();
        knowledge.setStatus(lesson.id(), "active");
        assertThat(knowledge.search(project.id(), "Verzendkosten UNIT tests", "UNIT", null, 5, true))
                .extracting(h -> h.item().id()).contains(lesson.id());
    }

    private KnowledgeItem activeTip(String title, String content) {
        KnowledgeItem item = knowledge.add(new NewKnowledge(project.id(), Scope.PROJECT, null, "convention", title, content, null));
        return knowledge.setStatus(item.id(), "active");
    }

    private void approveThrough(Run run, Phase last) {
        for (Phase phase : Phase.pipeline()) {
            Step step = executor.startAndWait(run.id(), null);
            assertThat(step.status()).as("fase %s: %s", phase, step.gateOutcome()).isEqualTo(StepStatus.WAITING_FOR_APPROVAL);
            workflow.approve(step.id(), null);
            if (phase == last) {
                return;
            }
        }
    }

    private static Step step(List<Step> steps, Phase phase) {
        return steps.stream().filter(s -> s.phase().equals(phase.name())).findFirst().orElseThrow();
    }

    /** Een schone git-kloon van het voorbeeldproject met één commit op main. */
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
