package com.ionelectricity.ignition.lan;

/**
 * HTTPS could not be set up: the relay's certificate isn't trusted, HTTPS was required of a relay
 * that serves plain HTTP, or a certificate or key file can't be loaded. Retrying won't help: a
 * setting has to change.
 */
public class TlsException extends IonLanException {
    private static final long serialVersionUID = 1L;

    public TlsException(String message) {
        super(message);
    }

    public TlsException(String message, Throwable cause) {
        super(message, cause);
    }
}
