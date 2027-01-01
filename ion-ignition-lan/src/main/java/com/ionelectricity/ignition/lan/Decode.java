package com.ionelectricity.ignition.lan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Device answers to models: pure functions without I/O, ported from ion-lan's {@code _decode.py}.
 * The shared fixtures in ion-lan-simulator's {@code fixtures/} folder pin down what each one returns,
 * for the Python, JavaScript and Go drivers and for this client alike.
 */
final class Decode {
    private Decode() {}

    // The relay lists its channels in id order: the live page's rows, the spectrum pages fft_v0 to
    // fft_v3, the bytes of a relay change and the power-quality log's channels 0 to 3.
    static final ChannelId[] CHANNELS = ChannelId.values();
    static final int SPECTRUM = 51; // the DC component, then harmonics 1 to 50
    private static final long LATEST_MS = 32503680000000L; // 3000-01-01: later values are not clock readings
    private static final Set<String> STALE = Set.of("old", "very_old");
    private static final RelayMode[] CAUSED = {RelayMode.MANAGED, RelayMode.FAULT}; // "fault_overvoltage"
    private static final Map<String, DeviceEventKind> DEVICE_EVENTS = Map.of(
            "POWERUP", DeviceEventKind.POWER_UP,
            "TIMECHANGED", DeviceEventKind.CLOCK_CHANGED,
            "SYNCHRONIZED", DeviceEventKind.CLOCK_SYNCHRONIZED);
    private static final Map<String, PowerQualityKind> PQ_EVENTS = Map.of(
            "INTERRUPT", PowerQualityKind.INTERRUPTION,
            "DIP", PowerQualityKind.DIP,
            "SWELL", PowerQualityKind.SWELL,
            "RVC", PowerQualityKind.RAPID_VOLTAGE_CHANGE);
    private static final Map<String, String> INTERFACES = Map.of("eth", "ethernet", "wifi", "wifi");

    /** A group's mode, its cause and the mode a change is on its way to. */
    record GroupMode(RelayMode mode, Optional<String> cause, Optional<RelayMode> pending) {}

    /** The reported state of each group, and the state a command is moving it to (only where one is). */
    record States(Map<GroupId, Boolean> reported, Map<GroupId, Boolean> desired) {}

    // Answers

    /**
     * The JSON value a device answered, or the error its answer means. The relay answers 202 to a
     * command it has still to carry out, 503 while it starts, and 400 or 409 to a command it can't
     * take; those errors carry a reason, {"error": "group_3 has no channels"}.
     */
    static JsonElement parseAnswer(int status, byte[] body, String path) {
        String text = new String(body, StandardCharsets.UTF_8);
        boolean empty = text.isBlank();
        JsonElement data = empty ? null : Json.parse(text);
        boolean valid = empty || data != null;
        if (data != null && data.isJsonNull()) {
            data = null;
        }
        if (status == 200 || status == 202) {
            if (!valid || data == null) {
                throw new DeviceException("The device's answer to " + path + " is not valid JSON.");
            }
            return data;
        }
        if (status == 401) {
            throw new AuthenticationException("The device refused the request: wrong or missing passcode.");
        }
        JsonElement error = data != null && data.isJsonObject() ? data.getAsJsonObject().get("error") : null;
        String code = error != null && error.isJsonObject() ? string(error.getAsJsonObject().get("code")) : null;
        if ("BUSY".equals(code)) {
            throw new DeviceBusyException("The device is busy with another request.");
        }
        if ("NO_DATA".equals(code)) {
            throw new NoDataException("The device has no data for this request.");
        }
        if (status == 503) {
            throw new DeviceNotReadyException("The relay is still starting: it hasn't read its relays yet.");
        }
        if (status >= 300 && status < 400) {
            throw new DeviceException("The device redirected " + path
                    + ": it doesn't seem to be the kind of device this client is for.");
        }
        if (status == 404 || status == 405) {
            throw new DeviceException(
                    "The device doesn't support " + path + ". Its firmware may not match this client.");
        }
        // The relay's group routes give their reason as a string.
        String message = error != null && error.isJsonObject()
                ? string(error.getAsJsonObject().get("message"))
                : string(error);
        if (message != null && message.isEmpty()) {
            message = null;
        }
        String detail = message != null ? ": " + message : " (HTTP status " + status + ")";
        throw new DeviceException("The device answered " + path + " with an error" + detail + ".", code, message, status);
    }

