package com.ionelectricity.ignition.lan;

/** The relay refused the passcode or the client certificate, or needs one it didn't get. */
public class AuthenticationException extends IonLanException {
    private static final long serialVersionUID = 1L;

    public AuthenticationException(String message) {
        super(message);
    }

    public AuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}
