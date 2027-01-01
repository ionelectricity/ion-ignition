package com.ionelectricity.ignition.lan;

/** The relay was still busy after a few retries. Try again later. */
public class DeviceBusyException extends IonLanException {
    private static final long serialVersionUID = 1L;

    public DeviceBusyException(String message) {
        super(message);
    }

    public DeviceBusyException(String message, Throwable cause) {
        super(message, cause);
    }
}
