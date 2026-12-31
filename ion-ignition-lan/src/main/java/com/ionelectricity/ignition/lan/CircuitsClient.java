package com.ionelectricity.ignition.lan;

import com.google.gson.JsonElement;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import javax.net.ssl.SSLContext;

/**
 * An iON Circuits relay (the iON 4-Circuit Smart Relay) on the local network, through its LAN API,
 * as ion-lan 0.3 speaks it.
 *
 * <pre>{@code
 * try (CircuitsClient relay = CircuitsClient.builder("192.168.1.50").passcode("01234567").build()) {
 *     RelayReading reading = relay.read();
 *     double watts = reading.channel(ChannelId.CHANNEL1).activePower();
 *     relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP2);
 *     relay.turnOn(GroupId.GROUP2);
 * }
 * }</pre>
 *
 * <p>The relay measures four channels. Their relays switch in relay groups: each channel is in one
 * group, the channels of a group switch together, and each group has a mode ({@link RelayMode}).
 * Commands address groups; measurements come per channel. Channels and groups are named by id,
 * never numbered: {@link ChannelId} and {@link GroupId}.
 *
 * <p>A client sends one request at a time and one command at a time, and can be shared by several
 * threads. Every method that talks to the relay blocks until it has the answer, and throws an
 * {@link IonLanException} when it can't get one.
 */
public final class CircuitsClient implements AutoCloseable {
    /** How long to wait for each answer, unless the builder says otherwise. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    /** How long a command may take, unless the builder says otherwise: the relay gives up after 10 s. */
    public static final Duration DEFAULT_COMMAND_TIMEOUT = Duration.ofSeconds(10);
    /** The shortest useful polling interval: the relay refreshes its measurements every 3 seconds. */
    public static final Duration MIN_POLL_INTERVAL = Duration.ofSeconds(3);
    /** How many events {@link #readEvents(EventCursor)} returns at most. */
    public static final int DEFAULT_MAX_EVENTS = 100;

    private final Transport transport;
    private final Duration commandTimeout;
    private final ReentrantLock commandLock = new ReentrantLock(); // one command at a time
    private volatile GroupMap groupMap; // the group of each channel, and when it was read
    private volatile Long modeChangedAt; // System.nanoTime() of the last mode change, or null

    // Package-private, so that the tests can make them short.
    Duration confirmInterval = Duration.ofSeconds(1); // between checks while waiting for the relays or a mode
    Duration modeChangeGap = Duration.ofSeconds(3); // what the relay needs between a mode change and a switch command
    Duration groupMapMaxAge = Duration.ofSeconds(60); // before the group map is read again, unless the groups change
    Duration recordRetryDelay = Duration.ofMillis(200); // before reading an unreadable event record again
    final Map<EventLog, Long> logSizes = new EnumMap<>(EventLog.class);

    private record GroupMap(Map<ChannelId, GroupId> groups, long readAt) {}

    private record GroupState(Map<ChannelId, GroupId> groups, JsonElement relays, JsonElement modes) {}

    private record Read(long index, RelayEvent event) {}

    private CircuitsClient(Transport transport, Duration commandTimeout) {
        this.transport = transport;
        this.commandTimeout = commandTimeout;
        for (EventLog log : EventLog.values()) {
            logSizes.put(log, log.size);
        }
    }

    /**
     * A builder for a client of the relay at {@code address}: its IP address, such as {@code
     * "192.168.1.50"}, optionally with a port or a scheme ({@code "192.168.1.50:8080"}, {@code
     * "https://192.168.1.50"}). Its mDNS name works too, but mDNS isn't reliable on every network.
     */
    public static Builder builder(String address) {
        return new Builder(address);
    }

    /** The relay's address, without scheme or port. */
    public String host() {
        return transport.host();
    }

    /** The relay's base URL. Until the first request has found out whether it uses HTTPS, only its address. */
    public String url() {
        return transport.url();
    }

    @Override
    public String toString() {
        return "CircuitsClient(" + url() + ")";
    }

    /** Closes the client. Requests made afterwards throw IllegalStateException. */
    @Override
    public void close() {
        transport.close();
    }

    // Reading

    /** The relay's serial number, firmware versions, network interfaces and clock. */
    public RelayInfo info() throws InterruptedException {
        JsonElement deviceInfo = transport.request(Wire.DEVICE_INFO);
        return Decode.relayInfo(deviceInfo, transport.request(Wire.INFO_PAGE));
    }

