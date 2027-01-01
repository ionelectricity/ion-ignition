package com.ionelectricity.ignition.lan;

import java.util.List;
import java.util.Objects;

/**
 * What one {@link CircuitsClient#readEvents} call found.
 *
 * @param events the new events of both logs, in the order the relay logged them (by time), each
 *     with its cursor
 * @param cursor where the next call resumes: pass it to readEvents() next time, and keep it to carry
 *     on after a restart
 * @param more true when the batch stopped at its size limit with more records waiting: call again
 *     soon
 * @param warnings what the relay couldn't give, to log: records skipped because they can't be read,
 *     records overwritten before they were read, a cursor from a relay that was reset or replaced
 */
public record EventBatch(List<RelayEvent> events, EventCursor cursor, boolean more, List<String> warnings) {

    public EventBatch {
        events = List.copyOf(events);
        Objects.requireNonNull(cursor, "cursor");
        warnings = List.copyOf(warnings);
    }
}
