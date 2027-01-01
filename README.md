# iON Circuits for Ignition 8.3

An Ignition 8.3 module that adds the iON 4-Circuit Smart Relay (iON Circuits) to Ignition's OPC UA server as a device type. The gateway polls the relay over the local network, shows its measurements as OPC UA variables that tags can use, sends relay commands written to those variables, and follows the relay's event logs.

> **Version 2 is in progress on this branch.** It moves the module to the relay's current LAN API (relay groups, HTTPS and the passcode) and names channels and relay groups by id (`channel1` … `channel4`, `group1` … `group4`) instead of `Line_1` … `Line_4`. Until that work lands, the module behaves as described below: version 1.0's behaviour under the new names.

## What the module does today

Each device connection gets a folder `[<device name>]` under *Devices* in Ignition's OPC UA server:

| Variable | Type | Access | Value |
|---|---|---|---|
| `ParameterSet/Line_1` … `Line_4` `/Voltage` | Float | read | RMS voltage (V) |
| … `/Current` | Float | read | RMS current (A) |
| … `/ActivePower` | Float | read | Active power (W) |
| … `/Frequency` | Float | read | Frequency (Hz) |
| … `/RelayState` | Boolean | read, write | The relay is on. Writing `true` or `false` switches it. |
| … `/ManualMode` | Boolean | read, write | Manual control. Writing `true` puts the relay under manual control, out of its schedule; `false` ends manual control. |
| `Events/LastPQI_Data` | String | read | The latest power-quality event record, as JSON |
| `Events/LastPQI_Index` | Int32 | read | How far the module has read the power-quality log |
| `Events/LastSystem_Data` | String | read | The latest system event record, as JSON |
| `Events/LastSystem_Index` | Int32 | read | How far the module has read the system log |

How it talks to the relay, in this state:

- Plain HTTP on port 80, without the passcode.
- Measurements and relay states: one `POST /api/readInfo` (`pageMData`) per poll, every *Polling Rate* milliseconds (3000 by default). If the relay doesn't answer, the `ParameterSet` variables get a Bad quality until it does.
- Relay writes: the older per-channel commands, `POST /api/relayComand` and `POST /api/enableRelayComand`, not the relay group routes of firmware with relay groups. When a command fails (no answer, or an HTTP status other than 200), the gateway logs it and the variable keeps its value, but the OPC UA write still reports success.
- Event logs: every 10 seconds the module reads the log positions from `pageInfo`, then each new record with `POST /api/readFile`. It starts from the positions it finds when it starts, so records written while the module wasn't running are not read.

## Install

There is no release of version 2 yet: build the module from source (below). The build makes an unsigned module, and Ignition installs unsigned modules only when the gateway allows them: in the gateway's `data/ignition.conf`, add a line such as `wrapper.java.additional.7=-Dignition.allowunsignedmodules=true` to the `wrapper.java.additional` lines (use the next free number), then restart the gateway.

1. On the gateway's web page, go to **Platform > System > Modules** and click **Install or Upgrade a Module**. Choose `iON-Circuits-Driver-unsigned.modl` and accept its licence.
2. Go to **Connections > Devices > Connections**, click **Create Device Connection** and choose **iON Circuits (iON 4-Circuit Smart Relay)**.
3. Give the device a name, enter the relay's IP address and, if you like, a polling rate (at least 1000 ms), then save.
4. In the Designer's OPC browser, the relay's variables are under *Ignition OPC UA Server > Devices > [the device name]*.

### Upgrading from version 1.0.0

Version 2 has a new module id, a new device type id and a new module name, so Ignition treats it as a different module. On a gateway with version 1.0.0, uninstall 1.0.0 first, then install this module and create the device connections again. Tags that point at the old devices need their OPC item paths checked: the device name is part of every path, and version 2 will rename the variables (channels and groups by id).

## Build from source

You need:

- JDK 17 or newer (Ignition 8.3 runs on Java 17, and the build compiles for Java 17 with any newer JDK; tested with 17.0.2, 21.0.13 and 25.0.5).
- Apache Maven 3.9 (tested with 3.9.16).
- Internet access to Maven Central and to Inductive Automation's repository, `nexus.inductiveautomation.com`, for the Ignition SDK.

```bash
git clone https://github.com/ionelectricity/ion-ignition.git
cd ion-ignition
mvn clean package
ls ion-ignition-build/target/*.modl
# ion-ignition-build/target/iON-Circuits-Driver-unsigned.modl
```

The build compiles against the Ignition SDK 8.3.4 and packs the module with Inductive Automation's `ignition-maven-plugin` 1.2.1. The SDK version is the `ignition-platform-version` property in the root `pom.xml`. It is also the oldest Ignition version the module installs on, so raise it only when the code needs a newer SDK.

### Code structure

| Path | What it is |
|---|---|
| `ion-ignition-gateway/` | The gateway code, in the package `com.ionelectricity.ignition` (under `src/main/java/com/ionelectricity/ignition/`). |
| … `ModuleHook.java` | The module's gateway hook: registers the device type and its text bundle, `CircuitsDevice.properties`. |
| … `CircuitsDeviceExtensionPoint.java` | The device type (id `com.ionelectricity.circuits`) and its settings form. |
| … `CircuitsDeviceConfig.java` | The device's settings, as a Java record; its annotations make the gateway's form. |
| … `CircuitsDevice.java` | The device: builds the OPC UA variables (Eclipse Milo's `ManagedAddressSpaceWithLifecycle`), polls the relay and handles writes. |
| `ion-ignition-build/` | Packs the gateway jar into the `.modl` (module id `com.ionelectricity.ignition`), with `license.html` and the manual page `doc/index.html`. |

The module's licence page (`ion-ignition-build/license.html`) and manual page (`ion-ignition-build/doc/index.html`) are still the placeholders from Inductive Automation's SDK example.
