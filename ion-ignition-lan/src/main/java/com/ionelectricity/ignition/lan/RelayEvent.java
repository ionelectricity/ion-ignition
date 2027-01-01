package com.ionelectricity.ignition.lan;

import java.time.Instant;
import java.util.Optional;

/**
 * An event from one of the relay's event logs: {@link RelayChanged}, {@link DeviceEvent} or {@link
 * PowerQualityEvent}. Tell them apart with {@code instanceof} or {@link #type()}.
 */
public sealed interface RelayEvent permits RelayChanged, DeviceEvent, PowerQualityEvent {

    /** {@code "relay_changed"}, {@code "device_event"} or {@code "power_quality_event"}. */
    String type();

    /** The log the event comes from. */
    EventLog log();

    /** The record's index in its log: the number of records the log had before it. */
    long index();

    /** When it happened. */
    Instant time();

    /**
     * Where {@link CircuitsClient#readEvents} resumes after this event. Empty for an event that
     * didn't come from readEvents().
     */
    Optional<EventCursor> cursor();

    /**
     * The event as JSON, with the keys and values of ion-lan's {@code to_dict()}: {@code type},
     * {@code log}, {@code index}, {@code time}, the event's own fields, and {@code cursor} when the
     * event has one.
     */
    String toJson();
}
