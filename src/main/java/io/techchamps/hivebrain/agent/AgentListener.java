package io.techchamps.hivebrain.agent;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** Ontvangt tijdens een agent-aanroep live gebeurtenissen (model, tool-aanroepen, tokens) voor de visualisatie. */
@FunctionalInterface
public interface AgentListener {

    AgentListener NONE = (type, data) -> {
    };

    void onEvent(String type, ObjectNode data);
}
