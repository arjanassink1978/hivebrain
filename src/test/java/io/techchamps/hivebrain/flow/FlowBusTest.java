package io.techchamps.hivebrain.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FlowBusTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void keepsRecentEventsInOrderWithIncreasingSequence() {
        FlowBus bus = new FlowBus(mapper);
        UUID run = UUID.randomUUID();
        bus.publish("agent.tool", run, null, mapper.createObjectNode().put("tool", "Read"));
        bus.publish("agent.tool", run, null, mapper.createObjectNode().put("tool", "Edit"));

        var snapshot = bus.snapshot();

        assertThat(snapshot).hasSize(2);
        assertThat(snapshot.get(0).get("seq").asLong()).isLessThan(snapshot.get(1).get("seq").asLong());
        assertThat(snapshot.get(1).get("data").get("tool").asText()).isEqualTo("Edit");
        assertThat(snapshot.get(0).get("runId").asText()).isEqualTo(run.toString());
    }

    @Test
    void dropsTheOldestEventsBeyondTheBuffer() {
        FlowBus bus = new FlowBus(mapper);
        for (int i = 0; i < FlowBus.BUFFER + 10; i++) {
            bus.publish("agent.text", null, null, null);
        }

        var snapshot = bus.snapshot();

        assertThat(snapshot).hasSize(FlowBus.BUFFER);
        assertThat(snapshot.getFirst().get("seq").asLong()).isEqualTo(11);
    }
}
