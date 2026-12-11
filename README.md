# OBD Magic – Ford Ranger companion (Android 15)

Android app that talks to a Ford Ranger through a Bluetooth ELM327/STN adapter with
**HS-CAN / MS-CAN switching**, and:

1. **Runs "startup actions" at every ignition**: scripts of UDS commands that switch off
   driver-assist defaults that come back on every time you start the truck, like the speed limit
   warning (ISA).
2. **Shows all DPF data live** and **highlights a running regeneration** with a pulsing orange
   banner and a notification ("don't switch off the engine").

Target: Android 15 (API 35), min Android 13. Kotlin + Jetpack Compose.

---

## Install

* **GitHub Actions** builds the APK on every push. Open *Actions → Build APK → latest run →
  Artifacts → `obd-magic-apk`*, unzip it, copy `app-release.apk` to the phone and install it.
  You need to allow "Install unknown apps".
* **Local build:** Android Studio (Ladybug or newer) → open the folder → Run. Or `./gradlew :app:assembleDebug`.

## First-time setup

1. Pair the OBD adapter in Android Bluetooth settings (PIN is usually `1234` or `0000`).
2. **Settings tab**
   * Connection: **Auto** (default) tries Bluetooth Classic first, then BLE, which suits dual-mode
     adapters like the **vLinker FS**. *Classic* or *BLE* force one. Then **Choose adapter**.
   * **Adapter type**:
     * *Vgate vLinker FS* (default): automatic HS/MS-CAN switching. Pair "vLinker FS" in Android
       first (PIN 1234 if asked). With the ignition on, tap **Detect MS-CAN switching**: the app
       probes known Ford modules on HS-CAN, then tries each MS-CAN command set and keeps the one that
       reaches a module that was silent on HS-CAN. If every module is on HS-CAN (typical for the
       2022+ Ranger), no switching is needed.
     * *ELM327 · automatic HS/MS-CAN switch*: for FORScan-style modified adapters. MS-CAN is
       selected with `ATPB C1 04` + `ATSP B` (125 kbps on pins 3/11). The adapter's relay switches
       automatically.
     * *OBDLink (STN)*: uses `STP 53` for MS-CAN.
     * All command lists are editable if your adapter needs something different.
   * **Link vehicle Bluetooth…**: pick the truck's SYNC / head-unit Bluetooth. Android then wakes
     the app in the background every time the truck connects to your phone. The truck only
     connects with the ignition on. The adapter is connected, startup actions run, and DPF
     monitoring starts, all without opening the app. This uses Android's Companion Device API,
     which on Android 15 is the supported way for an app to start a background connection. Accept
     the system dialog.
   * **Start when this device boots**: use this instead of the SYNC link when the app runs on a
     box that powers up with the ignition, such as a **Carlinkit Tbox** plugged into the CarPlay USB
     port. Note: the USB port only carries CarPlay data, so the Tbox still reaches the truck
     through the Bluetooth OBD adapter.
3. **Dashboard → Connect** to test.

## What happens at each ignition

```
connect adapter → init (ATZ, ATE0, ATH1, ATCAF1 …) → select HS-CAN
   ↓
PCM answers 0100?  ── no ──► ignition off, poll voltage every 2 s
   ↓ yes
wait "startup delay" (default 6 s, lets modules boot)
   ↓
vehicle speed == 0 ?  (safety check, can be disabled)
   ↓
run every enabled startup action once (switching to MS-CAN if an action needs it)
   ↓
poll PIDs every second, evaluate DPF state
   ↓
3 polls without answer → ignition OFF → next ignition runs the actions again
```

## Startup actions – disabling the speed limit warning (ISA) & co.

> ⚠️ **Read this.** Ford does not publish the identifiers that hold these settings. They differ
> between model years (PX3 2019-2022 vs. next-gen 2022+) and software levels. So the app ships
> **templates with `XX` placeholders**, and they can't be switched on until you fill in real
> values. **I did not invent values.** Writing wrong data to a module can turn on warning lights
> or need a module reset.

