package com.ionelectricity.ignition.lan;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One or more relays switched, for any reason: a command, the schedule, demand management or a
 * protection. From the system event log.
 *
 * @param index the record's index in the system event log
 * @param time when the relays switched
 * @param before each channel's relay before, by channel id (true is on): all four (read-only)
 * @param after each channel's relay after, by channel id (read-only)
 * @param changes the channels that switched, with their new state, in id order
 * @param cursor where {@link CircuitsClient#readEvents} resumes after this event, if it came from
 *     there
 */
public record RelayChanged(
        long index,
        Instant time,
        Map<ChannelId, Boolean> before,
        Map<ChannelId, Boolean> after,
        List<RelayChange> changes,
        Optional<EventCursor> cursor)
        implements RelayEvent {

    public RelayChanged {
        Objects.requireNonNull(time, "time");
        before = Ids.allChannels(before, "before");
        after = Ids.allChannels(after, "after");
        changes = List.copyOf(changes);
        Objects.requireNonNull(cursor, "cursor");
    }

    @Override
    public String type() {
        return "relay_changed";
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
        out.add("before", Json.byId(before, JsonPrimitive::new));
        out.add("after", Json.byId(after, JsonPrimitive::new));
        JsonArray changed = new JsonArray();
        changes.forEach(change -> changed.add(change.json()));
        out.add("changes", changed);
        cursor.ifPresent(at -> out.add("cursor", at.json()));
        return Json.write(out);
    }
}
