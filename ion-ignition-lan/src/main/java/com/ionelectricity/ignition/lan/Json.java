package com.ionelectricity.ignition.lan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * JSON in and out, with Gson 2.8.9 or newer. Strict parsing, as Python's json module parses, and
 * output with nulls kept, as ion-lan's to_dict() writes them.
 */
final class Json {
    private Json() {}

    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private static final TypeAdapter<JsonElement> ELEMENTS = GSON.getAdapter(JsonElement.class);
    // ion-lan's isoformat(): UTC with milliseconds, as JavaScript writes times.
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    // The relay's answers nest four levels deep; Gson's parser recurses once per level.
    private static final int MAX_DEPTH = 64;

    /** The JSON value in {@code text}, or null when it isn't valid JSON (one value, strictly). */
    static JsonElement parse(String text) {
        if (depth(text) > MAX_DEPTH) {
            return null;
        }
        try {
            JsonReader reader = new JsonReader(new StringReader(text));
            reader.setLenient(false);
            JsonElement value = ELEMENTS.read(reader);
            return reader.peek() == JsonToken.END_DOCUMENT ? value : null;
        } catch (IOException | RuntimeException e) { // Gson reports malformed JSON with both
            return null;
        }
    }

    /** How deep arrays and objects nest in JSON text, strings left out. */
    private static int depth(String text) {
        int depth = 0;
        int deepest = 0;
        boolean string = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (string) {
                if (c == '\\') {
                    i++; // the escaped character
                } else if (c == '"') {
                    string = false;
                }
            } else if (c == '"') {
                string = true;
            } else if (c == '[' || c == '{') {
                deepest = Math.max(deepest, ++depth);
            } else if (c == ']' || c == '}') {
                depth--;
            }
        }
        return deepest;
    }

    static String write(JsonElement value) {
        return GSON.toJson(value);
    }

    static String time(Instant time) {
        return TIME.format(time);
    }

    static JsonElement time(Optional<Instant> time) {
        return time.<JsonElement>map(t -> new JsonPrimitive(time(t))).orElse(JsonNull.INSTANCE);
    }

    static JsonElement text(Optional<String> text) {
        return text.<JsonElement>map(JsonPrimitive::new).orElse(JsonNull.INSTANCE);
    }

    static JsonArray strings(Collection<?> items) {
        JsonArray array = new JsonArray();
        items.forEach(item -> array.add(item.toString()));
        return array;
    }

    static JsonArray numbers(Collection<Double> items) {
        JsonArray array = new JsonArray();
        items.forEach(array::add);
        return array;
    }

    /** An object keyed by id, in id order. */
    static <K extends Enum<K>, V> JsonObject byId(Map<K, V> items, Function<V, JsonElement> write) {
        JsonObject object = new JsonObject();
        items.forEach((key, value) -> object.add(key.toString(), write.apply(value)));
        return object;
    }

    static JsonElement cursor(Optional<EventCursor> cursor) {
        return cursor.<JsonElement>map(EventCursor::json).orElse(JsonNull.INSTANCE);
    }
}