    // Identity

    /** The relay's identity, from its device-info answer and its info page. */
    static RelayInfo relayInfo(JsonElement deviceInfo, JsonElement pageInfo) {
        if (deviceInfo == null || !deviceInfo.isJsonObject()) {
            throw new DeviceException("The device's info doesn't look like an iON Circuits relay's.");
        }
        if (pageInfo == null || !pageInfo.isJsonObject()) {
            throw new DeviceException("The device's info page doesn't look like an iON Circuits relay's.");
        }
        JsonObject device = deviceInfo.getAsJsonObject();
        JsonObject page = pageInfo.getAsJsonObject();
        List<String> interfaces = new ArrayList<>();
        JsonElement listed = device.get("interfaces");
        if (listed != null && listed.isJsonArray()) {
            for (JsonElement item : listed.getAsJsonArray()) {
                String name = string(item);
                if (name != null) {
                    interfaces.add(INTERFACES.getOrDefault(name, name));
                }
            }
        }
        String controller = version(device, "ctrlVersion");
        if (controller.isEmpty()) {
            controller = text(page, "versao");
        }
        if (controller.isEmpty()) {
            controller = text(object(page.get("_meta")), "fwVersion");
        }
        JsonElement auth = device.get("authEnabled");
        return new RelayInfo(
                text(page, "serial_number"),
                version(device, "fwVersion"),
                controller,
                interfaces,
                auth != null && auth.isJsonPrimitive() && auth.getAsJsonPrimitive().isBoolean() && auth.getAsBoolean(),
                Optional.ofNullable(iso(page.get("clock"))));
    }

    // Groups

    /** The group of each channel, in channel order, from the relay's group map: {"channel_1": "group_1", ...}. */
    static Map<ChannelId, GroupId> groupMap(JsonElement answer) {
        if (answer == null || !answer.isJsonObject()) {
            throw new DeviceException("The relay's group map is not an object.");
        }
        JsonObject map = answer.getAsJsonObject();
        EnumMap<ChannelId, GroupId> found = new EnumMap<>(ChannelId.class);
        for (ChannelId channel : CHANNELS) {
            JsonElement value = map.get(Wire.key(channel));
            String name = string(value);
            GroupId group = name == null ? null : Wire.GROUP_OF_KEY.get(name);
            if (group == null) {
                throw new DeviceException("The relay's group map has no valid group for " + channel + ": "
                        + shown(value) + ".");
            }
            found.put(channel, group);
        }
        return Collections.unmodifiableMap(found);
    }

    /** {"group_1": value, ...} as {GROUP1: value, ...}, in group order, leaving out keys that aren't groups. */
    private static EnumMap<GroupId, JsonElement> byGroup(JsonElement answer, String what) {
        if (answer == null || !answer.isJsonObject()) {
            throw new DeviceException("The relay's " + what + " are not an object.");
        }
        JsonObject object = answer.getAsJsonObject();
        EnumMap<GroupId, JsonElement> found = new EnumMap<>(GroupId.class);
        for (GroupId group : GroupId.values()) {
            JsonElement value = object.get(Wire.key(group));
            if (object.has(Wire.key(group))) {
                found.put(group, value);
            }
        }
        return found;
    }

    /**
     * The reported and the desired state of each group, from the relays' answer: {"desired":
     * {"group_1": null}, "reported": {"group_1": true}}.
     */
    static States relayStates(JsonElement relays) {
        if (relays == null || !relays.isJsonObject()) {
            throw new DeviceException("The relay's states are not an object.");
        }
        JsonObject answer = relays.getAsJsonObject();
        EnumMap<GroupId, JsonElement> reported = byGroup(answer.get("reported"), "reported states");
        JsonElement desiredAnswer = answer.get("desired");
        EnumMap<GroupId, JsonElement> desired = isNullish(desiredAnswer)
                ? new EnumMap<>(GroupId.class) // null: no command pending
                : byGroup(desiredAnswer, "desired states");
        EnumMap<GroupId, Boolean> states = new EnumMap<>(GroupId.class);
        reported.forEach((group, value) -> {
            if (!isBoolean(value)) {
                throw new DeviceException("The relay reports " + shown(value) + " for " + group
                        + ", not true or false.");
            }
            states.put(group, value.getAsBoolean());
        });
        EnumMap<GroupId, Boolean> commanded = new EnumMap<>(GroupId.class);
        desired.forEach((group, value) -> {
            if (isBoolean(value)) {
                commanded.put(group, value.getAsBoolean());
            }
        });
        return new States(Collections.unmodifiableMap(states), Collections.unmodifiableMap(commanded));
    }