Script language (Startup tab → Edit):

```
# comment
uds 10 03                       # UDS request, must get a positive response
uds 2E DD DD 00 expect 6E DD DD # WriteDataByIdentifier, check response prefix
uds 3E 00 optional              # failures on optional steps don't abort
raw 01 02 03 04 05 06 07 08 x3 every 100   # raw CAN frame (no ISO-TP), repeated
delay 500
```

Each action has its own module address (request/response CAN ID) and bus (HS/MS). Ford module
addresses:

| Module | Request | Response |
|---|---|---|
| PCM (engine) | 7E0 | 7E8 |
| IPC (instrument cluster) | 720 | 728 |
| BCM | 726 | 72E |
| IPMA (front camera – lane keeping, sign recognition) | 706 | 70E |
| PSCM (steering) | 730 | 738 |
| APIM (SYNC) | 7D0 | 7D8 |
| ABS | 760 | 768 |

**How to find the right values for your truck**

1. Run the read-only *Test: read cluster (IPC) part number* action. If it succeeds, the IPC is
   reachable on that bus.
2. In **FORScan** (PC/Android, same adapter), open the IPC, IPMA or APIM *As-Built* /
   configuration. Change the setting you care about, for example the speed limit warning default
   or "ISA last state memory". Many modules have a one-time configuration that makes the setting
   remember its last state, and that's the easiest fix if your software has it. FORScan shows the
   block/DID it writes.
3. Or use **Console → DID scan** on the module. Read the DIDs, toggle the setting on the
   touchscreen, scan again, and diff. The DID whose value changed is your candidate. The write is
   then `uds 2E <DID> <new value> expect 6E`, usually after `uds 10 03`.
4. If the module answers `NRC 0x33 security access denied`, the write needs Ford's seed/key
   algorithm, which this app can't provide.
5. *Raw frame replay* (`raw …`) only works where the OBD port sees vehicle traffic. Most 2019+
   Fords, including the next-gen Ranger, have a **gateway module** that blocks normal traffic
   from the OBD port. *Console → Monitor 10 s* shows what your truck exposes.

Every action can be test-run manually (*Run now*) before you tick it for automatic startup. Its
result is shown on the Dashboard.

**Legal note:** in the EU (GSR 2019/2144) ISA, lane-keeping and similar systems must be on at
every start, but the driver may switch them off for the trip. This app automates that per-trip
switch-off from your own phone on your own vehicle. Check your local rules, and remember that you
are responsible for driving within the speed limit.

## Module configuration (As-Built) – auto start-stop

**Config tab.** Reads the FORScan As-Built fields related to auto start-stop and lets you change
them, **only while the ignition is ON and the engine is OFF** (rpm = 0, speed = 0). The check
repeats every 3 s, and again right before each write.

| Module | Address | Mask | Field |
|---|---|---|---|
| APIM (SYNC) | 7D0-09-02 | `xxxx xxxx *x--` | Bit2 – Auto Stop Start disabled |
| APIM (SYNC) | 7D0-01-02 | `xxxx *xxx xx--` | Bit1 – Start/Stop option |
| IPC | 720-01-01 | `xxxx *xxx xx--` | Bit2 – Auto Stop Start |
| DDM | 740-06-01 | `xxxx xxxx x*--` | nibble: 0 = disabled, 1 = enabled |
| PDM | 741-06-01 | `xxxx xxxx x*--` | nibble: 0 = disabled, 1 = enabled |
| PSCM | 730-03-01 | `xxxx xxxx **--` | **read-only** (steering module is never written) |

How it works:
* Block `NN` is UDS identifier `DE00 + NN-1` (7D0-09 → DE08). Line `LL` is bytes `(LL-1)*5 … +4`.
  The last two FORScan characters are a display checksum and are not sent to the module.
  "BitN" means the bit with value N inside the `*` hex digit.
* The screen shows each line in FORScan format. **Compare it with FORScan before your first
  change.** If they differ, the mapping doesn't fit your module, so don't write.
