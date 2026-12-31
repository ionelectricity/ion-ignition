package com.ionelectricity.ignition.lan;

/**
 * The relay can't be reached, didn't answer in time, or closed the connection. Often temporary: the
 * relay is off, on another network or restarting.
 */
public class DeviceConnectionException extends IonLanException {
    private static final long serialVersionUID = 1L;

    public DeviceConnectionException(String message) {
        super(message);
    }

    public DeviceConnectionException(String message, Throwable cause) {
        super(message, cause);
    }
}