    /** Python's {@code x or {}}: null, false, 0, "", [] and {} are all nothing. */
    private static boolean isNullish(JsonElement value) {
        if (value == null || value.isJsonNull()) {
            return true;
        }
        if (value.isJsonObject()) {
            return value.getAsJsonObject().size() == 0;
        }
        if (value.isJsonArray()) {
            return value.getAsJsonArray().size() == 0;
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            return !primitive.getAsBoolean();
        }
        if (primitive.isNumber()) {
            return primitive.getAsDouble() == 0;
        }
        return primitive.getAsString().isEmpty();
    }

    /**
     * A mode as the relay names it, such as "fault_overvoltage", as a mode and its cause. A name this
     * client doesn't know reads as UNKNOWN.
     */
    static GroupMode parseMode(JsonElement name) {
        String text = string(name);
        if (text == null) {
            return new GroupMode(RelayMode.UNKNOWN, Optional.empty(), Optional.empty());
        }
        for (RelayMode mode : RelayMode.values()) {
            if (mode.id().equals(text)) {
                return new GroupMode(mode, Optional.empty(), Optional.empty());
            }
        }
        for (RelayMode caused : CAUSED) {
            String prefix = caused.id() + "_";
            if (text.startsWith(prefix) && text.length() > prefix.length()) {
                return new GroupMode(caused, Optional.of(text.substring(prefix.length())), Optional.empty());
            }
        }
        return new GroupMode(RelayMode.UNKNOWN, Optional.empty(), Optional.empty());
    }

    /**
     * Each group's mode, its cause and the mode a change is on its way to, from the modes' answer:
     * {"group_1": {"reported": "managed_demandcontrol", "desired": null}}.
     */
    static Map<GroupId, GroupMode> groupModes(JsonElement modes) {
        EnumMap<GroupId, GroupMode> found = new EnumMap<>(GroupId.class);
        byGroup(modes, "modes").forEach((group, value) -> {
            JsonObject status = object(value);
            GroupMode reported = parseMode(status.get("reported"));
            JsonElement desired = status.get("desired");
            Optional<RelayMode> pending = desired == null || desired.isJsonNull()
                    ? Optional.empty()
                    : Optional.of(parseMode(desired).mode());
            found.put(group, new GroupMode(reported.mode(), reported.cause(), pending));
        });
        return found;
    }

    /**
     * The relay's groups by id, from the group of each channel (groupMap()), the relays' answer and
     * the modes' answer. Read one after the other, they can disagree while an installer regroups the
     * channels: then only the groups the map and the relays' answer share are given.
     */
    static Map<GroupId, RelayGroup> relayGroups(Map<ChannelId, GroupId> groups, JsonElement relays, JsonElement modes) {
        States states = relayStates(relays);
        Map<GroupId, GroupMode> known = groupModes(modes);
        EnumMap<GroupId, RelayGroup> found = new EnumMap<>(GroupId.class);
        for (GroupId group : GroupId.values()) {
            List<ChannelId> channels = new ArrayList<>();
            groups.forEach((channel, of) -> {
                if (of == group) {
                    channels.add(channel);
                }
            });
            if (channels.isEmpty() || !states.reported().containsKey(group)) {
                continue;
            }
            GroupMode mode = known.getOrDefault(group,
                    new GroupMode(RelayMode.UNKNOWN, Optional.empty(), Optional.empty()));
            found.put(group, new RelayGroup(group, channels, states.reported().get(group),
                    Optional.ofNullable(states.desired().get(group)), mode.mode(), mode.cause(), mode.pending()));
        }
        return Collections.unmodifiableMap(found);
    }