    /**
     * The live measurements of the four channels, and the state and mode of each relay group. The
     * relay refreshes its measurements every 3 seconds, so reading more often returns the same
     * values.
     */
    public RelayReading read() throws InterruptedException {
        JsonElement page = transport.request(Wire.LIVE_PAGE);
        GroupState state = groupState();
        return Decode.relayReading(page, state.groups(), state.relays(), state.modes());
    }

    /**
     * The relay groups that exist, by id and in id order, with their state and mode, without the
     * measurements: quicker than {@link #read()}.
     */
    public Map<GroupId, RelayGroup> readGroups() throws InterruptedException {
        GroupState state = groupState();
        return Decode.relayGroups(state.groups(), state.relays(), state.modes());
    }

    /**
     * The spectrum of each channel's voltage and current: the DC component and harmonics 1 to 50,
     * as magnitudes on the relay's own scale (see {@link ChannelHarmonics}).
     */
    public RelayHarmonics readHarmonics() throws InterruptedException {
        return Decode.relayHarmonics(transport.request(Wire.HARMONICS_PAGE));
    }

    /**
     * The group of each channel. The map changes only when an installer regroups the channels, so
     * it is kept, and read again every minute or when the groups change.
     */
    private Map<ChannelId, GroupId> channelGroups(boolean refresh) throws InterruptedException {
        long now = System.nanoTime();
        GroupMap cached = groupMap;
        if (refresh || cached == null || now - cached.readAt() >= groupMapMaxAge.toNanos()) {
            Map<ChannelId, GroupId> fresh;
            try {
                fresh = Decode.groupMap(transport.request(Wire.GROUP_MAP));
            } catch (DeviceBusyException | NoDataException e) {
                if (refresh || cached == null) {
                    throw e;
                }
                // The relay reads the map from its measuring chip, which can be busy: keep the one it
                // gave before, and ask again on the next reading.
                return cached.groups();
            }
            groupMap = new GroupMap(fresh, now);
            return fresh;
        }
        return cached.groups();
    }

    /** The group map, the relays' states and the groups' modes, read so that the three agree. */
    private GroupState groupState() throws InterruptedException {
        Map<ChannelId, GroupId> groups = channelGroups(false);
        JsonElement relays = transport.request(Wire.RELAYS);
        JsonElement modes = transport.request(Wire.MODES);
        if (!Decode.answersAgree(groups, relays, modes)) { // regrouped since the map was read
            groups = channelGroups(true);
            relays = transport.request(Wire.RELAYS); // read with the new map, so the three agree
            modes = transport.request(Wire.MODES);
        }
        return new GroupState(groups, relays, modes);
    }

    // Switching

    /**
     * Switches relay groups on, and waits until the relay reports them on.
     *
     * <p>Without group ids, every group: so {@code turnOn(chosen)} with an empty {@code chosen}
     * switches everything; check an array you built before passing it.
     *
     * <p>Nothing is sent when a group can't take the command. A command for a group that another
     * command is still moving the other way waits for that one to finish first, within the same
     * command timeout.
     *
     * @return a reading taken once the relay reports the change
     * @throws GroupIdException a group that doesn't exist (no channel is in it)
     * @throws RelayLockedException a group is locked (a protection trip, or a switch on the panel);
     *     release it with {@code setMode(RelayMode.MANUAL_OVERRIDE, group)}
     * @throws RelayModeException a group's mode doesn't take switch commands (its schedule or demand
     *     management drives it: put it in manual override first), or a mode change is still under way
     * @throws CommandTimeoutException the relays didn't move within the command timeout; the relay
     *     keeps the command and may still carry it out
     */
    public RelayReading turnOn(GroupId... groups) throws InterruptedException {
        EnumSet<GroupId> ids = ids(groups);
        return switchTo(current -> targets(existing(current, ids).keySet(), true));
    }

    /** Switches relay groups off (none given: every group), and waits until the relay reports them off. See {@link #turnOn}. */
    public RelayReading turnOff(GroupId... groups) throws InterruptedException {
        EnumSet<GroupId> ids = ids(groups);
        return switchTo(current -> targets(existing(current, ids).keySet(), false));
    }

