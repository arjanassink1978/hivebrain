package io.techchamps.hivebrain.build;

import java.util.List;

/**
 * Uitkomst van een PIT-run.
 *
 * @param total     aantal levensvatbare mutanten
 * @param detected  gedood, time-out of crash (alles wat de tests opmerkten)
 * @param survivors mutanten die de tests niet opmerkten, inclusief die zonder dekking
 */
public record MutationReport(int total, int detected, List<Survivor> survivors) {

    public record Survivor(String className, String method, int line, String mutator, String description,
                           boolean noCoverage) {
    }

    /** Mutation score in procenten; 100 als er niets te muteren viel. */
    public double score() {
        return total == 0 ? 100.0 : 100.0 * detected / total;
    }

    /** Overlevers als tekst voor de mutation-agent. */
    public String survivorsAsText() {
        StringBuilder sb = new StringBuilder();
        for (Survivor s : survivors) {
            sb.append("- ").append(s.className()).append('.').append(s.method()).append(" regel ").append(s.line())
                    .append(": ").append(s.description()).append(" (").append(shortName(s.mutator())).append(')')
                    .append(s.noCoverage() ? " [geen test raakt deze regel]" : "").append('\n');
        }
        return sb.toString();
    }

    private static String shortName(String mutator) {
        return mutator.substring(mutator.lastIndexOf('.') + 1);
    }
}
