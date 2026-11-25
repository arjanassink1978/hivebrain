package io.techchamps.hivebrain.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeService;
import io.techchamps.hivebrain.run.RunModels.Event;
import io.techchamps.hivebrain.run.RunModels.Run;
import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.run.RunService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Laat het brein leren van wat er in een run gebeurt:
 * <ul>
 *   <li><b>Terugkoppeling</b>: kennis die een agent in zijn prompt kreeg, krijgt na afloop van de stap een gebruik
 *       toegevoegd. Keurde het teamlid de stap goed, dan hielp het; faalde de controle of keurde hij af, dan niet. Zo
 *       beweegt de zekerheid van een item mee met wat werkt.</li>
 *   <li><b>Lessen</b>: bij een afkeuring kan het teamlid kiezen de opmerking te bewaren als les voor dit project. Dat
 *       gebeurt alleen op zijn verzoek; hij bevestigt het zelf, dus de les is meteen actief.</li>
 * </ul>
 * Een fout hier mag een stap nooit laten mislukken.
 */
@Component
public class KnowledgeLearning {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeLearning.class);
    private static final int TITLE_PART = 100;

    private final KnowledgeService knowledge;
    private final RunService runs;
    private final ObjectMapper mapper;

    public KnowledgeLearning(KnowledgeService knowledge, RunService runs, ObjectMapper mapper) {
        this.knowledge = knowledge;
        this.runs = runs;
        this.mapper = mapper;
    }

    /** Koppelt het resultaat van een afgeronde stap terug naar de kennis die de agent in die stap kreeg. */
    public void afterStep(Step step, StepStatus status) {
        try {
            boolean helpful = status == StepStatus.APPROVED;
            for (Map.Entry<UUID, String> used : usedKnowledge(step).entrySet()) {
                KnowledgeItem item = knowledge.recordUsage(used.getKey(), step.runId(), step.id(), helpful);
                runs.addEvent(step.runId(), step.id(), "knowledge.feedback", mapper.createObjectNode()
                        .put("phase", step.phase()).put("itemId", item.id().toString()).put("title", item.title())
                        .put("helpful", helpful).put("confidence", item.confidence()), 0, 0, BigDecimal.ZERO);
            }
        } catch (RuntimeException e) {
            log.warn("Kon de kennis van stap {} niet terugkoppelen", step.id(), e);
        }
    }

    /**
     * Bewaart de opmerking bij een afkeuring als les voor het project, voor de fase waarin het misging. De les is actief:
     * het teamlid bevestigde het zelf. Geeft de les terug, of null als er niets te bewaren was.
     */
    public KnowledgeItem saveLesson(Step step, String comment) {
        if (comment == null || comment.isBlank()) {
            return null;
        }
        try {
            Run run = runs.getRun(step.runId());
            String text = comment.strip();
            String title = "Afkeuring in " + step.phase() + ": " + shorten(text, TITLE_PART);
            String content = "Bij de feature \"" + run.title() + "\" keurde een teamlid de fase " + step.phase()
                    + " af. Wat er beter moest: " + text;
            KnowledgeItem lesson = knowledge.add(new NewKnowledge(run.projectId(), Scope.PROJECT, step.phase(), "lesson",
                    shorten(title, 200), shorten(content, 3900), run.id()));
            lesson = knowledge.setStatus(lesson.id(), "active");
            runs.addEvent(step.runId(), step.id(), "knowledge.learned", mapper.createObjectNode()
                    .put("phase", step.phase()).put("itemId", lesson.id().toString()).put("title", lesson.title())
                    .put("status", lesson.status()), 0, 0, BigDecimal.ZERO);
            return lesson;
        } catch (RuntimeException e) {
            log.warn("Kon de les van stap {} niet bewaren", step.id(), e);
            return null;
        }
    }

    /** De kennis die de agents van deze stap kregen, uit hun vastgelegde opdrachten (eenmaal per item). */
    private Map<UUID, String> usedKnowledge(Step step) {
        Map<UUID, String> used = new LinkedHashMap<>();
        for (Event e : runs.detail(step.runId()).events()) {
            if (!"agent.prompt".equals(e.type()) || !step.id().equals(e.stepId())) {
                continue;
            }
            for (JsonNode item : e.payload().path("knowledge")) {
                if (item.hasNonNull("id")) {
                    used.putIfAbsent(UUID.fromString(item.get("id").asText()), item.path("title").asText(""));
                }
            }
        }
        return used;
    }

    private static String shorten(String text, int max) {
        String line = text.replace('\n', ' ');
        return line.length() <= max ? line : line.substring(0, max - 1) + "…";
    }
}