    /**
     * Switches several groups at once, some on and some off: {@code switchGroups(Map.of(GroupId.GROUP1,
     * true, GroupId.GROUP2, false))}. Waits until the relay reports every change. See {@link #turnOn}.
     */
    public RelayReading switchGroups(Map<GroupId, Boolean> states) throws InterruptedException {
        Objects.requireNonNull(states, "states");
        if (states.isEmpty()) {
            throw new GroupIdException("Give the groups to switch and their states, such as "
                    + "Map.of(GroupId.GROUP1, true, GroupId.GROUP2, false).");
        }
        EnumMap<GroupId, Boolean> wanted = new EnumMap<>(GroupId.class);
        states.forEach((group, on) -> {
            Objects.requireNonNull(group, "a group id in states");
            if (on == null) {
                throw new IllegalArgumentException("The state of " + group + " must be true or false, not null.");
            }
            wanted.put(group, on);
        });
        return switchTo(current -> {
            existing(current, EnumSet.copyOf(wanted.keySet()));
            return wanted;
        });
    }

    /**
     * Chooses what drives relay groups: their schedule, switch commands (manual override) or demand
     * management. A group on its schedule or under demand management ignores switch commands, so put
     * it in manual override first:
     *
     * <pre>{@code
     * relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP2);
     * relay.turnOn(GroupId.GROUP2);
     * }</pre>
     *
     * <p>The relay needs 3 seconds between a mode change and a switch command, so the next switch
     * command waits for the rest of them. {@link RelayMode#MANUAL_OVERRIDE} also releases a locked
     * group (a protection trip, or a switch on the panel), and is the only mode a locked group takes.
     *
     * @param mode {@link RelayMode#SCHEDULE}, {@link RelayMode#MANUAL_OVERRIDE} or {@link
     *     RelayMode#MANAGED}
     * @param groups the groups; none for every group
     * @return a reading taken once every group has the mode (managed counts with any cause). When
     *     they all have it already, nothing is sent.
     * @throws IllegalArgumentException a mode the relay only reports
     * @throws GroupIdException a group that doesn't exist
     * @throws RelayLockedException a locked group, and a mode other than manual_override
     * @throws RelayModeException the relay refused the change, with its reason (another mode change
     *     still under way, for example)
     * @throws CommandTimeoutException a group didn't get there within the command timeout
     */
    public RelayReading setMode(RelayMode mode, GroupId... groups) throws InterruptedException {
        Objects.requireNonNull(mode, "mode");
        if (!mode.isCommandable()) {
            throw new IllegalArgumentException("setMode() takes schedule, manual_override or managed, not " + mode
                    + " (the relay only reports it).");
        }
        EnumSet<GroupId> ids = ids(groups);
        commandLock.lockInterruptibly();
        try {
            Map<GroupId, RelayGroup> chosen = existing(readGroups(), ids);
            List<RelayGroup> locked = chosen.values().stream().filter(RelayGroup::locked).toList();
            if (!locked.isEmpty() && mode != RelayMode.MANUAL_OVERRIDE) {
                throw lockedError(locked);
            }
            List<GroupId> todo = chosen.values().stream()
                    .filter(g -> g.mode() != mode || g.modePending().isPresent())
                    .map(RelayGroup::group)
                    .toList();
            if (todo.isEmpty()) {
                return read(); // nothing to change, so no pause before the next switch command
            }
            EnumMap<GroupId, RelayMode> modes = new EnumMap<>(GroupId.class);
            todo.forEach(group -> modes.put(group, mode));
            JsonElement answer;
            try {
                answer = transport.request(Wire.setModes(modes));
            } catch (DeviceException e) {
                String reason = Wire.refusal(e);
                if (reason == null) {
                    throw e;
                }
                throw new RelayModeException("The relay refused the mode " + mode + " for " + Ids.names(todo) + ": "
                        + reason + ".", todo);
            }
            modeChangedAt = System.nanoTime();
            confirmModes(todo, mode, answer);
            return read();
        } finally {
            commandLock.unlock();
        }
    }

    private static EnumSet<GroupId> ids(GroupId[] groups) {
        Objects.requireNonNull(groups, "groups");
        EnumSet<GroupId> ids = EnumSet.noneOf(GroupId.class);
        for (GroupId group : groups) {
            ids.add(Objects.requireNonNull(group, "a group id"));
        }
        return ids;
    }

    /** The groups asked for (all of them when none are), or GroupIdException for one that doesn't exist. */
    private static Map<GroupId, RelayGroup> existing(Map<GroupId, RelayGroup> current, EnumSet<GroupId> ids) {
        EnumMap<GroupId, RelayGroup> chosen = new EnumMap<>(GroupId.class);
        for (GroupId group : ids.isEmpty() ? current.keySet() : ids) {
            chosen.put(group, RelayReading.pick(current, group));
        }
        return chosen;
    }

