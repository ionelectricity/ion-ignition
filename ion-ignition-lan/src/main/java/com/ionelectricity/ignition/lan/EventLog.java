package com.ionelectricity.ignition.lan;

/** The relay keeps two event logs: system events and power-quality events. */
public enum EventLog {
    /** Relay changes, power-ups and clock changes: up to 4096 records. */
    SYSTEM("system", "EVENTS", "logevents", 7, 4096, "system event log"),
    /** Voltage events on each channel: up to 1024 records. */
    POWER_QUALITY("power_quality", "EVEPQI", "logevepqi", 6, 1024, "power-quality log");

    private final String id;
    final String file; // the log's name in the relay's readFile request
    final String recordKey; // the key of a record in the answer
    final int countIndex; // where the info page counts the records written to it since the relay was made
    final long size; // records it keeps before the oldest is overwritten
    final String description;

    EventLog(String id, String file, String recordKey, int countIndex, long size, String description) {
        this.id = id;
        this.file = file;
        this.recordKey = recordKey;
        this.countIndex = countIndex;
        this.size = size;
        this.description = description;
    }

    /** The id, {@code "system"} or {@code "power_quality"}, as in an event's JSON. */
    public String id() {
        return id;
    }

    /** The id, as {@link #id()}. */
    @Override
    public String toString() {
        return id;
    }
}
