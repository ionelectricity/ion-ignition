package com.ionelectricity.ignition.lan;

/** Voltage events, named as in IEC 61000-4-30. */
public enum PowerQualityKind {
    INTERRUPTION("interruption"),
    DIP("dip"),
    SWELL("swell"),
    RAPID_VOLTAGE_CHANGE("rapid_voltage_change"),
    /** An event type this client doesn't know; {@link PowerQualityEvent#rawType()} names it. */
    OTHER("other");

    private final String id;

    PowerQualityKind(String id) {
        this.id = id;
    }

    /** The id, such as {@code "dip"}. */
    public String id() {
        return id;
    }

    /** The id, as {@link #id()}. */
    @Override
    public String toString() {
        return id;
    }
}