    private static Map<GroupId, Boolean> targets(Iterable<GroupId> groups, boolean on) {
        EnumMap<GroupId, Boolean> targets = new EnumMap<>(GroupId.class);
        groups.forEach(group -> targets.put(group, on));
        return targets;
    }

    private static String modeName(RelayGroup group) {
        return group.modeCause().map(cause -> group.mode() + "_" + cause).orElse(group.mode().id());
    }

    /** "group2 (fault_overvoltage) and group3 (local_control)". */
    private static String listing(List<RelayGroup> groups) {
        return Ids.join(groups.stream().map(g -> g.group() + " (" + modeName(g) + ")").toList());
    }

    private static List<GroupId> idsOf(List<RelayGroup> groups) {
        return groups.stream().map(RelayGroup::group).toList();
    }

    private static String whyLocked(RelayMode mode) {
        return switch (mode) {
            case FAULT -> "a protection tripped";
            case LOCAL_CONTROL -> "it was switched by hand on the panel";
            default -> "the relay holds it";
        };
    }

    private static RelayLockedException lockedError(List<RelayGroup> locked) {
        String why = Ids.join(locked.stream()
                .map(g -> g.group() + " is locked because " + whyLocked(g.mode()) + " (" + modeName(g) + ")").toList());
        return new RelayLockedException(why + ". A locked group takes no command until it is released by putting it "
                + "in manual override (the mode manual_override).", idsOf(locked));
    }

    private RelayReading switchTo(Function<Map<GroupId, RelayGroup>, Map<GroupId, Boolean>> pick)
            throws InterruptedException {
        commandLock.lockInterruptibly();
        try {
            Map<GroupId, RelayGroup> current = readGroups();
            Map<GroupId, Boolean> targets = pick.apply(current);
            List<RelayGroup> chosen = targets.keySet().stream().map(g -> RelayReading.pick(current, g)).toList();
            List<RelayGroup> locked = chosen.stream().filter(RelayGroup::locked).toList();
            if (!locked.isEmpty()) {
                throw lockedError(locked);
            }
            List<RelayGroup> changing = chosen.stream().filter(g -> g.modePending().isPresent()).toList();
            if (!changing.isEmpty()) {
                String listed = Ids.join(changing.stream()
                        .map(g -> g.group() + " (to " + g.modePending().get() + ")").toList());
                throw new RelayModeException("A mode change is still under way for " + listed + ", so the relay "
                        + "can't take a switch command for it yet. Wait until the mode change has finished.",
                        idsOf(changing));
            }
            List<RelayGroup> refused = chosen.stream().filter(g -> !g.switchable()).toList();
            if (!refused.isEmpty()) {
                throw new RelayModeException("The relay would ignore a switch command for " + listing(refused)
                        + ": it switches only groups in manual override. Put " + (refused.size() > 1 ? "them" : "it")
                        + " in manual override first.", idsOf(refused));
            }
            long deadline = System.nanoTime() + commandTimeout.toNanos();
            List<GroupId> opposite = chosen.stream()
                    .filter(g -> g.pending().isPresent() && !g.pending().get().equals(targets.get(g.group())))
                    .map(RelayGroup::group)
                    .toList();
            if (!opposite.isEmpty()) {
                // The relay answers a command for relays already in that state with "done", and leaves
                // an earlier command for the other state in force: wait for that one first.
                waitForPending(opposite, deadline);
            }
            Long changedAt = modeChangedAt;
            if (changedAt != null) { // the relay's rule: a pause after a mode change
                long remaining = changedAt + modeChangeGap.toNanos() - System.nanoTime();
                if (remaining > 0) {
                    TimeUnit.NANOSECONDS.sleep(remaining);
                }
            }
            JsonElement answer = transport.request(Wire.switchGroups(targets));
            confirmSwitch(targets, answer, deadline);
            return read();
        } finally {
            commandLock.unlock();
        }
    }

    /** Waits until no command is pending for these groups, or CommandTimeoutException. */
    private void waitForPending(List<GroupId> groups, long deadline) throws InterruptedException {
        while (true) {
            sleep(confirmInterval);
            Decode.States states = Decode.relayStates(transport.request(Wire.RELAYS));
            List<GroupId> busy = groups.stream().filter(states.desired()::containsKey).toList();
            if (busy.isEmpty()) {
                return;
            }
            if (System.nanoTime() + confirmInterval.toNanos() > deadline) {
                throw new CommandTimeoutException(Ids.names(busy) + " still had another switch command under way after "
                        + Transport.seconds(commandTimeout) + " s, so nothing was sent.", busy);
            }
        }
    }