    /**
     * Whether the relays' and the modes' answers name the groups of the map. They don't after an
     * installer regroups the channels, until the map is read again.
     */
    static boolean answersAgree(Map<ChannelId, GroupId> groups, JsonElement relays, JsonElement modes) {
        Set<GroupId> existing = EnumSet.noneOf(GroupId.class);
        existing.addAll(groups.values());
        try {
            JsonElement reported = relays != null && relays.isJsonObject() ? relays.getAsJsonObject().get("reported") : null;
            return byGroup(reported, "reported states").keySet().equals(existing)
                    && byGroup(modes, "modes").keySet().equals(existing);
        } catch (DeviceException e) {
            return true; // an answer the decoding will refuse anyway
        }
    }

    // Readings

    private static ChannelReading channel(ChannelId channel, JsonElement data, GroupId group) {
        if (data == null || !data.isJsonObject()) {
            throw new DeviceException("The device's reading of " + channel + " is not an object.");
        }
        JsonObject row = data.getAsJsonObject();
        String where = "reading of " + channel;
        return new ChannelReading(
                channel,
                group,
                // Bit 0 is the relay (1 = closed); bits 1 to 7 carry the measuring chip's mode and its cause.
                (integer(row, "relay", where) & 1) == 1,
                number(row, "vrms", where),
                number(row, "irms", where),
                number(row, "pactive", where),
                number(row, "papparent", where),
                number(row, "pfactor", where),
                number(row, "freq", where),
                number(row, "eap", where),
                number(row, "eam", where),
                number(row, "vthds", where),
                number(row, "ithds", where));
    }

    /**
     * A relay reading, from the live-data page, the group of each channel (groupMap()), the relays'
     * answer and the modes' answer.
     */
    static RelayReading relayReading(JsonElement page, Map<ChannelId, GroupId> groups, JsonElement relays, JsonElement modes) {
        JsonElement rows = page != null && page.isJsonObject() ? page.getAsJsonObject().get("m_data") : null;
        if (rows == null || !rows.isJsonArray() || rows.getAsJsonArray().size() < CHANNELS.length) {
            throw new DeviceException("The device's live data doesn't have four channels.");
        }
        JsonArray list = rows.getAsJsonArray();
        JsonObject meta = object(page.getAsJsonObject().get("_meta"));
        EnumMap<ChannelId, ChannelReading> channels = new EnumMap<>(ChannelId.class);
        for (int n = 0; n < CHANNELS.length; n++) {
            channels.put(CHANNELS[n], channel(CHANNELS[n], list.get(n), groups.get(CHANNELS[n])));
        }
        double power = 0;
        double imported = 0;
        double exported = 0;
        for (ChannelReading reading : channels.values()) { // summed in id order, as ion-lan sums them
            power += reading.activePower();
            imported += reading.energyImported();
            exported += reading.energyExported();
        }
        Instant time = fromMs(integer(list.get(0).getAsJsonObject(), "time", "reading of " + CHANNELS[0]));
        String state = string(meta.get("dataState"));
        return new RelayReading(time, state != null && STALE.contains(state), channels,
                relayGroups(groups, relays, modes), power, imported, exported);
    }

    private static List<Double> spectrum(JsonObject page, String key, String where) {
        JsonElement values = page.get(key);
        if (values == null || !values.isJsonArray() || values.getAsJsonArray().size() != SPECTRUM) {
            throw new DeviceException("The device's " + where + " isn't a list of " + SPECTRUM + " numbers.");
        }
        List<Double> found = new ArrayList<>(SPECTRUM);
        for (JsonElement value : values.getAsJsonArray()) {
            if (!isNumber(value)) {
                throw new DeviceException("The device's " + where + " isn't a list of " + SPECTRUM + " numbers.");
            }
            // The relay keeps each value as an unsigned 16-bit number but prints it as a signed one,
            // so a value of 1 or more arrives 2 too low, as a negative number.
            double v = value.getAsDouble();
            found.add(v < 0 ? v + 2 : v);
        }
        return found;
    }

