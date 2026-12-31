package com.ionelectricity.ignition.lan;

/** The relay has no data for this request yet. */
public class NoDataException extends IonLanException {
    private static final long serialVersionUID = 1L;

    public NoDataException(String message) {
        super(message);
    }
}
