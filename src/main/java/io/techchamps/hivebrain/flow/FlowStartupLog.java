package io.techchamps.hivebrain.flow;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Meldt bij het opstarten waar de live visualisatie staat. */
@Component
class FlowStartupLog {

    private static final Logger log = LoggerFactory.getLogger(FlowStartupLog.class);

    private final int port;

    FlowStartupLog(@Value("${server.port:8080}") int port) {
        this.port = port;
    }

    @EventListener(ApplicationReadyEvent.class)
    void announce() {
        log.info("Hive Flow (live agents, tokens en kosten): http://127.0.0.1:{}/flow", port);
    }
}
