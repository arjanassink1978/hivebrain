package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.workflow.NextAction.Type;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PlanAndStageTest {

    private final WorkflowEngine engine = new WorkflowEngine();
    private final List<Step> steps = new ArrayList<>();
    private final Plan parallel = Plan.proposal(true, true, "test").confirm();
    private int clock;

    @Test
    void aProposalNeedsConfirmationAndNothingStartsBeforeThat() {
        Plan proposal = Plan.proposal(true, false, "API staat vast");

        List<NextAction> actions = engine.decideStage(steps, 3, proposal);

        assertThat(actions).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo(Type.AWAIT_PLAN);
            assertThat(a.canExecute()).isFalse();
            assertThat(a.message()).contains("CODE | API_FLOW").contains("confirm_plan");
        });
    }

    @Test
    void aProposalHasOnlyTheAllowedParallelCombinations() {
        assertThat(Plan.proposal(true, true, "").describe())
                .isEqualTo("DESIGN -> CODE | API_FLOW -> UNIT | COMPONENT -> MUTATION");
        assertThat(Plan.proposal(false, true, "").describe())
                .isEqualTo("DESIGN -> CODE -> UNIT | COMPONENT -> API_FLOW -> MUTATION");
        assertThat(Plan.proposal(false, false, "").parallel()).isFalse();
        assertThat(Plan.sequential("x").describe()).isEqualTo("DESIGN -> CODE -> UNIT -> COMPONENT -> API_FLOW -> MUTATION");
    }

    @Test
    void aPlanSurvivesTheDatabaseRoundTrip() {
        ObjectMapper mapper = new ObjectMapper();
        Plan back = Plan.fromJson(mapper.valueToTree(Plan.proposal(true, true, "reden").toJson(mapper)));

        assertThat(back.stages()).isEqualTo(Plan.proposal(true, true, "").stages());
        assertThat(back.reason()).isEqualTo("reden");
        assertThat(back.confirmed()).isFalse();
        assertThat(Plan.fromJson(null)).isNull();
    }

    @Test
    void aConfirmedParallelPlanStartsBothPhasesOfTheStageTogether() {
        step(Phase.DESIGN, StepStatus.APPROVED);

        List<NextAction> actions = engine.decideStage(steps, 3, parallel);

        assertThat(actions).extracting(NextAction::type, NextAction::phase)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(Type.START, Phase.CODE),
                        org.assertj.core.groups.Tuple.tuple(Type.START, Phase.API_FLOW));
    }

    @Test
    void theNextStageOnlyOpensWhenEveryPhaseOfTheStageIsApproved() {
        step(Phase.DESIGN, StepStatus.APPROVED);
        step(Phase.CODE, StepStatus.APPROVED);
        step(Phase.API_FLOW, StepStatus.WAITING_FOR_APPROVAL);

        assertThat(engine.decideStage(steps, 3, parallel)).extracting(NextAction::type, NextAction::phase)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(Type.AWAIT_APPROVAL, Phase.API_FLOW));

        step(Phase.API_FLOW, StepStatus.APPROVED);
        assertThat(engine.decideStage(steps, 3, parallel)).extracting(NextAction::phase)
                .containsExactly(Phase.UNIT, Phase.COMPONENT);
    }

    @Test
    void aFailedPhaseRetriesAloneWhileTheOtherOneWaits() {
        step(Phase.DESIGN, StepStatus.APPROVED);
        step(Phase.CODE, StepStatus.WAITING_FOR_APPROVAL);
        step(Phase.API_FLOW, StepStatus.FAILED);

        assertThat(engine.decideStage(steps, 3, parallel)).extracting(NextAction::type, NextAction::phase, NextAction::attempt)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(Type.AWAIT_APPROVAL, Phase.CODE, 1),
                        org.assertj.core.groups.Tuple.tuple(Type.RETRY, Phase.API_FLOW, 2));
    }

    @Test
    void aRunningPhaseKeepsTheRunBusyAndTheLastApprovalCompletesIt() {
        step(Phase.DESIGN, StepStatus.APPROVED);
        step(Phase.CODE, StepStatus.RUNNING);
        step(Phase.API_FLOW, StepStatus.WAITING_FOR_APPROVAL);
        assertThat(engine.decideStage(steps, 3, parallel)).extracting(NextAction::type)
                .containsExactly(Type.BUSY, Type.AWAIT_APPROVAL);

        steps.clear();
        Phase.pipeline().forEach(p -> step(p, StepStatus.APPROVED));
        assertThat(engine.decideStage(steps, 3, parallel)).extracting(NextAction::type).containsExactly(Type.COMPLETE);
    }

    @Test
    void withoutParallelismTheStageDecisionMatchesTheSequentialEngine() {
        for (Phase phase : Phase.pipeline()) {
            NextAction single = engine.decide(steps, 3);
            List<NextAction> staged = engine.decideStage(steps, 3, Plan.sequential("x"));
            assertThat(staged).singleElement().satisfies(a ->
                    assertThat(a).extracting(NextAction::type, NextAction::phase).containsExactly(single.type(), single.phase()));
            assertThat(engine.decideStage(steps, 3, null)).singleElement().extracting(NextAction::phase).isEqualTo(single.phase());
            step(phase, StepStatus.APPROVED);
        }
    }

    private void step(Phase phase, StepStatus status) {
        steps.add(new Step(UUID.randomUUID(), UUID.randomUUID(), phase.name(), phase.agent(),
                (int) steps.stream().filter(s -> s.phase().equals(phase.name())).count() + 1, status, null, null, "anna", null,
                Instant.EPOCH.plusSeconds(clock++), null));
    }
}
