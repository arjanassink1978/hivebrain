package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.workflow.WorkflowProperties.Local;
import io.techchamps.hivebrain.workflow.WorkflowProperties.Models;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ModelRouterTest {

    private static ModelRouter router(String pinned, Local local) {
        return new ModelRouter(new WorkflowProperties(null, pinned, null, null, null, null, null,
                new Models(null, null, null, local)));
    }

    @Test
    void simpleWorkStartsCheapAndReasoningWorkStartsStandard() {
        ModelRouter router = router(null, null);

        assertThat(router.choose("UNIT", 1, 1).model()).isEqualTo("haiku");
        assertThat(router.choose("COMPONENT", 1, 1).model()).isEqualTo("haiku");
        assertThat(router.choose("PLAN", 1, 1).model()).isEqualTo("haiku");
        assertThat(router.choose("DESIGN", 1, 1).model()).isEqualTo("sonnet");
        assertThat(router.choose("CODE", 1, 1).model()).isEqualTo("sonnet");
    }

    @Test
    void everyFailedAttemptOrExtraRoundMovesUpOneLevel() {
        ModelRouter router = router(null, null);

        assertThat(router.choose("UNIT", 2, 1).model()).isEqualTo("sonnet");
        assertThat(router.choose("UNIT", 3, 1).model()).isEqualTo("opus");
        assertThat(router.choose("CODE", 2, 1).model()).isEqualTo("opus");
        assertThat(router.choose("MUTATION", 1, 2).model()).isEqualTo("opus");
        assertThat(router.choose("CODE", 9, 1).model()).isEqualTo("opus");
        assertThat(router.choose("CODE", 2, 1).reason()).contains("omhoog");
    }

    @Test
    void aPinnedModelIsAlwaysUsed() {
        ModelRouter router = router("mijn-model", null);

        assertThat(router.choose("CODE", 3, 2)).extracting(c -> c.model(), c -> c.tier())
                .containsExactly("mijn-model", "PINNED");
    }

    @Test
    void aLocalModelGoesFirstForItsPhasesAndTheCloudTakesOverAfterAFailure() {
        ModelRouter router = router(null, new Local("qwen2.5-coder", "http://localhost:4000", "geheim", List.of("UNIT")));

        var first = router.choose("UNIT", 1, 1);
        assertThat(first.model()).isEqualTo("qwen2.5-coder");
        assertThat(first.tier()).isEqualTo("LOCAL");
        assertThat(first.env()).containsEntry("ANTHROPIC_BASE_URL", "http://localhost:4000")
                .containsEntry("ANTHROPIC_AUTH_TOKEN", "geheim");

        var retry = router.choose("UNIT", 2, 1);
        assertThat(retry.model()).isEqualTo("sonnet");
        assertThat(retry.env()).isEmpty();
        assertThat(router.choose("CODE", 1, 1).model()).as("CODE staat niet in de lijst").isEqualTo("sonnet");
    }

    @Test
    void anIncompleteLocalModelIsIgnored() {
        assertThat(router(null, new Local("qwen", null, null, null)).choose("UNIT", 1, 1).model()).isEqualTo("haiku");
    }
}
