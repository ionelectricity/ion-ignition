package com.ionelectricity.ignition.lan;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What the id types share: the messages for what isn't an id, and read-only maps keyed by id. */
final class Ids {
    private Ids() {}

    private static final Pattern CHANNEL = pattern("channel");
    private static final Pattern GROUP = pattern("group");

    /** "2", "group2", "group_2", "Group 2" or "GroupId.GROUP2": an id given as a number or misspelt. */
    private static Pattern pattern(String kind) {
        return Pattern.compile(
                "\\s*(?:(?:" + kind + "id\\.)?(" + kind + ")[\\s._-]*)?([1-4])\\s*", Pattern.CASE_INSENSITIVE);
    }

    /**
     * Why {@code value} is no channel or group id ({@code kind} is "channel" or "group"), and what to
     * write instead, as ion-lan says it.
     */
    static String notAnId(String kind, String value) {
        boolean channel = kind.equals("channel");
        String type = channel ? "ChannelId" : "GroupId";
        String noun = channel ? "channels" : "relay groups";
        String ids = kind + "1 to " + kind + "4 (" + type + "." + kind.toUpperCase() + "1 to " + type + "."
                + kind.toUpperCase() + "4)";
        if (value == null) {
            return "No " + (channel ? "channel" : "relay group") + " given: the " + noun + " are " + ids + ".";
        }
        Matcher found = (channel ? CHANNEL : GROUP).matcher(value);
        if (found.matches()) {
            int number = Integer.parseInt(found.group(2));
            String write = "write \"" + kind + number + "\" or " + type + "." + kind.toUpperCase() + number;
            if (found.group(1) == null) { // only a number, such as 2
                String capitalized = Character.toUpperCase(noun.charAt(0)) + noun.substring(1);
                return capitalized + " are named, not numbered: " + write + ", not " + value.strip() + ".";
            }
            return "There is no " + kind + " \"" + value + "\": " + write + ".";
        }
        return "There is no " + kind + " \"" + value + "\": the " + noun + " are " + ids + ".";
    }

    /** A read-only copy keyed by channel id, in id order, that holds all four channels. */
    static <V> Map<ChannelId, V> allChannels(Map<ChannelId, V> items, String name) {
        Objects.requireNonNull(items, name);
        EnumMap<ChannelId, V> copy = new EnumMap<>(ChannelId.class);
        for (Map.Entry<ChannelId, V> item : items.entrySet()) {
            copy.put(Objects.requireNonNull(item.getKey(), name), Objects.requireNonNull(item.getValue(), name));
        }
        if (copy.size() != ChannelId.values().length) {
            throw new IllegalArgumentException(name + " must hold all four channels, channel1 to channel4.");
        }
        return Collections.unmodifiableMap(copy);
    }

    /** A read-only copy keyed by group id, in id order. */
    static <V> Map<GroupId, V> groups(Map<GroupId, V> items, String name) {
        Objects.requireNonNull(items, name);
        EnumMap<GroupId, V> copy = new EnumMap<>(GroupId.class);
        for (Map.Entry<GroupId, V> item : items.entrySet()) {
            copy.put(Objects.requireNonNull(item.getKey(), name), Objects.requireNonNull(item.getValue(), name));
        }
        return Collections.unmodifiableMap(copy);
    }

    /** "group2" or "group1 and group3". */
    static String names(List<GroupId> groups) {
        return join(groups.stream().map(GroupId::id).toList());
    }

    /** "a", "a and b", "a, b and c". */
    static String join(List<String> items) {
        if (items.size() == 1) {
            return items.get(0);
        }
        StringJoiner start = new StringJoiner(", ");
        items.subList(0, items.size() - 1).forEach(start::add);
        return start + " and " + items.get(items.size() - 1);
    }
}