    /** Checks the relays' states until every group reports its target with no command pending, or the time is up. */
    private void confirmSwitch(Map<GroupId, Boolean> targets, JsonElement answer, long deadline)
            throws InterruptedException {
        while (true) {
            Decode.States states = Decode.relayStates(answer);
            List<GroupId> waiting = targets.entrySet().stream()
                    .filter(t -> !t.getValue().equals(states.reported().get(t.getKey()))
                            || states.desired().containsKey(t.getKey()))
                    .map(Map.Entry::getKey)
                    .toList();
            if (waiting.isEmpty()) {
                return;
            }
            if (System.nanoTime() + confirmInterval.toNanos() > deadline) {
                List<Boolean> wanted = waiting.stream().map(targets::get).distinct().toList();
                String how = wanted.size() == 1 ? (wanted.get(0) ? " on" : " off") : "";
                throw new CommandTimeoutException(Ids.names(waiting) + " didn't switch" + how + " within "
                        + Transport.seconds(commandTimeout) + " s. The relay keeps the command and may still carry "
                        + "it out. A protection trip or a switch on the panel can keep relays from switching.", waiting);
            }
            sleep(confirmInterval);
            answer = transport.request(Wire.RELAYS);
        }
    }

    /** Checks the groups' modes until each has the mode, with no change under way. */
    private void confirmModes(List<GroupId> todo, RelayMode wanted, JsonElement answer) throws InterruptedException {
        long deadline = System.nanoTime() + commandTimeout.toNanos();
        while (true) {
            Map<GroupId, Decode.GroupMode> modes = Decode.groupModes(answer);
            List<GroupId> waiting = todo.stream()
                    .filter(g -> !modes.containsKey(g) || modes.get(g).mode() != wanted
                            || modes.get(g).pending().isPresent())
                    .toList();
            if (waiting.isEmpty()) {
                return;
            }
            if (System.nanoTime() + confirmInterval.toNanos() > deadline) {
                throw new CommandTimeoutException(Ids.names(waiting) + " didn't reach the mode " + wanted + " within "
                        + Transport.seconds(commandTimeout) + " s.", waiting);
            }
            sleep(confirmInterval);
            answer = transport.request(Wire.MODES);
        }
    }

    private static void sleep(Duration duration) throws InterruptedException {
        TimeUnit.NANOSECONDS.sleep(duration.toNanos());
    }

    // Events

    /**
     * Where each event log ends now: the number of records the relay has written to it. {@link
     * #readEvents} from this cursor returns the events that happen from now on.
     */
    public EventCursor readEventCursor() throws InterruptedException {
        Map<EventLog, Long> counts = Wire.recordCounts(transport.request(Wire.INFO_PAGE));
        return new EventCursor(counts.get(EventLog.SYSTEM), counts.get(EventLog.POWER_QUALITY));
    }

    /** {@link #readEvents(EventCursor, int)} with at most {@link #DEFAULT_MAX_EVENTS} events. */
    public EventBatch readEvents(EventCursor start) throws InterruptedException {
        return readEvents(start, DEFAULT_MAX_EVENTS);
    }

