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
        List<Step> steps = allSteps.stream()
                .filter(s -> Phase.parse(s.phase()).isPresent())
                .sorted(Comparator.comparing(Step::startedAt).thenComparing(Step::attempt))
                .toList();

        Phase first = Phase.pipeline().getFirst();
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
            return phase.next()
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

    /** Het aantal pogingen dat een fase al kreeg. */
    public int attemptsIn(List<Step> steps, Phase phase) {
        return (int) steps.stream().filter(s -> s.phase().equalsIgnoreCase(phase.name())).count();
    }
}
