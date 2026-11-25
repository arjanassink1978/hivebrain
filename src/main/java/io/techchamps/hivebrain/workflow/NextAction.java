package io.techchamps.hivebrain.workflow;

import io.techchamps.hivebrain.run.RunModels.Step;

/**
 * Wat er als volgende met een run moet gebeuren.
 *
 * @param type     soort actie
 * @param phase    de fase waar het om gaat; leeg bij COMPLETE
 * @param attempt  het nummer van de poging die zou beginnen (bij START en RETRY)
 * @param previous de stap waar deze actie op volgt, bijvoorbeeld de afgekeurde of mislukte stap
 * @param message  korte uitleg voor mensen
 */
public record NextAction(Type type, Phase phase, int attempt, Step previous, String message) {

    public enum Type {
        /** De eerste of een volgende fase kan beginnen. */
        START,
        /** Een stap loopt nog, bij iemand op een machine. */
        BUSY,
        /** Een stap is klaar en wacht op goedkeuring van een teamlid. */
        AWAIT_APPROVAL,
        /** Een stap is afgekeurd of mislukt en er is nog een poging over. */
        RETRY,
        /** Het maximum aantal pogingen is bereikt; een teamlid moet beslissen. */
        ESCALATE,
        /** Hivebrain stelde een uitvoeringsplan voor dat een teamlid nog moet bevestigen. */
        AWAIT_PLAN,
        /** Alle fasen zijn goedgekeurd. */
        COMPLETE
    }

    /** Of er nu iets uitgevoerd kan worden. */
    public boolean canExecute() {
        return type == Type.START || type == Type.RETRY;
    }
}
