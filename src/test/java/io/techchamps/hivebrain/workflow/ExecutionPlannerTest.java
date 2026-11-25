package io.techchamps.hivebrain.workflow;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExecutionPlannerTest {

    @Test
    void readsTheJsonAnswerEvenWhenTheModelAddsText() {
        var plan = ExecutionPlanner.parse("Hier is het plan:\n```json\n{\"parallelCodeAndApiTests\": true, "
                + "\"parallelUnitAndComponentTests\": false, \"reason\": \"API staat vast\"}\n```").orElseThrow();

        assertThat(plan.describe()).isEqualTo("DESIGN -> CODE | API_FLOW -> UNIT -> COMPONENT -> MUTATION");
        assertThat(plan.reason()).isEqualTo("API staat vast");
        assertThat(plan.confirmed()).as("een voorstel moet nog bevestigd worden").isFalse();
    }

    @Test
    void anythingUnusableMeansNoProposal() {
        assertThat(ExecutionPlanner.parse(null)).isEmpty();
        assertThat(ExecutionPlanner.parse("geen json")).isEmpty();
        assertThat(ExecutionPlanner.parse("{\"reason\": \"mist velden\"}")).isEmpty();
        assertThat(ExecutionPlanner.parse("{kapot")).isEmpty();
    }
}
