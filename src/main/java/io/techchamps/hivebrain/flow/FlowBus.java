package io.techchamps.hivebrain.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.run.RunEventLogged;
import io.techchamps.hivebrain.run.RunModels.Event;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Verdeelt gebeurtenissen van de orchestrator live naar de visualisatie (SSE). Bevat een kleine buffer zodat een
 * pagina die opent of herlaadt de recente activiteit meteen ziet. Niets hiervan wordt opgeslagen; de bron van
 * waarheid blijft {@code run_events}.
 */
@Component
public class FlowBus {

    static final int BUFFER = 500;

    private final ObjectMapper mapper;
    private final List<SseEmitter> subscribers = new CopyOnWriteArrayList<>();
    private final ArrayDeque<ObjectNode> recent = new ArrayDeque<>();
    private final AtomicLong sequence = new AtomicLong();

    public FlowBus(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Publiceert een live gebeurtenis, bijvoorbeeld een tool-aanroep van een agent. */
    public void publish(String type, UUID runId, UUID stepId, ObjectNode data) {
        ObjectNode message = mapper.createObjectNode();
        synchronized (recent) {
            message.put("seq", sequence.incrementAndGet());
            message.put("type", type);
            message.put("at", Instant.now().toString());
            message.put("runId", runId == null ? null : runId.toString());
            message.put("stepId", stepId == null ? null : stepId.toString());
            message.set("data", data == null ? mapper.createObjectNode() : data);
            recent.addLast(message);
            while (recent.size() > BUFFER) {
                recent.removeFirst();
            }
        }
        send(message);
    }

    /** Elke vastgelegde run-gebeurtenis (stap gestart, agent klaar, goedgekeurd, ...) gaat ook live mee. */
    @EventListener
    void onRunEvent(RunEventLogged logged) {
        Event e = logged.event();
        publish("run.event", e.runId(), e.stepId(), mapper.createObjectNode()
                .put("eventType", e.type())
                .put("inputTokens", e.inputTokens())
                .put("outputTokens", e.outputTokens())
                .put("eventId", e.id())
                .put("costUsd", e.costUsd())
                .set("payload", e.payload()));
    }

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L);
        subscribers.add(emitter);
        emitter.onCompletion(() -> subscribers.remove(emitter));
        emitter.onTimeout(() -> subscribers.remove(emitter));
        emitter.onError(e -> subscribers.remove(emitter));
        try {
            emitter.send(SseEmitter.event().comment("verbonden"));   // laat de browser meteen 'open' zien
            for (ObjectNode message : snapshot()) {
                emitter.send(SseEmitter.event().name("flow").data(message.toString()));
            }
        } catch (IOException e) {
            subscribers.remove(emitter);
        }
        return emitter;
    }

    List<ObjectNode> snapshot() {
        synchronized (recent) {
            return new ArrayList<>(recent);
        }
    }

    private void send(ObjectNode message) {
        String json = message.toString();
        for (SseEmitter emitter : subscribers) {
            try {
                emitter.send(SseEmitter.event().name("flow").data(json));
            } catch (IOException | IllegalStateException e) {
                subscribers.remove(emitter);
            }
        }
    }
}
