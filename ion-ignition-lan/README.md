# ion-ignition-lan

The LAN API of the iON 4-Circuit Smart Relay (iON Circuits), as [ion-lan](https://github.com/ionelectricity/ion-lan-python) 0.3 speaks it, in plain Java 17. The Ignition module's gateway code uses it to talk to the relay. It has no Ignition classes, so it builds and tests without the Ignition SDK.

It is part of this module, not a published Java driver: its API follows what the module needs, and may change with it. Java can't use ion-lan's Python, JavaScript or Go packages, so this client ports what the module needs from ion-lan-python 0.3: the same requests, the same decoding of every field, the same rules for commands, the same errors. The shared fixtures of [ion-lan-simulator](https://github.com/ionelectricity/ion-lan-simulator) prove that it decodes the relay's answers exactly as the other drivers do.

## The API in short

```java
try (CircuitsClient relay = CircuitsClient.builder("192.168.1.50").passcode("01234567").build()) {
    RelayInfo info = relay.info();                              // serial number, firmware, clock
    RelayReading reading = relay.read();                        // the four channels, and the groups
    double watts = reading.channel(ChannelId.CHANNEL1).activePower();
    for (RelayGroup group : reading.groups().values()) {        // only the groups that exist
        System.out.println(group.group() + " " + group.channels() + " " + group.mode() + " " + group.on());
    }
    relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP2);   // a group takes switch commands only in manual override
    relay.turnOn(GroupId.GROUP2);                               // returns once the relay reports group2 on
    relay.switchGroups(Map.of(GroupId.GROUP1, true, GroupId.GROUP2, false));

    EventCursor cursor = relay.readEventCursor();               // the events from now on
    EventBatch batch = relay.readEvents(cursor);                // later: what the relay logged since
    batch.events().forEach(event -> System.out.println(event.toJson()));
    cursor = batch.cursor();                                    // pass it to the next call
}
```

| Class | What it is |
|---|---|
| `CircuitsClient` | The client, made with `CircuitsClient.builder(address)`. `info()`, `read()`, `readGroups()`, `readHarmonics()`, `turnOn(GroupId...)`, `turnOff(GroupId...)`, `switchGroups(Map<GroupId, Boolean>)`, `setMode(RelayMode, GroupId...)`, `readEventCursor()`, `readEvents(EventCursor)` and `readEvents(EventCursor, int)`, `close()`. One request and one command at a time; it can be shared by several threads. |
| `ChannelId`, `GroupId` | `CHANNEL1` to `CHANNEL4` (`"channel1"` to `"channel4"`) and `GROUP1` to `GROUP4` (`"group1"` to `"group4"`), with `id()` and `parse(String)`. |
| `RelayMode` | `schedule`, `manual_override`, `managed` (the modes `setMode()` chooses, `RelayMode.COMMANDABLE`), and `schedule_override`, `local_control`, `timetable`, `fault`, `unknown`, which the relay only reports. |
| `RelayInfo`, `RelayReading`, `ChannelReading`, `RelayGroup`, `RelayHarmonics`, `ChannelHarmonics` | What the relay reports, as records. |
| `RelayEvent`: `RelayChanged`, `PowerQualityEvent`, `DeviceEvent`; `RelayChange`, `EventCursor`, `EventBatch` | The two event logs. |
| `IonLanException` and its subclasses | The errors, below. |
| `HttpsMode`, `EventLog`, `DeviceEventKind`, `PowerQualityKind` | Enums. |

Units are SI, with energy in watt-hours: V, A, W, VA, Wh, Hz, seconds; power factor and harmonic distortion are ratios. Times are `Instant`s. A value the relay may not give is an `Optional`. The models of readings and events have `toJson()`, which writes the keys and values of ion-lan's `to_dict()`: snake_case keys, ids as strings, times as ISO 8601 UTC with milliseconds, and collections of channels and groups as objects keyed by id.

## Channels and relay groups

The relay measures four channels, and switches their relays in relay groups: each channel is in one group, the channels of a group switch together, and each group has one mode. An installer sets the groups up; a group exists while a channel is in it. Measurements come per channel, and commands go to groups.

Both are named, never numbered ([ion-lan#7](https://github.com/ionelectricity/ion-lan/issues/7)): `ChannelId` and `GroupId` everywhere, and maps keyed by them where a result has one entry per channel or per group. `reading.channels()` always holds the four channels, and `reading.groups()` and `readGroups()` hold the groups that exist, both read-only and in id order. A group's `channels()` is a list of ids. `GroupId.parse("2")` throws `GroupIdException`, whose message says what to write: `Relay groups are named, not numbered: write "group2" or GroupId.GROUP2, not 2.`

Phases, tariffs, event log indexes and the 51-value harmonic spectra keep their numbers, as in ion-lan.

## Connecting

The builder takes ion-lan's settings, which are also ion-opc-ua-server's `[relay]` options:

| Builder | Default | |
|---|---|---|
| `builder(address)` | | The relay's IP address, optionally with a port or a scheme: `"192.168.1.50:8080"`, `"https://192.168.1.50"`, `"[fe80::1]:443"`. Its mDNS name works too, but mDNS isn't reliable on every network. |
| `port(int)` | 443 or 80 | When the relay uses another port. |
| `https(HttpsMode)` | `AUTO` | `AUTO`: HTTPS, or plain HTTP when nothing answers on the HTTPS port; the first request finds out. `ON` never falls back to plain HTTP. `OFF`: plain HTTP. A certificate that isn't trusted is an error, never a reason to fall back. With a CA certificate or a client certificate, `AUTO` is `ON`: a relay the client was told to check never gets the passcode over plain HTTP. |
| `passcode(String)` | | The relay's 8-digit passcode, if it asks for one. It goes in the `X-API-Key` header. |
| `caCertificate(Path)`, `caCertificatePem(String)` | | The certificate authority that signed the relay's HTTPS certificate (PEM). The client checks the relay's certificate against it, but not the host name, since the relay is reached by its address and its certificate names a `.local` wildcard. Without it, the JVM's trusted authorities and the host name check apply. |
| `verify(boolean)` | `true` | `false` accepts any HTTPS certificate: for a test bench only. |
| `clientCertificate(Path, Path)`, `clientCertificatePem(String, String)` | | A client certificate and its key (PEM), for a relay that only accepts clients with one (mutual TLS). Give no key (null) when it is in the certificate's file. |
| `timeout(Duration)` | 10 s | How long to wait for each answer, its body included. |
| `commandTimeout(Duration)` | 10 s | How long a switch or a mode change may take. |

`build()` reads the certificate files and checks the settings, and throws `IllegalArgumentException` or `TlsException` with what to change. Nothing is sent until the first request. The client never uses a proxy, and checks host names and certificates only for its own connections: it changes no JVM-wide setting.

The host name check is skipped by the client's own trust manager (an `X509ExtendedTrustManager` that validates the chain against the given CA), not by the JDK's `jdk.internal.httpclient.disableHostnameVerification` property, which would turn it off for every HTTP client in the gateway.

### Client keys

The client reads unencrypted PEM keys in these formats:

- PKCS#8, `-----BEGIN PRIVATE KEY-----`, of an RSA or EC key. OpenSSL 3 writes this by default.
- PKCS#1, `-----BEGIN RSA PRIVATE KEY-----`.
- SEC1, `-----BEGIN EC PRIVATE KEY-----`, with its curve, as OpenSSL writes it.

The key may be in the certificate's file. That file may also hold the rest of the certificate's chain, in any order: the client sends the certificate that belongs to the key first.

An encrypted key, or a key in another format, is refused with the command that converts it:

```
openssl pkcs8 -topk8 -nocrypt -in client.key -out client.pk8   # asks for the password of an encrypted key
```

A DER (binary) key or a PKCS#12 file (`.p12`, `.pfx`) can be converted with `openssl pkcs8 -topk8 -nocrypt -inform DER -in client.der -out client.pk8` and `openssl pkcs12 -in client.p12 -nodes -out client.pem` (the result holds the certificate and its key).

## Commands

`turnOn()`, `turnOff()` and `switchGroups()` switch groups, and `setMode()` gives them a mode, as ion-lan's `turn_on()`, `turn_off()`, `switch()` and `set_mode()` do:

- Without group ids, `turnOn()`, `turnOff()` and `setMode()` apply to every group.
- They read the groups first, and send nothing when a group can't take the command: `GroupIdException` for a group that doesn't exist, `RelayLockedException` for a locked group (a protection trip, or a switch on the panel; `setMode(RelayMode.MANUAL_OVERRIDE, group)` releases it), `RelayModeException` for a group whose mode doesn't take switch commands (only manual override and schedule override do) or whose mode change is still under way.
- They send one command (`PATCH /api/relays` or `PATCH /api/relays/modes`) and wait until the relay reports every group in its new state or mode, with nothing pending, and return a reading. Otherwise they throw `CommandTimeoutException` after the command timeout; the relay keeps the command and may still carry it out.
- A switch command waits for the 3 seconds the relay needs after a mode change, and for an earlier command that is still moving the group the other way. `setMode()` sends nothing when the groups have the mode already; when the relay refuses it, `RelayModeException` gives the relay's reason.
- A command can take longer than its command timeout, which bounds the wait for the relay to report the change. Around that wait, the client reads the groups (two or three requests), may wait out the 3 seconds after a mode change, and reads the relay again at the end (about four requests); each request may take up to the request timeout, plus retries while the relay is busy or starting. With a relay that answers at once, a switch takes about a second plus the time its relays take to move. Call commands from a thread that may wait.

## Events

The relay keeps two circular event logs: system events (relays switching, power-ups, clock changes; 4096 records) and power-quality events (voltage events per channel; 1024 records). `readEvents(cursor)` reads what the relay logged since the cursor and returns an `EventBatch`: the events, merged by time, each with its own cursor; the cursor to pass next time; `more()`, true when the batch stopped at its size (100 events unless given) with more waiting; and `warnings()`, to log. Each record is one request.

The cursor holds a record index for each log, so nothing is lost between calls, or while the gateway is off, as long as the cursor is kept. `readEventCursor()` gives the cursor for the events from now on, and `EventCursor.OLDEST` the oldest the relay still keeps. A cursor whose records were overwritten meanwhile resumes at the oldest record left, and one ahead of the logs (a relay that was reset or replaced) starts over; the warnings say so. A record the relay can't read is skipped, with a warning. When the relay fails after some records were read, the batch holds the events read so far and the next call starts after them; when it fails before, `readEvents()` throws, and the cursor you have is still the one to use.

## Errors

Every error is an unchecked `IonLanException`. Arguments that are plainly wrong (a null, a mode that `setMode()` can't choose, a setting out of range) throw `IllegalArgumentException` or `NullPointerException`. Methods that talk to the relay also throw `InterruptedException`.

| Exception | When |
|---|---|
| `DeviceConnectionException` | The relay can't be reached, didn't answer in time, or closed the connection. Often temporary. |
| `TlsException` | HTTPS couldn't be set up: the relay's certificate isn't trusted, HTTPS is on for a relay without it, or a certificate or key can't be loaded. |
| `AuthenticationException` | The passcode is wrong or missing, or the client certificate is missing or refused. |
| `DeviceBusyException` | The relay was still busy after a few retries. |
| `DeviceNotReadyException` | The relay is still starting: it hasn't read its relays since it powered up. Also a `DeviceBusyException`. |
| `NoDataException` | The relay has no data for this request yet. |
| `DeviceException` | The relay reported an error or sent an answer the client can't read, or the device isn't an iON Circuits relay. |
| `ChannelIdException`, `GroupIdException` | Not a channel or group id, such as `"2"`, or a group that doesn't exist. |
| `RelayModeException` | A switch command for a group whose mode doesn't take it, or a mode change the relay refused. `groups()` holds the ids. |
| `RelayLockedException` | A command for a locked group, other than its release. Also a `RelayModeException`. |
| `CommandTimeoutException` | The relay accepted a command but didn't report the change in time. `groups()` holds the ids. |

The messages say what went wrong and what to change, in words that fit the module's settings as well as this API.

## What it leaves out

From ion-lan 0.3, the client leaves out what the module doesn't use: the HANblue® meter reader, device discovery, `watch()` (the module polls on its own schedule), the asyncio API, the command line, and the methods that ion-lan keeps for what the relay's firmware doesn't offer yet (`NotSupportedError`). It keeps `readHarmonics()`, which is small, so that every relay fixture is checked.

## Dependencies

- Java 17 or newer, and `java.net.http.HttpClient`.
- Gson 2.8.9, compile scope, so the `.modl` carries it. It is the plain `com.google.code.gson:gson` that Ignition 8.3.4's SDK brings in (through `protobuf-java-util` 3.25.8), but nothing documents that a gateway gives it to modules, so the module doesn't count on it. If the gateway has it too, both are the same version. Ignition's own Gson is a repackaged copy (`com.inductiveautomation.ignition:ia-gson`, in the package `com.inductiveautomation.ignition.common.gson`), which this client doesn't use.
- For the tests only: JUnit 5, and Bouncy Castle to make throwaway certificates.

## Testing

```
git clone -b marathon/open-github-issues-ion-lan-strings-fixtures https://github.com/ionelectricity/ion-lan-simulator.git
git clone https://github.com/ionelectricity/ion-ignition.git
cd ion-ignition
ION_LAN_SIMULATOR=../ion-lan-simulator mvn -pl ion-ignition-lan test
```

ion-lan-simulator is private for now: cloning it needs access to the ionelectricity organisation. The tests need Java 17, Maven 3.6.3 and Python 3.9, or newer; Python runs the simulator (`PYTHON` names another interpreter). They check every relay fixture in `ion-lan-simulator/fixtures/`, and run the client against simulated relays (`simulator/ion_sim.py`, started on free local ports): readings, groups and their layouts, switching, modes, locked groups, refusals, passcodes, HTTPS, mutual TLS on TLS 1.2 and 1.3 with each key format, failures and retries, and both event logs. They make their own certificates, so they need neither the `openssl` command nor Python's `cryptography` package.

Without `ION_LAN_SIMULATOR`, the tests that need the simulator or its fixtures are skipped; set `IONLAN_NEED_SIMULATOR=1` to make them fail instead, as CI should. Drop `-b ...` from the clone once the simulator's fixtures branch is merged.
