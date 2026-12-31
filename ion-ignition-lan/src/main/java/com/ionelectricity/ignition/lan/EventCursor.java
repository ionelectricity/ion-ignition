package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;

/**
 * A position in the relay's two event logs: the index of the next record to read from each. Keep
 * the cursor of the last batch (or event) to carry on where you stopped, after a restart too.
 *
 * @param system the next record of the system event log
 * @param powerQuality the next record of the power-quality log
 */
public record EventCursor(long system, long powerQuality) {

    /** The oldest records the relay still keeps: up to 4096 system and 1024 power-quality events. */
    public static final EventCursor OLDEST = new EventCursor(0, 0);

    public EventCursor {
        if (system < 0 || powerQuality < 0) {
            throw new IllegalArgumentException(
                    "An event cursor holds record indexes, 0 or more, not " + system + " and " + powerQuality + ".");
        }
    }

    /** The position in one log. */
    public long get(EventLog log) {
        return log == EventLog.SYSTEM ? system : powerQuality;
    }

    /** As JSON: {@code {"system": 12, "power_quality": 3}}. */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("system", system);
        out.addProperty("power_quality", powerQuality);
        return out;
    }
}
