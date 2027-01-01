package com.ionelectricity.ignition.lan;

/** Whether the client speaks HTTPS or plain HTTP to the relay. */
public enum HttpsMode {
    /**
     * HTTPS, or plain HTTP when nothing answers on the HTTPS port. The first request finds out, and
     * the client keeps the answer. A certificate that isn't trusted is an error, never a reason to
     * fall back to plain HTTP.
     */
    AUTO,
    /** HTTPS only: never falls back to plain HTTP. */
    ON,
    /** Plain HTTP only. */
    OFF
}
