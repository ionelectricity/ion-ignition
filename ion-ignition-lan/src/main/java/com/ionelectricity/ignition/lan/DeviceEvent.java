package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * A system event other than a relay change: a power-up or a clock change. From the system event
 * log.
 *
 * @param index the record's index in the system event log
 * @param time when it happened
 * @param kind power_up, clock_changed, clock_synchronized or other
 * @param rawType the event type as the relay names it, such as "POWERUP"
 * @param clockBefore the relay's clock before the event, if the relay logged it
 * @param clockAfter the relay's clock after the event, if the relay logged it
 * @param cursor where {@link CircuitsClient#readEvents} resumes after this event, if it came from
 *     there
 */
public record DeviceEvent(
        long index,
        Instant time,
        DeviceEventKind kind,
        String rawType,
        Optional<Instant> clockBefore,
        Optional<Instant> clockAfter,
        Optional<EventCursor> cursor)
        implements RelayEvent {

    public DeviceEvent {
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(rawType, "rawType");
        Objects.requireNonNull(clockBefore, "clockBefore");
        Objects.requireNonNull(clockAfter, "clockAfter");
        Objects.requireNonNull(cursor, "cursor");
    }

    @Override
    public String type() {
        return "device_event";
    }

    @Override
    public EventLog log() {
        return EventLog.SYSTEM;
    }

    @Override
    public String toJson() {
        JsonObject out = new JsonObject();
        out.addProperty("type", type());
        out.addProperty("log", log().id());
        out.addProperty("index", index);
        out.addProperty("time", Json.time(time));
        out.addProperty("kind", kind.id());
        out.addProperty("raw_type", rawType);
        out.add("clock_before", Json.time(clockBefore));
        out.add("clock_after", Json.time(clockAfter));
        cursor.ifPresent(at -> out.add("cursor", at.json()));
        return Json.write(out);
    }
}
