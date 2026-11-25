package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.workflow.NextAction.Type;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowEngineTest {

    private static final int MAX = 3;
    private final WorkflowEngine engine = new WorkflowEngine();
    private final UUID run = UUID.randomUUID();
    private final List<Step> steps = new ArrayList<>();
    private int clock = 0;

    @Test
    void aNewRunStartsWithTheFirstPhase() {
        NextAction action = engine.decide(steps, MAX);

        assertThat(action.type()).isEqualTo(Type.START);
        assertThat(action.phase()).isEqualTo(Phase.DESIGN);
        assertThat(action.attempt()).isEqualTo(1);
        assertThat(action.canExecute()).isTrue();
    }

    @Test
    void aRunningStepMeansSomeoneIsBusy() {
        step(Phase.CODE, 1, StepStatus.RUNNING, "anna");

        NextAction action = engine.decide(steps, MAX);

        assertThat(action.type()).isEqualTo(Type.BUSY);
        assertThat(action.message()).contains("anna");
        assertThat(action.canExecute()).isFalse();
    }

    @Test
    void aFinishedStepWaitsForApproval() {
        step(Phase.CODE, 1, StepStatus.WAITING_FOR_APPROVAL, "anna");

        NextAction action = engine.decide(steps, MAX);

        assertThat(action.type()).isEqualTo(Type.AWAIT_APPROVAL);
        assertThat(action.phase()).isEqualTo(Phase.CODE);
        assertThat(action.canExecute()).isFalse();
    }

    @Test
    void anApprovedPhaseOpensTheNextOneUntilThePipelineIsDone() {
        var order = Phase.pipeline();
        assertThat(order).containsExactly(Phase.DESIGN, Phase.CODE, Phase.UNIT, Phase.COMPONENT, Phase.API_FLOW,
                Phase.MUTATION);

        for (int i = 0; i < order.size() - 1; i++) {
            step(order.get(i), 1, StepStatus.APPROVED, "anna");
            assertThat(engine.decide(steps, MAX)).extracting(NextAction::type, NextAction::phase)
                    .containsExactly(Type.START, order.get(i + 1));
        }

        step(order.getLast(), 1, StepStatus.APPROVED, "chris");
        NextAction done = engine.decide(steps, MAX);
        assertThat(done.type()).isEqualTo(Type.COMPLETE);
        assertThat(done.phase()).isNull();
    }

    @Test
    void aRejectedOrFailedStepGivesANewAttemptInTheSamePhase() {
        step(Phase.DESIGN, 1, StepStatus.APPROVED, "anna");
        step(Phase.CODE, 1, StepStatus.APPROVED, "anna");
        Step rejected = step(Phase.UNIT, 1, StepStatus.REJECTED, "bob");

        NextAction action = engine.decide(steps, MAX);

        assertThat(action.type()).isEqualTo(Type.RETRY);
        assertThat(action.phase()).isEqualTo(Phase.UNIT);
        assertThat(action.attempt()).isEqualTo(2);
        assertThat(action.previous()).isEqualTo(rejected);

        step(Phase.UNIT, 2, StepStatus.FAILED, "bob");
        assertThat(engine.decide(steps, MAX)).extracting(NextAction::type, NextAction::attempt)
                .containsExactly(Type.RETRY, 3);
    }

    @Test
    void escalatesWhenTheMaximumNumberOfAttemptsIsReached() {
        step(Phase.CODE, 1, StepStatus.FAILED, "anna");
        step(Phase.CODE, 2, StepStatus.REJECTED, "anna");
        step(Phase.CODE, 3, StepStatus.FAILED, "anna");

        NextAction action = engine.decide(steps, MAX);

        assertThat(action.type()).isEqualTo(Type.ESCALATE);
        assertThat(action.phase()).isEqualTo(Phase.CODE);
        assertThat(action.canExecute()).isFalse();
        assertThat(engine.decide(steps, MAX + 1).type()).isEqualTo(Type.RETRY);
    }

    @Test
    void attemptsAreCountedPerPhase() {
        step(Phase.CODE, 1, StepStatus.REJECTED, "anna");
        step(Phase.CODE, 2, StepStatus.APPROVED, "anna");
        step(Phase.UNIT, 1, StepStatus.FAILED, "bob");

        NextAction action = engine.decide(steps, 2);

        assertThat(action.type()).isEqualTo(Type.RETRY);
        assertThat(action.phase()).isEqualTo(Phase.UNIT);
        assertThat(engine.attemptsIn(steps, Phase.CODE)).isEqualTo(2);
        assertThat(engine.attemptsIn(steps, Phase.UNIT)).isEqualTo(1);
        assertThat(engine.attemptsIn(steps, Phase.MUTATION)).isZero();
    }

    @Test
    void stepsOutsideThePipelineAreIgnored() {
        step("ONBEKEND", 1, StepStatus.APPROVED, "anna");

        assertThat(engine.decide(steps, MAX)).extracting(NextAction::type, NextAction::phase)
                .containsExactly(Type.START, Phase.DESIGN);
    }

    @Test
    void parsesPhaseNamesCaseInsensitively() {
        assertThat(Phase.parse("unit")).contains(Phase.UNIT);
        assertThat(Phase.parse("onbekend")).isEmpty();
        assertThat(Phase.parse(null)).isEmpty();
        assertThat(Phase.CODE.next()).contains(Phase.UNIT);
        assertThat(Phase.MUTATION.next()).isEmpty();
        assertThat(Phase.FRONTEND_E2E.next()).isEmpty();
        assertThat(Phase.pipeline()).doesNotContain(Phase.FRONTEND_E2E);
    }

    private Step step(Phase phase, int attempt, StepStatus status, String by) {
        return step(phase.name(), attempt, status, by);
    }

    private Step step(String phase, int attempt, StepStatus status, String by) {
        Step step = new Step(UUID.randomUUID(), run, phase, "agent", attempt, status, null, null, by, null,
                Instant.EPOCH.plusSeconds(clock++), null);
        steps.add(step);
        return step;
    }

    @Test
    void aFrontendRunIsCompleteAfterDesignCodeAndTests() {
        Plan plan = Plan.forKind(RepositoryKind.FRONTEND);
        assertThat(plan.confirmed()).isTrue();
        assertThat(plan.phases()).containsExactly(Phase.DESIGN, Phase.CODE, Phase.UNIT);
        assertThat(engine.decideStage(steps, MAX, plan).getFirst())
                .extracting(NextAction::type, NextAction::phase).containsExactly(Type.START, Phase.DESIGN);

        step(Phase.DESIGN, 1, StepStatus.APPROVED, "anna");
        step(Phase.CODE, 1, StepStatus.APPROVED, "anna");
        assertThat(engine.decideStage(steps, MAX, plan).getFirst())
                .extracting(NextAction::type, NextAction::phase).containsExactly(Type.START, Phase.UNIT);

        step(Phase.UNIT, 1, StepStatus.APPROVED, "anna");
        assertThat(engine.decideStage(steps, MAX, plan).getFirst().type()).isEqualTo(Type.COMPLETE);
    }
}
