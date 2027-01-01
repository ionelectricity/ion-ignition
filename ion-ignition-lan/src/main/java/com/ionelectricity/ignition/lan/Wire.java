package com.ionelectricity.ignition.lan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/**
 * The relay's LAN API: request paths and bodies, ported from ion-lan's {@code _wire.py}. When the
 * firmware's API changes, this class changes and code that uses the client doesn't.
 *
 * <p>The device names its channels and relay groups {@code channel_1} and {@code group_1}; the
 * client's ids are {@code channel1} and {@code group1} (ion-lan#7), translated here.
 */
final class Wire {
    private Wire() {}

    /** One request: its method, its path, and its JSON body or null. */
    record Request(String method, String path, String body) {}

    static final Request DEVICE_INFO = new Request("GET", "/api/deviceInfo", null);
    static final Request INFO_PAGE = new Request("POST", "/api/readInfo", "{\"page\":\"pageInfo\"}");
    static final Request LIVE_PAGE = new Request("POST", "/api/readInfo", "{\"page\":\"pageMData\"}");
    static final Request HARMONICS_PAGE = new Request("POST", "/api/readInfo", "{\"page\":\"pageFFTData\"}");
    // Which group each channel is in. Read only: grouping the channels is the installer's job.
    static final Request GROUP_MAP = new Request("GET", "/api/relays/groups", null);
    static final Request RELAYS = new Request("GET", "/api/relays", null);
    static final Request MODES = new Request("GET", "/api/relays/modes", null);

    static final Map<String, GroupId> GROUP_OF_KEY;

    static {
        Map<String, GroupId> keys = new HashMap<>();
        for (GroupId group : GroupId.values()) {
            keys.put(key(group), group);
        }
        GROUP_OF_KEY = Collections.unmodifiableMap(keys);
    }

    /** The device's key for a channel: channel1 is "channel_1". */
    static String key(ChannelId channel) {
        return channel.id().replace("channel", "channel_");
    }

    /** The device's key for a group: group1 is "group_1". */
    static String key(GroupId group) {
        return group.id().replace("group", "group_");
    }

    /** Switch groups on (true) or off (false), in id order. The relay answers 202 and carries it out. */
    static Request switchGroups(Map<GroupId, Boolean> states) {
        JsonObject desired = new JsonObject();
        new EnumMap<>(states).forEach((group, on) -> desired.addProperty(key(group), on));
        JsonObject body = new JsonObject();
        body.add("desired", desired);
        return new Request("PATCH", "/api/relays", Json.write(body));
    }

    /** Give groups a mode: schedule, manual_override or managed, in id order. The relay answers 202. */
    static Request setModes(Map<GroupId, RelayMode> modes) {
        JsonObject body = new JsonObject();
        new EnumMap<>(modes).forEach((group, mode) -> body.addProperty(key(group), mode.id()));
        return new Request("PATCH", "/api/relays/modes", Json.write(body));
    }

    /** One record of an event log. */
    static Request readRecord(EventLog log, long index) {
        JsonObject body = new JsonObject();
        body.addProperty("fn", log.file);
        body.addProperty("index", index);
        body.addProperty("addr", 1);
        return new Request("POST", "/api/readFile", Json.write(body));
    }

    /**
     * What a device error on readRecord() means: "damaged" when the record failed its checksum
     * (reading it again won't help), "unanswered" when the relay's measuring chip, which keeps the
     * logs, didn't answer (try again later), null for anything else.
     */
    static String recordFault(DeviceException error) {
        if (!"ERROR".equals(error.reportedCode())) {
            return null;
        }
        return "DATA ERROR".equals(error.reportedMessage()) ? "damaged" : "unanswered";
    }

    /** The relay's reason when it refused a command in the group's present state (409), else null. */
    static String refusal(DeviceException error) {
        if (error.status() != 409) {
            return null;
        }
        return error.reportedMessage() != null ? error.reportedMessage() : "the relay refused the change";
    }

    /** Records written to each event log so far, from the info page. */
    static Map<EventLog, Long> recordCounts(JsonElement pageInfo) {
        JsonElement counts = pageInfo != null && pageInfo.isJsonObject() ? pageInfo.getAsJsonObject().get("index") : null;
        EnumMap<EventLog, Long> found = new EnumMap<>(EventLog.class);
        for (EventLog log : EventLog.values()) {
            long count = 0;
            if (counts != null && counts.isJsonArray()) {
                JsonArray list = counts.getAsJsonArray();
                JsonElement value = list.size() > log.countIndex ? list.get(log.countIndex) : null;
                // A whole JSON number, as ion-lan takes it: 5, not 5.0 or a string.
                if (Decode.isNumber(value) && value.getAsString().matches("\\d+")) {
                    try {
                        count = Long.parseLong(value.getAsString());
                    } catch (NumberFormatException e) {
                        // more digits than a long holds: no count the relay could have
                    }
                }
            }
            found.put(log, count);
        }
        return found;
    }
}