    /**
     * The events logged since {@code start}: relays switching ({@link RelayChanged}), voltage events
     * ({@link PowerQualityEvent}), and power-ups and clock changes ({@link DeviceEvent}), in the order
     * the relay logged them.
     *
     * <p>The relay logs every event, so none is lost between calls, or while the gateway is off. Pass
     * the batch's cursor to the next call. {@link #readEventCursor()} gives a cursor for the events
     * from now on, and {@link EventCursor#OLDEST} one for the oldest the relay still keeps (up to
     * 4096 system events and 1024 power-quality events). The logs are circular: a cursor whose
     * records were overwritten meanwhile resumes at the oldest record left, and one ahead of the logs
     * (a relay that was reset or replaced) starts over at the oldest; the batch's warnings say so. A
     * record the relay can't read (overwritten while it was read, or damaged) is skipped, with a
     * warning.
     *
     * <p>Each record is one request, so a batch stops after {@code maxEvents} events, with {@link
     * EventBatch#more()} true when more are waiting. When the relay fails after some events were
     * read, the batch holds those, and the next call starts after them.
     *
     * @throws IonLanException when the relay fails before any event was read; the cursor you have is
     *     still the one to use
     */
    public EventBatch readEvents(EventCursor start, int maxEvents) throws InterruptedException {
        Objects.requireNonNull(start, "start");
        if (maxEvents < 1) {
            throw new IllegalArgumentException("maxEvents must be 1 or more, not " + maxEvents + ".");
        }
        Map<EventLog, Long> counts = Wire.recordCounts(transport.request(Wire.INFO_PAGE));
        List<String> warnings = new ArrayList<>();
        EnumMap<EventLog, Long> position = new EnumMap<>(EventLog.class);
        for (EventLog log : EventLog.values()) {
            position.put(log, resumePoint(log, start.get(log), counts.get(log), warnings));
        }
        EnumMap<EventLog, Long> ahead = new EnumMap<>(position); // the next record to read from each log
        EnumMap<EventLog, Read> queued = new EnumMap<>(EventLog.class); // read, not yet in the batch
        List<RelayEvent> events = new ArrayList<>();
        EventCursor cursor = cursor(position);
        try {
            while (events.size() < maxEvents) {
                for (EventLog log : EventLog.values()) { // the next record of every log, to merge them by time
                    while (!queued.containsKey(log) && ahead.get(log) < counts.get(log)) { // past unreadable records
                        long index = ahead.get(log);
                        RelayEvent event = readRecord(log, index, warnings);
                        ahead.put(log, index + 1);
                        if (event != null) {
                            queued.put(log, new Read(index, event));
                        }
                    }
                }
                EventLog next = null;
                for (EventLog log : EventLog.values()) { // the earliest; the system log first on a tie
                    Read read = queued.get(log);
                    if (read != null && (next == null || read.event().time().isBefore(queued.get(next).event().time()))) {
                        next = log;
                    }
                }
                if (next == null) {
                    position.putAll(ahead); // past any records that were skipped at the end
                    cursor = cursor(position);
                    break;
                }
                Read taken = queued.remove(next);
                for (EventLog log : EventLog.values()) { // the next record not yet in the batch, in each log
                    position.put(log, queued.containsKey(log) ? queued.get(log).index() : ahead.get(log));
                }
                cursor = cursor(position);
                events.add(withCursor(taken.event(), cursor));
            }
        } catch (IonLanException e) {
            if (events.isEmpty()) {
                throw e;
            }
            warnings.add("Stopped after " + events.size() + (events.size() == 1 ? " event: " : " events: ") + e.getMessage());
            return new EventBatch(events, cursor, false, warnings);
        }
        boolean more = events.size() >= maxEvents && (!queued.isEmpty()
                || Arrays.stream(EventLog.values()).anyMatch(log -> ahead.get(log) < counts.get(log)));
        return new EventBatch(events, cursor, more, warnings);
    }

    private static EventCursor cursor(Map<EventLog, Long> position) {
        return new EventCursor(position.get(EventLog.SYSTEM), position.get(EventLog.POWER_QUALITY));
    }

    /** Where to read a log from: {@code position}, unless those records are gone or the log is shorter. */
    private long resumePoint(EventLog log, long position, long count, List<String> warnings) {
        long oldest = Math.max(0, count - logSizes.get(log)); // older records were overwritten
        if (position > count) {
            warnings.add("The " + log.description + " has " + count + " records, fewer than the cursor expects ("
                    + position + "): the relay may have been reset or replaced. Reading it from its oldest record.");
            return oldest;
        }
        if (position < oldest) {
            if (position > 0) { // 0 asks for everything the relay keeps, so nothing is lost
                warnings.add((oldest - position) + " records of the " + log.description
                        + " were overwritten before they were read.");
            }
            return oldest;
        }
        return position;
    }

