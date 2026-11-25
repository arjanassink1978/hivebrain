package io.techchamps.hivebrain.common;

public class NotFoundException extends RuntimeException {

    public NotFoundException(String what, Object id) {
        super(what + " niet gevonden: " + id);
    }
}
