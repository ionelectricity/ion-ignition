package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * A voltage event on one channel, from the power-quality log.
 *
 * @param index the record's index in the power-quality log
 * @param time when the event ended and the relay logged it
 * @param start when it started (time minus duration)
 * @param channel the channel's id
 * @param kind interruption, dip, swell, rapid_voltage_change or other
 * @param rawType the event type as the relay names it, such as "DIP"
 * @param duration seconds
 * @param voltage V: the residual voltage of a dip or an interruption, the peak of a swell, the
 *     largest change of a rapid voltage change
 * @param steadyStateChange V, the difference between the steady voltages before and after the event
 * @param cursor where {@link CircuitsClient#readEvents} resumes after this event, if it came from
 *     there
 */
public record PowerQualityEvent(
        long index,
        Instant time,
        Instant start,
        ChannelId channel,
        PowerQualityKind kind,
        String rawType,
        double duration,
        double voltage,
        double steadyStateChange,
        Optional<EventCursor> cursor)
        implements RelayEvent {

    public PowerQualityEvent {
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(rawType, "rawType");
        Objects.requireNonNull(cursor, "cursor");
    }

    @Override
    public String type() {
        return "power_quality_event";
    }

    @Override
    public EventLog log() {
        return EventLog.POWER_QUALITY;
    }

    @Override
    public String toJson() {
        JsonObject out = new JsonObject();
        out.addProperty("type", type());
        out.addProperty("log", log().id());
        out.addProperty("index", index);
        out.addProperty("time", Json.time(time));
        out.addProperty("start", Json.time(start));
        out.addProperty("channel", channel.id());
        out.addProperty("kind", kind.id());
        out.addProperty("raw_type", rawType);
        out.addProperty("duration", duration);
        out.addProperty("voltage", voltage);
        out.addProperty("steady_state_change", steadyStateChange);
        cursor.ifPresent(at -> out.add("cursor", at.json()));
        return Json.write(out);
    }
}
