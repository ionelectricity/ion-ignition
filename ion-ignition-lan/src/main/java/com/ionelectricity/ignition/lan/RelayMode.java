package com.ionelectricity.ignition.lan;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What drives a relay group. The ids are the names the relay uses.
 *
 * <p>The modes {@link CircuitsClient#setMode} can choose ({@link #COMMANDABLE}):
 *
 * <ul>
 *   <li>{@link #SCHEDULE}: the relay's schedule switches the group.
 *   <li>{@link #MANUAL_OVERRIDE}: switch commands switch the group. Choosing it also releases a
 *       locked group.
 *   <li>{@link #MANAGED}: the relay's demand management switches the group, within the limits it was
 *       given; {@link RelayGroup#modeCause()} says why, when it acts.
 * </ul>
 *
 * <p>The modes the relay only reports:
 *
 * <ul>
 *   <li>{@link #SCHEDULE_OVERRIDE}: a switch command on top of the schedule, until the schedule's
 *       next event (only on firmware built for it). Takes switch commands.
 *   <li>{@link #TIMETABLE}: the measuring chip's own timetable.
 *   <li>{@link #LOCAL_CONTROL}: someone switched the group by hand on the panel. Locked.
 *   <li>{@link #FAULT}: a protection tripped ({@link RelayGroup#modeCause()} says which). Locked.
 *   <li>{@link #UNKNOWN}: a mode this client doesn't know.
 * </ul>
 */
public enum RelayMode {
    SCHEDULE("schedule"),
    MANUAL_OVERRIDE("manual_override"),
    MANAGED("managed"),
    SCHEDULE_OVERRIDE("schedule_override"),
    LOCAL_CONTROL("local_control"),
    TIMETABLE("timetable"),
    FAULT("fault"),
    UNKNOWN("unknown");

    /** The modes {@link CircuitsClient#setMode} can choose: schedule, manual_override and managed. */
    public static final Set<RelayMode> COMMANDABLE =
            Collections.unmodifiableSet(EnumSet.of(SCHEDULE, MANUAL_OVERRIDE, MANAGED));

    private final String id;

    RelayMode(String id) {
        this.id = id;
    }

    /** The mode as the relay names it, such as {@code "manual_override"}. */
    public String id() {
        return id;
    }

    /** The id, as {@link #id()}. */
    @Override
    public String toString() {
        return id;
    }

    /** Whether {@link CircuitsClient#setMode} can choose this mode. */
    public boolean isCommandable() {
        return COMMANDABLE.contains(this);
    }

    /**
     * The mode with this id: {@code parse("manual_override")} is {@link #MANUAL_OVERRIDE}.
     *
     * @throws IllegalArgumentException for anything else
     */
    public static RelayMode parse(String id) {
        for (RelayMode mode : values()) {
            if (mode.id.equals(id)) {
                return mode;
            }
        }
        String ids = Arrays.stream(values()).map(RelayMode::id).collect(Collectors.joining(", "));
        String shown = id == null ? "null" : "\"" + id + "\"";
        throw new IllegalArgumentException("There is no relay mode " + shown + ": the modes are " + ids + ".");
    }
}
