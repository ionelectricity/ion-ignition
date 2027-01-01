package com.ionelectricity.ignition.lan;

/**
 * The relay is still starting: it hasn't read its relays since it powered up. It was asked again a
 * few times; try again in a few seconds.
 */
public class DeviceNotReadyException extends DeviceBusyException {
    private static final long serialVersionUID = 1L;

    public DeviceNotReadyException(String message) {
        super(message);
    }
}