    /** The harmonics of each channel, from the spectrum page. */
    static RelayHarmonics relayHarmonics(JsonElement answer) {
        if (answer == null || !answer.isJsonObject()) {
            throw new DeviceException("The device's harmonics are not an object.");
        }
        JsonObject page = answer.getAsJsonObject();
        EnumMap<ChannelId, ChannelHarmonics> channels = new EnumMap<>(ChannelId.class);
        for (int n = 0; n < CHANNELS.length; n++) {
            ChannelId channel = CHANNELS[n];
            channels.put(channel, new ChannelHarmonics(channel,
                    spectrum(page, "fft_v" + n, "voltage spectrum of " + channel),
                    spectrum(page, "fft_i" + n, "current spectrum of " + channel)));
        }
        String state = string(object(page.get("_meta")).get("dataState"));
        return new RelayHarmonics(state != null && STALE.contains(state), channels);
    }

    // Events

    /**
     * A clock as the system log stores it, in UTC: year (2 bytes), month, day, weekday, hour, minute,
     * second.
     */
    private static Instant clockBytes(byte[] raw) {
        if (raw.length < 8) {
            return null;
        }
        int year = (raw[0] & 0xFF) << 8 | raw[1] & 0xFF;
        if (year < 1 || year > 9999) { // the years Python's datetime takes, so both drivers agree
            return null;
        }
        try {
            return LocalDateTime.of(year, raw[2] & 0xFF, raw[3] & 0xFF, raw[5] & 0xFF, raw[6] & 0xFF, raw[7] & 0xFF)
                    .toInstant(ZoneOffset.UTC);
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** A time as the system log stores it: milliseconds since 1970, little-endian. */
    private static Instant msBytes(byte[] raw) {
        if (raw.length < 8) {
            return null;
        }
        long ms = 0;
        for (int i = 7; i >= 0; i--) {
            ms = ms << 8 | raw[i] & 0xFF;
        }
        return ms > 0 && ms < LATEST_MS ? fromMs(ms) : null; // a negative long is an unsigned one of 2^63 or more
    }

    /** Each channel's relay, from the four relay codes of a relay change: bit 0 set means on. */
    private static Map<ChannelId, Boolean> relays(byte[] raw) {
        if (raw.length < CHANNELS.length) {
            return null;
        }
        EnumMap<ChannelId, Boolean> found = new EnumMap<>(ChannelId.class);
        for (int n = 0; n < CHANNELS.length; n++) {
            found.put(CHANNELS[n], (raw[n] & 1) == 1);
        }
        return found;
    }

    private static JsonObject record(JsonElement answer, String key) {
        JsonElement record = answer != null && answer.isJsonObject() ? answer.getAsJsonObject().get(key) : null;
        if (record == null || !record.isJsonObject()) {
            throw new DeviceException("The device's event record has no '" + key + "'.");
        }
        return record.getAsJsonObject();
    }

    /** An event from the system log: a relay change, a power-up or a clock change. */
    static RelayEvent systemEvent(JsonElement answer) {
        JsonObject data = record(answer, EventLog.SYSTEM.recordKey);
        long index = integer(data, "index", "event record");
        Instant time = fromMs(integer(data, "utc", "event record"));
        String rawType = text(data, "type");
        byte[] old = hex(data.get("oldvalue"));
        byte[] fresh = hex(data.get("newvalue"));
        if (rawType.equals("RELAYCHANGED")) {
            Map<ChannelId, Boolean> before = relays(old);
            Map<ChannelId, Boolean> after = relays(fresh);
            if (before != null && after != null) {
                List<RelayChange> changes = new ArrayList<>();
                after.forEach((channel, on) -> {
                    if (!on.equals(before.get(channel))) {
                        changes.add(new RelayChange(channel, on));
                    }
                });
                return new RelayChanged(index, time, before, after, changes, Optional.empty());
            }
        }
        DeviceEventKind kind = DEVICE_EVENTS.getOrDefault(rawType, DeviceEventKind.OTHER);
        boolean known = kind != DeviceEventKind.OTHER; // the values of other events have no known layout
        return new DeviceEvent(index, time, kind, rawType,
                Optional.ofNullable(known ? clockBytes(old) : null),
                Optional.ofNullable(known ? msBytes(fresh) : null),
                Optional.empty());
    }

    /** An event from the power-quality log. */
    static PowerQualityEvent powerQualityEvent(JsonElement answer) {
        JsonObject data = record(answer, EventLog.POWER_QUALITY.recordKey);
        String where = "power-quality record";
        Instant time = fromMs(integer(data, "utc", where));
        long durationMs = integer(data, "duration", where);
        String rawType = text(data, "type");
        long position = integer(data, "channel", where); // the log counts channels from 0
        if (position < 0 || position >= CHANNELS.length) {
            throw new DeviceException("The device's " + where + " has " + position + " for 'channel', not 0 to "
                    + (CHANNELS.length - 1) + ".");
        }
        return new PowerQualityEvent(
                integer(data, "index", where),
                time,
                time.minusMillis(durationMs),
                CHANNELS[(int) position],
                PQ_EVENTS.getOrDefault(rawType, PowerQualityKind.OTHER),
                rawType,
                durationMs / 1000.0,
                number(data, "value", where),
                number(data, "dvss", where),
                Optional.empty());
    }

    /** An event record from either log. */
    static RelayEvent relayEvent(EventLog log, JsonElement answer) {
        return log == EventLog.SYSTEM ? systemEvent(answer) : powerQualityEvent(answer);
    }

    // Values

    /** A time from milliseconds since 1970. */
    static Instant fromMs(long ms) {
        if (!(-LATEST_MS < ms && ms < LATEST_MS)) {
            throw new DeviceException("The device sent a time out of range: " + ms + " ms.");
        }
        return Instant.ofEpochMilli(ms);
    }

    /** A JSON number, not a boolean or a string; and not NaN or infinite. */
    static boolean isNumber(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            return false;
        }
        double number = value.getAsDouble();
        return !Double.isNaN(number) && !Double.isInfinite(number);
    }

    private static boolean isBoolean(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
    }

    static double number(JsonObject data, String key, String where) {
        JsonElement value = data.get(key);
        if (!isNumber(value)) {
            throw new DeviceException("The device's " + where + " has no number for '" + key + "'.");
        }
        return value.getAsDouble();
    }

    static long integer(JsonObject data, String key, String where) {
        double value = number(data, key, where);
        if (value != Math.rint(value) || Math.abs(value) >= 0x1p63) {
            throw new DeviceException("The device's " + where + " has " + data.get(key) + " for '" + key
                    + "', not a whole number.");
        }
        return (long) value;
    }

    /** A JSON string's value, or null for anything else. */
    static String string(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString()
                : null;
    }

    private static String text(JsonObject data, String key) {
        String value = string(data.get(key));
        return value == null ? "" : value.strip();
    }

    private static String version(JsonObject data, String key) {
        String text = text(data, key);
        return text.equalsIgnoreCase("unknown") ? "" : text; // what the relay says before it has read the chip
    }

    private static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    /** A value as ion-lan's messages show it: strings quoted, null as null. */
    private static String shown(JsonElement value) {
        if (value == null || value.isJsonNull()) {
            return "null";
        }
        String text = string(value);
        return text != null ? "'" + text + "'" : value.toString();
    }

    /** Hex digits as bytes, as Python's bytes.fromhex reads them (whitespace between bytes); empty if invalid. */
    static byte[] hex(JsonElement value) {
        String text = string(value);
        if (text == null) {
            return new byte[0];
        }
        byte[] out = new byte[text.length() / 2];
        int count = 0;
        int i = 0;
        while (i < text.length()) {
            if (Character.isWhitespace(text.charAt(i)) && text.charAt(i) < 128) {
                i++;
                continue;
            }
            if (i + 1 >= text.length()) {
                return new byte[0];
            }
            int high = Character.digit(text.charAt(i), 16);
            int low = Character.digit(text.charAt(i + 1), 16);
            if (high < 0 || low < 0 || text.charAt(i) > 127 || text.charAt(i + 1) > 127) {
                return new byte[0];
            }
            out[count++] = (byte) (high << 4 | low);
            i += 2;
        }
        byte[] exact = new byte[count];
        System.arraycopy(out, 0, exact, 0, count);
        return exact;
    }

    /** A time the device wrote as ISO 8601, or null if it isn't one. Without an offset it is UTC. */
    static Instant iso(JsonElement value) {
        String text = string(value);
        if (text == null) {
            return null;
        }
        text = text.replace(' ', 'T');
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            // no offset, or not a time at all
        }
        try {
            return LocalDateTime.parse(text).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            // a date alone, or not a time at all
        }
        try {
            return LocalDate.parse(text).atStartOfDay().toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