    /**
     * One record, tried three times. Null when the record itself can't be read (overwritten
     * meanwhile, or damaged), so that the log is read past it. A relay that can't read its logs at
     * all just now throws DeviceBusyException, so that the next call tries the same record again.
     */
    private RelayEvent readRecord(EventLog log, long index, List<String> warnings) throws InterruptedException {
        IonLanException problem = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) {
                sleep(recordRetryDelay.multipliedBy(attempt));
            }
            JsonElement answer;
            try {
                answer = transport.request(Wire.readRecord(log, index));
            } catch (NoDataException e) {
                problem = e;
                continue;
            } catch (DeviceException e) {
                if (Wire.recordFault(e) == null) {
                    throw e; // such as a firmware without this request: waiting won't help
                }
                problem = e;
                continue;
            }
            try {
                return Decode.relayEvent(log, answer);
            } catch (DeviceException e) { // the same record decodes the same way: no point reading it again
                problem = e;
                break;
            }
        }
        if (problem instanceof DeviceException error && "unanswered".equals(Wire.recordFault(error))) {
            throw new DeviceBusyException("The relay couldn't read record " + index + " of its " + log.description
                    + " just now.", problem);
        }
        warnings.add("Skipped record " + index + " of the " + log.description + ", which can't be read: "
                + problem.getMessage());
        return null;
    }

    private static RelayEvent withCursor(RelayEvent event, EventCursor cursor) {
        Optional<EventCursor> at = Optional.of(cursor);
        if (event instanceof RelayChanged e) {
            return new RelayChanged(e.index(), e.time(), e.before(), e.after(), e.changes(), at);
        }
        if (event instanceof DeviceEvent e) {
            return new DeviceEvent(e.index(), e.time(), e.kind(), e.rawType(), e.clockBefore(), e.clockAfter(), at);
        }
        PowerQualityEvent e = (PowerQualityEvent) event;
        return new PowerQualityEvent(e.index(), e.time(), e.start(), e.channel(), e.kind(), e.rawType(), e.duration(),
                e.voltage(), e.steadyStateChange(), at);
    }

    // Package-private, for the tests.

    Transport transport() {
        return transport;
    }

    /**
     * Settings for a {@link CircuitsClient}: the same as ion-lan's, and the ion-opc-ua-server's
     * {@code [relay]} options. {@link #build()} checks them.
     */
    public static final class Builder {
        private final String address;
        private int port;
        private HttpsMode https;
        private String passcode;
        private Path caFile;
        private String caPem;
        private boolean verify = true;
        private Path certificateFile;
        private Path keyFile;
        private String certificatePem;
        private String keyPem;
        private Duration timeout = DEFAULT_TIMEOUT;
        private Duration commandTimeout = DEFAULT_COMMAND_TIMEOUT;

        private Builder(String address) {
            this.address = address;
        }

        /** The port, when it isn't the default: 443 for HTTPS, 80 for plain HTTP. */
        public Builder port(int port) {
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("port must be a number from 1 to 65535, not " + port + ".");
            }
            this.port = port;
            return this;
        }

        /**
         * HTTPS or plain HTTP: {@link HttpsMode#AUTO} (the default), ON or OFF. With a CA certificate or
         * a client certificate, AUTO means HTTPS only: the client never falls back to plain HTTP, where
         * the passcode would travel in clear, for a relay it was told to check.
         */
        public Builder https(HttpsMode https) {
            this.https = Objects.requireNonNull(https, "https");
            return this;
        }

        /**
         * The relay's 8-digit passcode, if it requires one, as a string, so that leading zeros are
         * kept. Null or "" for none.
         *
         * @throws IllegalArgumentException for a passcode with spaces, control characters or other
         *     characters than printable ASCII; the message never shows the passcode
         */
        public Builder passcode(String passcode) {
            if (passcode != null && !passcode.chars().allMatch(c -> c > 0x20 && c < 0x7F)) {
                throw new IllegalArgumentException("The passcode can only hold printable ASCII characters, without "
                        + "spaces or line ends: the relay's is 8 digits.");
            }
            this.passcode = passcode == null || passcode.isEmpty() ? null : passcode;
            return this;
        }

        /**
         * The certificate authority that signed the relay's HTTPS certificate, as a PEM file. The
         * client checks the relay's certificate against it, but not its host name, since the relay is
         * reached by its address. Without it, the certificate must be trusted by the JVM, and the host
         * name is checked.
         */
        public Builder caCertificate(Path file) {
            this.caFile = Objects.requireNonNull(file, "file");
            this.caPem = null;
            return this;
        }

        /** The CA certificate as PEM text. See {@link #caCertificate(Path)}. */
        public Builder caCertificatePem(String pem) {
            this.caPem = Objects.requireNonNull(pem, "pem");
            this.caFile = null;
            return this;
        }

        /** False accepts any HTTPS certificate: for a test bench only. */
        public Builder verify(boolean verify) {
            this.verify = verify;
            return this;
        }

        /**
         * A client certificate and its private key, as PEM files, for a relay that only accepts
         * clients with one (mutual TLS). {@code key} may be null when the key is in the certificate's
         * file. The key is PKCS#8 ("BEGIN PRIVATE KEY"), PKCS#1 RSA ("BEGIN RSA PRIVATE KEY") or SEC1
         * EC ("BEGIN EC PRIVATE KEY"), unencrypted.
         */
        public Builder clientCertificate(Path certificate, Path key) {
            this.certificateFile = Objects.requireNonNull(certificate, "certificate");
            this.keyFile = key;
            this.certificatePem = null;
            this.keyPem = null;
            return this;
        }

        /** The client certificate and its key as PEM text. See {@link #clientCertificate(Path, Path)}. */
        public Builder clientCertificatePem(String certificate, String key) {
            this.certificatePem = Objects.requireNonNull(certificate, "certificate");
            this.keyPem = key;
            this.certificateFile = null;
            this.keyFile = null;
            return this;
        }

        /** How long to wait for each answer: 10 seconds by default. */
        public Builder timeout(Duration timeout) {
            this.timeout = positive(timeout, "timeout");
            return this;
        }

        /** How long a switch or a mode change may take before it throws CommandTimeoutException: 10 seconds by default. */
        public Builder commandTimeout(Duration timeout) {
            this.commandTimeout = positive(timeout, "commandTimeout");
            return this;
        }

        private static Duration positive(Duration duration, String name) {
            Objects.requireNonNull(duration, name);
            if (duration.isNegative() || duration.isZero()) {
                throw new IllegalArgumentException(name + " must be a positive duration, not " + duration + ".");
            }
            return duration;
        }

        /**
         * The client. Nothing is sent yet.
         *
         * @throws IllegalArgumentException settings that don't fit together, or an address that isn't one
         * @throws TlsException a certificate or key that can't be loaded
         */
        public CircuitsClient build() {
            Address parsed = Address.parse(address);
            String shown = "\"" + address + "\"";
            HttpsMode mode = https == null ? HttpsMode.AUTO : https;
            if (parsed.scheme() != null) {
                boolean secure = parsed.scheme().equals("https");
                if (mode != HttpsMode.AUTO && (mode == HttpsMode.ON) != secure) {
                    throw new IllegalArgumentException(shown + " says " + parsed.scheme() + ", but HTTPS is "
                            + mode.name().toLowerCase(Locale.ROOT) + ".");
                }
                mode = secure ? HttpsMode.ON : HttpsMode.OFF;
            }
            int chosenPort = port;
            if (parsed.port() != 0) {
                if (port != 0 && port != parsed.port()) {
                    throw new IllegalArgumentException(shown + " names port " + parsed.port() + ", but the port is "
                            + port + ".");
                }
                chosenPort = parsed.port();
            }
            URI check;
            try {
                check = new URI("http://" + Address.urlHost(parsed.host()) + ":" + (chosenPort == 0 ? 80 : chosenPort) + "/");
            } catch (URISyntaxException e) {
                check = null;
            }
            if (check == null || check.getHost() == null) {
                throw new IllegalArgumentException(shown + " is not a valid address.");
            }
            boolean ca = caFile != null || caPem != null;
            if (ca && !verify) {
                throw new IllegalArgumentException("Give a CA certificate to check the relay's certificate, or turn "
                        + "verify off to skip the check, not both.");
            }
            Tls.Source caSource = caFile != null ? Tls.Source.file(caFile, "CA certificate")
                    : caPem != null ? Tls.Source.text(caPem) : null;
            Tls.Source certificate = certificateFile != null ? Tls.Source.file(certificateFile, "client certificate")
                    : certificatePem != null ? Tls.Source.text(certificatePem) : null;
            Tls.Source key = keyFile != null ? Tls.Source.file(keyFile, "client certificate's key")
                    : keyPem != null ? Tls.Source.text(keyPem) : null;
            // Certificates mean the relay is to be checked: AUTO doesn't fall back to plain HTTP then.
            boolean httpsForCertificates = mode == HttpsMode.AUTO && (caSource != null || certificate != null);
            if (httpsForCertificates) {
                mode = HttpsMode.ON;
            }
            Tls.Handshake handshake = new Tls.Handshake();
            SSLContext ssl = Tls.context(caSource, verify, certificate, key, handshake);
            Transport transport = new Transport(parsed.host(), chosenPort, mode, httpsForCertificates, passcode, ssl,
                    handshake, certificate != null, timeout);
            return new CircuitsClient(transport, commandTimeout);
        }
    }
}
