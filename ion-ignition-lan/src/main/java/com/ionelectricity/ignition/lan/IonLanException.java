package com.ionelectricity.ignition.lan;

/**
 * Base class of every error this client raises, so one {@code catch (IonLanException e)} catches
 * them all. It is unchecked, as ion-lan's errors are. Arguments that are plainly wrong (a null, a
 * mode {@link CircuitsClient#setMode} can't choose, a setting out of range) raise the JDK's
 * {@link IllegalArgumentException} or {@link NullPointerException} instead.
 */
public class IonLanException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public IonLanException(String message) {
        super(message);
    }

    public IonLanException(String message, Throwable cause) {
        super(message, cause);
    }
}
