package io.techchamps.hivebrain.run;

import io.techchamps.hivebrain.run.RunModels.Event;

/** Applicatie-event: er is een gebeurtenis in een run vastgelegd. De visualisatie luistert hiernaar. */
public record RunEventLogged(Event event) {
}
