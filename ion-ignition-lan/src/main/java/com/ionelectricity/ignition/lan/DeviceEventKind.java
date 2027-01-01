package com.ionelectricity.ignition.lan;

/** What a {@link DeviceEvent} was. */
public enum DeviceEventKind {
    POWER_UP("power_up"),
    CLOCK_CHANGED("clock_changed"),
    CLOCK_SYNCHRONIZED("clock_synchronized"),
    /** An event type this client doesn't know; {@link DeviceEvent#rawType()} names it. */
    OTHER("other");

    private final String id;

    DeviceEventKind(String id) {
        this.id = id;
    }

    /** The id, such as {@code "power_up"}. */
    public String id() {
        return id;
    }

    /** The id, as {@link #id()}. */
    @Override
    public String toString() {
        return id;
    }
}