* Write sequence: re-read and check the data hasn't changed → `10 03` → `2E DExx <block>`
  → read back and verify → `10 01`. The original block is stored on the first change, and
  *Restore original* writes it back.
* Switch the ignition off and on after a change.
* If a module answers `NRC 0x33`, it needs Ford security access. Use FORScan for that module.

## DPF data

Default PIDs are the standard SAE J1979 diesel PIDs, which emission-certified diesels report:

| Value | PID | Formula |
|---|---|---|
| **Regeneration active** | 01 8B | `bit(B,0)` |
| Regen type (active/passive) | 01 8B | `bit(B,1)` |
| Normalised soot load (regen trigger %) | 01 8B | `C*100/255` |
| Avg. time / distance between regens | 01 8B | `u16(D,E)` / `u16(F,G)` |
| DPF differential pressure | 01 7A | `s16(B,C)/100` kPa |
| DPF inlet / outlet temperature | 01 7C | `u16(B,C)/10-40` °C |
| EGT sensors | 01 78 | `u16(B,C)/10-40` °C |

The regeneration banner uses the ECU's regen flag when it's available. If it isn't, it falls back
to a heuristic: DPF inlet/EGT ≥ 450 °C (configurable) for 3 samples counts as *regeneration
likely*.

Ford-specific soot mass and "distance since last regen" (mode 22) are **not publicly documented
for the Ranger**. Two candidates reported for other Ford diesels are included but **disabled**.
Use *Console → DID scan* on `7E0` (e.g. range `0400–04FF`, `F400–F4FF`) to find yours, then add
them in the PIDs tab with your own formula. Scans are read-only.

## Fully automatic operation (Tbox / head unit)

Settings → *Start when this device boots* + *Background operation & regen pop-up*:

* The service starts on boot, on fast-boot, after an app update and when the app is opened. It
  then keeps reconnecting to the adapter every 5 s until it succeeds, with no user interaction.
* Grant **Display over other apps**, **Not battery-optimised**, **Notifications** and
  **Full-screen alerts** (status ✔/✖ with *Allow* buttons).
* When a regeneration starts, the app comes to the front on the Dashboard and a floating orange
  **"🔥 DPF REGEN m:ss"** badge stays on top of every other app until it ends. Tap the badge to
  open the app.

## Home Assistant

Settings → *Home Assistant*: URL (e.g. your Nabu Casa / external URL, reachable over the Tbox's
internet), a **long-lived access token** (stored only on the device, never exported), entity
prefix (default `ranger_obd`, so it doesn't mix with the HA companion app's `ranger_*` entities
if the Tbox also runs it) and interval. Data is pushed through HA's REST API (`POST /api/states/...`), with no
integration needed:

* `binary_sensor.<prefix>_dpf_regeneration` (on/off, `since`, `source`)
* `sensor.<prefix>_dpf_state`, `sensor.<prefix>_dpf_last_regeneration` (timestamp, duration)
* `sensor.<prefix>_<pid id>` for every supported value, e.g. `_regen_trigger` (soot %), `_egt2`,
  `_rpm`, `_speed`, with proper units and device classes
* `sensor.<prefix>_obd_connection`, `binary_sensor.<prefix>_ignition`, `sensor.<prefix>_adapter_voltage`

Only changed values are sent each interval to save mobile data. Everything is re-sent every 5 min,
and regen start/stop is sent immediately. REST-created entities disappear on an HA restart and
come back with the next full push (at most 5 min).

## Project layout

```
core/   pure Kotlin – ELM327 driver, ISO-TP reassembly, UDS client, bus switching,
        formula engine, DPF analyzer, action scripts, session state machine (+ unit tests)
app/    Android – Bluetooth Classic/BLE transports, foreground service, companion-device
        auto-start, notifications, Compose UI (Dashboard, Startup, PIDs, Console, Settings)
```

Run the core tests with `./gradlew :core:test`.
