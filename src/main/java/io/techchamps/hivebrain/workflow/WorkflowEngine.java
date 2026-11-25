package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.run.RunModels.Step;
import io.techchamps.hivebrain.run.RunModels.StepStatus;
import io.techchamps.hivebrain.workflow.NextAction.Type;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * De state machine van een run. Hij bewaart zelf niets: de toestand volgt uit de stappen in het brein, zodat
 * elk teamlid op elke machine dezelfde beslissing neemt en een run overdraagbaar blijft.
 *
 * <p>Regels:
 * <ul>
 *   <li>Er is maximaal één open stap (RUNNING of WAITING_FOR_APPROVAL).</li>
 *   <li>Een goedgekeurde stap opent de volgende fase; na de laatste fase is de run klaar.</li>
 *   <li>Een afgekeurde of mislukte stap geeft een nieuwe poging in dezelfde fase, tot het maximum.</li>
 *   <li>Is het maximum bereikt, dan wordt er geëscaleerd naar een teamlid.</li>
 * </ul>
 */
@Component
public class WorkflowEngine {

    public NextAction decide(List<Step> allSteps, int maxAttempts) {
        return decide(allSteps, maxAttempts, Phase.pipeline());
    }

    /** Als {@link #decide(List, int)}, voor een run met een eigen reeks fasen (bijvoorbeeld een frontend). */
    public NextAction decide(List<Step> allSteps, int maxAttempts, List<Phase> pipeline) {
        List<Step> steps = allSteps.stream()
                .filter(s -> Phase.parse(s.phase()).isPresent())
                .sorted(Comparator.comparing(Step::startedAt).thenComparing(Step::attempt))
                .toList();

        Phase first = pipeline.getFirst();
        if (steps.isEmpty()) {
            return new NextAction(Type.START, first, 1, null, "De run begint met fase " + first);
        }

        Optional<Step> open = steps.stream()
                .filter(s -> s.status() == StepStatus.RUNNING || s.status() == StepStatus.WAITING_FOR_APPROVAL)
                .findFirst();
        if (open.isPresent()) {
            Step step = open.get();
            Phase phase = Phase.parse(step.phase()).orElseThrow();
            if (step.status() == StepStatus.RUNNING) {
                return new NextAction(Type.BUSY, phase, step.attempt(), step,
                        "Fase " + phase + " wordt uitgevoerd door " + step.performedBy());
            }
            return new NextAction(Type.AWAIT_APPROVAL, phase, step.attempt(), step,
                    "Fase " + phase + " wacht op goedkeuring");
        }

        Step last = steps.getLast();
        Phase phase = Phase.parse(last.phase()).orElseThrow();
        if (last.status() == StepStatus.APPROVED) {
            int at = pipeline.indexOf(phase);
            return (at >= 0 && at + 1 < pipeline.size() ? Optional.of(pipeline.get(at + 1)) : Optional.<Phase>empty())
                    .map(next -> new NextAction(Type.START, next, 1, last, "Fase " + phase + " is goedgekeurd; nu fase " + next))
                    .orElseGet(() -> new NextAction(Type.COMPLETE, null, 0, last, "Alle fasen zijn goedgekeurd"));
        }

        // REJECTED of FAILED: opnieuw proberen in dezelfde fase zolang er pogingen over zijn.
        long attempts = steps.stream().filter(s -> s.phase().equalsIgnoreCase(phase.name())).count();
        if (attempts < maxAttempts) {
            return new NextAction(Type.RETRY, phase, (int) attempts + 1, last,
                    "Fase " + phase + " was " + last.status() + "; poging " + (attempts + 1) + " van " + maxAttempts);
        }
        return new NextAction(Type.ESCALATE, phase, (int) attempts, last,
                "Fase " + phase + " is " + attempts + " keer niet geslaagd; een teamlid moet beslissen");
    }

    /**
     * Beslist per fase van de huidige stap van het plan wat er moet gebeuren. Bij een plan zonder parallelle fasen
     * geeft dit hetzelfde als {@link #decide}; bij een parallel plan kunnen er meerdere fasen tegelijk starten.
     */
    public List<NextAction> decideStage(List<Step> allSteps, int maxAttempts, Plan plan) {
        if (plan != null && !plan.confirmed()) {
            return List.of(new NextAction(Type.AWAIT_PLAN, null, 0, null,
                    "Voorstel voor parallel uitvoeren (" + plan.describe() + "): " + plan.reason()
                            + ". Bevestig met confirm_plan."));
        }
        if (plan == null || !plan.parallel()) {
            return List.of(plan == null ? decide(allSteps, maxAttempts) : decide(allSteps, maxAttempts, plan.phases()));
        }
        List<Step> steps = allSteps.stream()
                .filter(s -> Phase.parse(s.phase()).isPresent())
                .sorted(Comparator.comparing(Step::startedAt).thenComparing(Step::attempt))
                .toList();
        for (List<Phase> stage : plan.stages()) {
            List<NextAction> actions = stage.stream().map(phase -> decidePhase(steps, phase, maxAttempts))
                    .flatMap(Optional::stream).toList();
            if (!actions.isEmpty()) {
                return actions;
            }
        }
        Step last = steps.isEmpty() ? null : steps.getLast();
        return List.of(new NextAction(Type.COMPLETE, null, 0, last, "Alle fasen zijn goedgekeurd"));
    }

    /** Wat er met één fase moet gebeuren; leeg als de fase al is goedgekeurd. */
    private Optional<NextAction> decidePhase(List<Step> steps, Phase phase, int maxAttempts) {
        List<Step> own = steps.stream().filter(s -> s.phase().equalsIgnoreCase(phase.name())).toList();
        if (own.isEmpty()) {
            return Optional.of(new NextAction(Type.START, phase, 1, null, "Fase " + phase + " kan starten"));
        }
        Step last = own.getLast();
        return switch (last.status()) {
            case APPROVED -> Optional.empty();
            case RUNNING -> Optional.of(new NextAction(Type.BUSY, phase, last.attempt(), last,
                    "Fase " + phase + " wordt uitgevoerd door " + last.performedBy()));
            case WAITING_FOR_APPROVAL -> Optional.of(new NextAction(Type.AWAIT_APPROVAL, phase, last.attempt(), last,
                    "Fase " + phase + " wacht op goedkeuring"));
            default -> own.size() < maxAttempts
                    ? Optional.of(new NextAction(Type.RETRY, phase, own.size() + 1, last,
                    "Fase " + phase + " was " + last.status() + "; poging " + (own.size() + 1) + " van " + maxAttempts))
                    : Optional.of(new NextAction(Type.ESCALATE, phase, own.size(), last,
                    "Fase " + phase + " is " + own.size() + " keer niet geslaagd; een teamlid moet beslissen"));
        };
    }

    /** Het aantal pogingen dat een fase al kreeg. */
    public int attemptsIn(List<Step> steps, Phase phase) {
        return (int) steps.stream().filter(s -> s.phase().equalsIgnoreCase(phase.name())).count();
    }
}
