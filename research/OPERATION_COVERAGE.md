# Operation coverage: recovered command space vs. exposed operations

A cross-app audit of **which recovered device commands the KARR Key apps
actually expose as guided operations**, and — for the ones they do not — what
is still missing before they safely could. It exists to serve the project goal
of surfacing every bit of original-app functionality *without* asserting
protocol provenance the retained notes do not support.

This is written findings only. It names commands and classifications; it does
not contain payloads, keys, captures, or reconstructed source. Exact caller
payloads live in the evidence repository (`neednotapply/KARR-Key-research`) and,
once exposed, in the code's `source`-cited catalog actions and decoders — not
here. As of the 2026-12-22 update below, those callers are read first-hand from
that repo's decompiled managed assemblies rather than inferred from retained
notes.

## Sources

| Source | Role in this audit |
|---|---|
| `shared/protocol/.../QtCommand.kt` | The recovered command space: `0..78`, `253`, `254`, `255`. |
| `shared/protocol/.../QtCommandProfile.kt` | A-priori risk/layer classification of **every** command (exhaustive `when`, no `else`). |
| `shared/protocol/.../RecoveredWorkflowCatalog.kt` | The curated operations the apps actually surface — caller-backed, or for payload-free reads hardware-confirmed (see the 2026-12-24 provenance update). Invariant: every visible operation sends one distinct recovered packet. |
| `shared/protocol/.../QtResponseDecoder.kt` | The recovered response decoders (14 commands decoded to human-readable fields). |
| `karr_*/KNOWN_DATA.md` | Per-app recovered feature lists (Customer v2.15, Dealer v3.131, Installer v1.39). |

## What is exposed today

The catalog surfaces **33 distinct commands** as guided operations or reads
(authorization- and model-gated), covering the common field workflow:

- **Controls:** `LOCK_DOORS`, `UNLOCK_DOORS`, `SILENT_LOCK`, `SILENT_UNLOCK`,
  `VEHICLE_CONTROL` (trunk plus the recovered OEM-disarm / horn / park-lights /
  OEM-trigger output tests, and experimental alarm/immobilizer-output tests),
  `CHANGE_MODE` (Installer/Dealer/User/No-sale/BCA + valet/return), `BUMP_TEST`,
  `REMOTE_LEARN` (start/stop), `CLEAR_REMOTES`, `CLEAR_VIOLATIONS`,
  `RESET_TO_DEFAULT` (factory reset, installer-only, confirm-gated).
- **Reads (19):** `READ_ALL_SETTINGS`, `READ_SPECIFIC_SETTING`, `READ_STATE`,
  `READ_MODE`, `READ_VIN`, `READ_SERIAL`, `READ_FIRMWARE_VERSION`,
  `READ_VIOLATIONS`, `READ_VIOLATION_INHIBIT`, `READ_VEHICLE_BATTERY_VOLTAGE`,
  `READ_RESET_CAUSE`, `READ_IO_PROTECTION`, `GET_TILT_SENSITIVITY`,
  `READ_REMOTES`, `CAN_FILENAME`, `CAN_FILE_VERSION`,
  `CAN_READ_FLAG`, `CHECK_CAN_ERRORS`, `DEBUG_MESSAGE`. (`BUS_STATE` and
  `GMLAN_TIMING_READ` were withdrawn — see the 2026-12-24 provenance update.)

The raw command console additionally lists the classified commands that are
neither guided operations nor protocol internals (the irreducible set — see the
console-retirement updates below); this audit is about the *guided* operation
surface, which is deliberately narrower (caller-backed or, for payload-free
reads, hardware-confirmed — see the 2026-12-24 provenance update).

## Update 2026-12-22 — evidence-repo callers decompiled first-hand

The evidence-repo APKs (`FRMSWTBLEInstaller` 1.39, `FRMBLEDealerApp` 3.131,
`QTAP` 2.15) are Xamarin/Mono: their C# logic ships AOT in `libxamarin-app.so`
and as managed assemblies packed in a Xamarin `XABA` AssemblyStore blob. Those
assemblies were extracted from the blob and decompiled, so send call-sites and
response parsers are now read first-hand rather than inferred. The packet framer
(`Generate`) was re-read in all three apps and matches
`QtProtocolCodec.generateOriginal`/`parseOriginal` exactly, including that the
`0xAA` start byte is excluded from the two's-complement checksum.

**Caller + payload now confirmed** (ready to expose or decode; the bytes live in
the code's `source`-cited actions and decoders, not in this doc):

- **`LEARN_DOORS` (43)** — distinct installer learn steps, each a one-byte
  selector confirmed at its own button handler (learn wired doors, learn trunk,
  dome-light-fade confirm, dealer arm/disarm learn). The meaning is the enclosing
  handler, **not** `EnumQTDoorId` — that door-id enum does not apply here.
  Closes the Section B `LEARN_DOORS` item.
- **`SNOW_MODE` (71)** — dealer "snow mode": a set call carrying a duration in
  hours plus an empty-payload query. Closes the Section B snow-mode item.
  `ELITE_MODE` (73) was **not** found in these three apps and stays pending.
- **`VEHICLE_CONTROL` (24) output family** — a one-byte output selector confirmed
  across six installer "Test &lt;output&gt;" buttons (OEM disarm, horn, immobilizer,
  park lights, OEM trigger, trunk pop) and the customer trunk-pop button; widens
  the currently-experimental alarm/immobilizer tests into the full recovered
  named-output set.
- **`CHANGE_MODE` (5)**, **`BUMP_TEST` (48)**, **`REMOTE_TEST_MODE` (58)**,
  **`REMOTE_LEARN` (53)**, **`RESET_TO_DEFAULT` (23)** — each a fixed one-byte or
  empty payload confirmed at a user-facing control.

**Response layouts now recovered** (decoder candidates):

- **`READ_STATE` (33)** — the dealer parses a 23-byte variant whose trailing
  bytes carry a little-endian GPS position (scaled latitude/longitude) alongside
  the door/ignition/armed bit flags. Backing for a "vehicle position" surface.
- **`CHECK_CAN_ERRORS` (42)** — four independent bus-health flag bytes (bus-off,
  RX-passive, TX-passive, transmit-error).
- **`CAN_READ_FLAG` (19)** — a single flag byte.
- **`READ_REMOTES` (57)** — eight fixed-size 5-byte remote records.
- **`VEHICLE_EVENT` (13)** — an unsolicited push: byte 0 is an `EnumQTInputs`
  event source (ignition, doors, arm/disarm, bump, valet, …), with an
  event-specific second byte (e.g. ignition on/off).

**Confirmed, deliberately still out of scope:** **`SET_SECURE_KEY` (78)** sends
the unit's stored encryption key (Base64-decoded) right after `AuthSuccess` when
encrypted mode is off — key material; it stays out of the guided surface and the
console, as Section C already holds. `WRITE_VIOLATION_INHIBIT` (41, a per-door
inhibit bitmask) and `WRITE_VIN` (36, a UTF-8 VIN string) now have confirmed
payload shapes but remain Section C writes — exposable only as a separately
reviewed, confirm-gated decision.

**Still no caller found** in these three apps (stay pending, not exposed):
`ELITE_MODE` (73), `SET_TILT_SENSITIVITY` (49), `SET_MOVEMENT_SENSITIVITY` (76),
`GET_MOVEMENT_SENSITIVITY` (77), `SECURE_ARM` (68), `SECURE_DISARM` (69),
`DOOR_CHANGE` (51), `READ_GPIO` (9), `READ_MODE_HISTORY` (70).

## Update 2026-12-22 — complete send-side inventory

Every command the apps transmit goes through a single primitive,
`TransparentData.Send(EnumQTCommand, payload)`. The installer (103 sites) and
customer (31 sites) call it with **literal** enum members, so enumerating those
call sites yields the authoritative client send surface; the dealer app routes
the same primitive through a variable, so its sends mirror commands already
covered rather than adding new literal ones. Cross-referencing that surface
against the catalog leaves only two payload-free, caller-confirmed commands that
were still console-only:

- **`RESET_TO_DEFAULT` (23)** — now exposed as the confirm-gated installer
  "Reset unit to factory defaults" operation (see *What is exposed*). One fewer
  console-only command that needed hand-typed hex.
- **`DISCONNECT_BT`** — sent by the apps only as protocol teardown immediately
  before dropping the BLE link, never as an operator action; it stays a
  transport internal (Section C), and its empty payload already needs no hex.

`WRITE_VIOLATION_INHIBIT` (41) was the one remaining send whose payload the
console still filled by hand. Its payload is fully recovered — a 16-bit
little-endian bitfield with one bit per alarm input (shock, hood, trunk, the
four doors, tilt), the drivers-door bit differing between QT6 CAN and every
other model — read first-hand from the customer app's
`ViolationViewModel.UpdateInhibit` reader and `GetInhibit` writer, which agree.
That bit map now lives in one shared `ViolationInhibit` model used by both the
read decoder and a new write surface: the console's `WRITE_VIOLATION_INHIBIT`
row offers a named, model-aware toggle chip per input and fills the two-byte
mask in, so the command no longer needs hand-typed hex. It mirrors the recovered
customer app, whose own inhibit screen is a column of per-input switches
(`swcInhibitDoorDriver`, `swcInhibitTrunk`, `swcInhibitHood`, …) over a
load → toggle → write flow.

This inventory also corroborates the callerless-reads finding from the read
side: `SET_TILT_SENSITIVITY` (49), `SET_MOVEMENT_SENSITIVITY` (76),
`SECURE_ARM` (68), `SECURE_DISARM` (69) and `DOOR_CHANGE` (51) appear at **no**
`TransparentData.Send` site — enum-only, so they stay unexposed by evidence.

## Update 2026-12-23 — snow mode no-hex editor; send surface exhausted in both dispatch forms

**`SNOW_MODE` (71) is now a no-hex console editor.** Its sends are recovered
byte-exact from the dealer app (`FRMBLEDealerApp` 3.131): `UpdateSnowMode` sends
one byte of duration in hours (only when hours > 0), and `GetSnowMode` sends an
empty-payload query. The console's `SNOW_MODE` row now offers a numeric
"Duration (hours, 1–255)" field that fills the one-byte payload and a "Query
current" button that sends the empty query, so the command no longer needs
hand-typed hex. A shared, unit-tested `SnowMode` model holds the one-byte
encoding. The query *response* is deliberately **not** decoded: the dealer reads
snow-mode state from the BLE advertisement record, not from a command-71 reply,
so no 71 response layout is recovered. This makes `SNOW_MODE` the second former
hex-only console command (after `WRITE_VIOLATION_INHIBIT`) given a named no-hex
surface.

**The send-side inventory is now complete in both dispatch forms.** The dealer
app does not call `Send` with literal enum members the way the installer and
customer apps do — it dispatches through numeric casts, `Send((EnumQtCommand)N,
…)`. An exhaustive sweep of every such cast site yields opcodes
`5, 7, 11, 12, 15, 25–28, 30, 33, 34, 44, 45, 53, 56, 71, 78, 254` — all already
exposed as operations/reads (`CHANGE_MODE`, `LOCK`/`UNLOCK_DOORS`, `READ_*`,
`REMOTE_LEARN`, `CLEAR_REMOTES`, `SNOW_MODE`) or intentionally out of scope
(CAN-file/bootloader `7`/`25–28`, auth `15`, `DISCONNECT_BT` `45`,
`SET_SECURE_KEY` `78`, `NONE` marker). No new exposable command hides behind the
cast dispatch.

A targeted sweep for the still-pending opcodes — `READ_GPIO` (9),
`SET_TILT_SENSITIVITY` (49), `DOOR_CHANGE` (51), `SECURE_ARM` (68),
`SECURE_DISARM` (69), `READ_MODE_HISTORY` (70), `ELITE_MODE` (73),
`SET_MOVEMENT_SENSITIVITY` (76), `GET_MOVEMENT_SENSITIVITY` (77) — finds **no
caller in either dispatch form across any of the three apps** (no literal member,
no numeric cast). They were "pending, caller not yet found"; they are now
**confirmed callerless by evidence** and cannot be exposed without inventing a
payload, which the closing rule forbids. The send surface is therefore provably
exhausted: every command any app actually transmits is exposed, decoded, or
given a named no-hex surface, except those deliberately held out of scope.

## The gap

Commands that are classified in `QtCommandProfile` and, per the per-app
`KNOWN_DATA.md`, correspond to **real original-app features**, but are not yet
exposed as guided operations. Grouped by what is still needed. None is a code
defect — each is an intentional omission pending evidence, recorded here so the
decision is visible rather than forgotten.

> Several items below are now caller-confirmed — see the **2026-12-22 update**
> above. `LEARN_DOORS` and `SNOW_MODE` are closed; the rest stay pending because
> no caller was found in the three decompiled apps.

### A. Safe reads — low risk, likely empty payload, strong candidates

| Command | Classified | Why it is a candidate | What's needed |
|---|---|---|---|
| `GET_MOVEMENT_SENSITIVITY` (77) | Safe read, CORE | Exact symmetric pair of the **exposed** `GET_TILT_SENSITIVITY` (49→50/77 are the tilt+movement sensitivity controls Customer/Dealer expose); same empty-payload read shape. Its absence while tilt is present reads as an asymmetry, not a decision. | Confirm a recovered caller issues it (the catalog's read bar is "a shared recovered BLE caller reads it"). |
| `READ_MODE_HISTORY` (70) | Safe read, CORE | Dealer KNOWN_DATA lists **"statistics"** and mode history as a dealer surface; this is the plausible backing read. | Confirm caller + response layout before decoding (today it would show raw bytes). |
| `READ_GPIO` (9) | Safe read, CORE | Pairs with the exposed `READ_IO_PROTECTION`; raw IO-pin state read. | Confirm caller; define whether a pin-select payload is required. |

`READ_REGISTER` (72) is **not** grouped here despite being a read: it takes a
raw register-address payload, so it is a targeted diagnostic, not a safe
fire-and-read.

### B. Reversible state changes — research-confirmed features, payload unknown

| Command | Classified | Original-app feature (KNOWN_DATA) | What's needed |
|---|---|---|---|
| `ELITE_MODE` (73) | State change, CORE | Dealer **"tent / snow modes"** | Caller + payload. `SNOW_MODE` (71) is now **exposed** as a no-hex console editor (see the 2026-12-23 update); `ELITE_MODE` has no caller in any of the three apps and stays pending. |
| `LOW_POWER_OR_REPAIR_MODE` (46) | State change, CORE | Customer **"repair mode"** / local diagnostic | Caller + payload; define the reversible transition and its confirm-read. |
| `SECURE_ARM` (68), `SECURE_DISARM` (69) | State change, CORE | Customer arm/disarm family (distinct from `LOCK`/`UNLOCK`/`SILENT_*`) | Caller + payload; clarify how they differ from the exposed arm/disarm controls so two near-identical operations are not shown without cause. |
| `SET_TILT_SENSITIVITY` (49), `SET_MOVEMENT_SENSITIVITY` (76) | State change, CORE | Sensitivity configuration (the write side of the reads above) | The value-byte range/encoding from the recovered caller. |
| `LEARN_DOORS` (43), `DOOR_CHANGE` (51) | State change (`LEARN_DOORS`: CORE; `DOOR_CHANGE`: CAN bus) | Installer door-learn routine | Caller + the multi-step learn sequence. `LEARN_DOORS` is a hardwired door-trigger learn, shown on wired QT6 units (Blue/Green/Red) and hidden on CAN units. |

### C. Intentionally out of scope (not gaps to close casually)

Left out on purpose; exposing any of these is a deliberate, separately-reviewed
decision, not parity work:

- **Destructive / provisioning:** `WRITE_SPECIFIC_SETTING`, `WRITE_VIN`,
  `RESET_UNIT`, `SET_SECURE_KEY`, `CONFIGURE_GPIO`. (`RESET_TO_DEFAULT` was in
  this group; it is now exposed as a
  confirm-gated installer operation — payload-free with a confirmed caller,
  structurally the same as the already-exposed `CLEAR_REMOTES`, unlike the
  dynamic-payload writes beside it. `WRITE_VIOLATION_INHIBIT` stays off the
  guided-operation surface, but is no longer hex-only: the console now builds its
  two-byte mask from named, model-aware per-input toggles — see the send-side
  inventory update. `WRITE_ALL_SETTINGS` likewise left this group on 2026-12-23:
  its recovered customer-app caller is now a no-hex settings editor — see the
  update below. `WRITE_SPECIFIC_SETTING` (4) stays out: the customer app has no
  sender for it, so the whole-blob `WRITE_ALL_SETTINGS` is the recovered write
  path.)
- **CAN file transfer / bootloader:** `START_CAN_FILE_DOWNLOAD`,
  `CAN_FILE_CHUNK`, `CAN_FILE_DOWNLOAD_COMPLETE`, `CAN_BAUD_FILE`,
  `CAN_LEARN_MODE`, `CAN_FILE_DELETE`, `BOOTLOAD_*`. Installer KNOWN_DATA is
  explicit that these need signed artifacts, hash/compatibility checks, power
  preconditions, serialized acknowledged chunks, and protocol-safe
  cancellation — a workstream, not an operation.
- **`ALARM_TRIGGER` (75):** sounds the siren; already reachable (confirm-gated)
  in the console, and the recovered *customer*-facing path to it is the
  `VEHICLE_CONTROL` alarm-output selector already exposed as an experimental
  test, not a bare `ALARM_TRIGGER`.
- **Auth/transport/markers:** `REQUEST_AUTH`, `PROVIDE_AUTH`, `DISCONNECT_BT`,
  `VEHICLE_EVENT`, and all unit-emitted `*_READY`/`*_LEARNT`/`ACK_*` response
  codes are protocol internals, not operator actions.

## Decoder coverage (secondary gap)

`QtResponseDecoder` decodes **13** commands to fields: the nine device reads
(`READ_ALL_SETTINGS`, `READ_SPECIFIC_SETTING`, `READ_STATE`, `READ_MODE`,
`READ_VIN`, `READ_VIOLATIONS`, `READ_VIOLATION_INHIBIT`,
`READ_FIRMWARE_VERSION`, `READ_VEHICLE_BATTERY_VOLTAGE`) plus `CHECK_CAN_ERRORS`
(four bus-health flag bytes), `CAN_READ_FLAG` (a single status byte),
`READ_REMOTES` (eight 5-byte records, each a little-endian serial plus active
and battery-low flags), and the unsolicited `VEHICLE_EVENT` push (event-source
byte plus per-source detail: ignition, doors, bump, valet, arm/disarm, bus
state). The CAN, remotes and event layouts were all confirmed first-hand in the
recovered handlers — `VEHICLE_EVENT` in the installer's `HandleVehicleEvents`
dispatcher, with its framing (`Data[0]` source, ignition `Data[1]` state)
corroborated in the customer app. Because `VEHICLE_EVENT` is an unsolicited
push, it is now surfaced end to end: a shared `vehicleEvents` observer filters
the live notification stream and both apps show a "Recent vehicle events" feed
on the dashboard. `READ_STATE`'s GPS position is already decoded.

The remaining exposed reads shown raw (`READ_SERIAL`, `READ_RESET_CAUSE`,
`READ_IO_PROTECTION`, `GET_TILT_SENSITIVITY`, `CAN_FILENAME`, `CAN_FILE_VERSION`)
stay raw by evidence, not omission: a
first-hand sweep of all three decompiled apps (2026-12-22) found them
**enum-only** — no caller sends or parses them — as are `READ_GPIO` (9),
`CONFIGURE_GPIO` (10) and `DOOR_CHANGE` (51). With no recovered caller a decoder
would have to invent a byte layout, which the closing rule below forbids. Every
read that *does* have a recovered caller is now decoded.

The M5Stick firmware now mirrors **7 of the 9**
(`decodeModeResponse`/`State`/`Battery`/`Firmware`/`Violations`, plus
`decodeViolationInhibit` and `decodeSettings`, added for the firmware's
`READ_VIOLATION_INHIBIT` (opcode 40) and `READ_ALL_SETTINGS` (opcode 1) reads).
The two not ported as structured decoders are `decodeVin` and
`decodeSpecificSetting`, but neither is a meaningful gap: the firmware already
surfaces VIN as ASCII plus its own offline make/model/year decode (Kotlin's
`decodeVin` leans on the online NHTSA vPIC service the device cannot reach), and
`READ_SPECIFIC_SETTING` is selector-driven — a poor fit for the two-button UI,
where `READ_ALL_SETTINGS` already shows the same data. Firmware decoder parity
is thus effectively complete for this device's purpose.

## Rule for closing any Section-A/B item

Expose it only when a recovered caller for that command is confirmed in the
evidence archive and its payload is known; cite that caller in the action's
`source`, add the operation to `RecoveredWorkflowCatalog`, and — where a
response layout is recovered — add a `QtResponseDecoder` case. Do **not**
expose on symmetry or naming alone: a classified command name is not a caller,
the same way a stripped native function is left honestly auto-named rather than
guessed.

## Update 2026-12-23 — full enum-inventory cross-check (customer app)

An independent re-extraction of `QTAP` 2.15 reconfirmed the command and
setting-value coverage from the primary artifact. `QTAP.dll` was unpacked from
the v2.15 `XABA` AssemblyStore blob in-session (pure-Python LZ4) and all 42
managed enums were read via a direct ECMA-335 metadata parse. The parse is
ground-truth-anchored: `EnumQTCommand` yields `RequestAuth`=14, `ProvideAuth`=15,
`AuthSuccess`=16, `Read_Mode`=34, and `EnumQTInputs` is a contiguous 0..17 — all
matching the retained notes and the shipped decoders.

- **Command space.** The customer app's `EnumQTCommand` is `0..63`, `67`,
  `253..255` — a strict subset of `QtCommand.kt` (`0..78`, `253..255`). No
  customer opcode is unmapped; `64..66` and `68..78` are the dealer/installer
  commands carried from `FRMBLEDealerApp`/`FRMSWTBLEInstaller`. Coverage is
  reconfirmed complete, not merely asserted.
- **Setting values.** The recovered `EnumQtParameter*` value sets match
  `QtResponseDecoder`'s `choice(...)` labels one-for-one, in ordinal order:
  LockDuration (3.5 s / short / double), ShortLockTime (600 / 400 / 800 ms),
  ChirpDuration (35 / 14 / 55 ms), ArmDisarmSensitivity (1.5 / 3 / 4.5 / 6),
  DealerArmType (passive after doors / after timer), ArmingTrigger (active low /
  high), Inhibit (automatic / active ground), AlarmColour (green / blue / red),
  Trigger (positive / negative), ShockLevel (0..15). The no-hex setting labels
  are therefore byte-accurate to the app's own enums, confirmed independently of
  the retained notes.
- **Inputs / outputs / modes.** `EnumQTInputs` (0..17) are all named by the
  event decoder. `EnumQTOutputs` has 11 ordinals, but only those with a recovered
  `VEHICLE_CONTROL` per-output test caller are exposed (OEM-disarm 0, horn 1,
  park-lights 3, OEM-trigger 4, alarm 7); the rest stay unexposed by the closing
  rule, not by oversight. `EnumQTMode` (0..7:
  Installer/Dealer/User/No-sale/BCA/Valet/Bootload/Unconfigured) is fully covered.

No new command, decoder, or operation is unlocked by this pass: every enum value
with a recovered caller is already surfaced, and enum names alone do not satisfy
the closing rule above. The value is the independent, primary-source
confirmation that the exposed surface is complete and the setting labels exact.

## Update 2026-12-23 — settings-write path recovered (customer app)

The customer app's own "Save settings" path was recovered first-hand from `QTAP`
2.15 (`QTAP.SettingsUnit.FullSettings`), decompiled with ILSpy from the in-hand
managed assembly. It sends **`WRITE_ALL_SETTINGS` (3)**, not
`WRITE_SPECIFIC_SETTING` (4): `TransparentData.Send(Write_all_settings,
FullSettings.GetBytes())`. `GetBytes{CAN,Blue,Green,Red,DR}` give the exact
per-model settings blob (22 bytes; 23 on Blue with the trailing park-light byte),
each field a recovered `EnumQtParameter*`/`EnumQt*` value at a fixed offset, with
offsets a model does not use written as 0. The matching `Parse*` readers confirm
our shipped `QtResponseDecoder` settings offsets byte-for-byte. The customer app
has **no sender** for `WRITE_SPECIFIC_SETTING` (4) — it appears only as a case in
the message dispatcher — so the customer-facing write surface is the whole-blob
write, not per-setting writes.

This closes the provenance gap for a no-hex settings editor: the write caller and
its payload are confirmed from a recovered, customer-facing caller. It is exposed
the same way `WRITE_VIOLATION_INHIBIT` is — a **no-hex editor, not a one-tap
operation** — that reads the current blob, offers named per-field choices (the
same value sets the decoder already names), and writes the edited blob back with
`WRITE_ALL_SETTINGS`, key- and confirm-gated. The recovered byte layout lives in
the code's `source`-cited `QtUnitSettings` model, not in this doc.

## Update 2026-12-23 — console made no-hex-first; CAN read-flag request byte clarified

**The command console now defaults to its recovered no-hex controls, with raw hex
behind an "Advanced" disclosure.** No new caller was recovered for this; it is a
presentation change over the payloads already confirmed above. For any command that
has a no-hex control — the `WRITE_VIOLATION_INHIBIT` toggle chips, the `SNOW_MODE`
duration field, or a recovered preset list (`REMOTE_TEST_MODE`,
`READ_SPECIFIC_SETTING`, and any Operations-derived preset) — the raw "Payload (hex)"
field is hidden by default behind an "Edit raw payload (advanced)" toggle, and the
recovered preset chips now show which value is active. Commands with no recovered
control still show the hex field by default, so nothing is hidden that has no no-hex
alternative, and no payload is invented. This advances the "users should not
hand-type hex" goal across the whole recovered surface at once rather than one
command at a time.

**`CAN_READ_FLAG` (19) request carries an ignored placeholder byte.** The customer
app issues the read as `TransparentData.Send(CAN_ReadFlag, new byte[1] { 0 })`
(`QTAP StartPage.UpdateDisplay`, gated to QT6 CAN v≥42 / DR1 CAN). Our app sends the
same command payload-free, and that was confirmed working on real hardware (a DR1 CAN
unit, User mode). The leading `0x00` is therefore a placeholder the firmware ignores,
not a selector — recorded here so the empty-payload send is not later mistaken for a
defect and "corrected" to match the decompiled byte.

## Update 2026-12-23 — customer-app UX gap analysis (commands covered; gaps are surfacing)

A feature-level gap analysis of the decompiled customer app (QTAP) against our app, then
verified against primary sources, confirms the **command surface is effectively complete**:
every user-facing BLE action in QTAP maps to an operation we already expose. The remaining
differences are **how recovered data is surfaced** (a live status view, push announcements)
and **app-side conveniences** — not unrecovered protocol. All items below rest on confirmed
customer-app callers; nothing is inferred by symmetry.

**Read_Mode status decode** (`StartPage.UpdateDisplay`, ~lines 354-358):
`mode = Data[0] & 7`; `armed = ((Data[0] & 8) >> 3) | ((Data[0] & 0x80) >> 7)` — armed on
**bit 3 OR bit 7**; `UnitType.Update(Data[1], Data[2])` → type = `Data[1] & 0xF`, hardware rev =
`(Data[1] >> 4) + 1`, firmware = `Data[2]`. Battery is a **separate** command 44 response
(~lines 457-458): `ToUInt16(Data,0) / 1000.0` V. QTAP re-reads `Read_Mode` every 10 s while the
start page is visible (not battery). → **App fix already landed:** our `decodeMode` tested bit 3
only and was corrected to bit 3 OR bit 7 (mask `0x88`, commit `5e8e300`); a unit arming via the
high bit had been mis-read as disarmed, which would also have tripped a false arm-confirm mismatch.
Live-status surfacing (typed battery/version fields + a status card) is queued; any periodic poll
must be serialized against user commands (the command exchange has no mutex).

**Remote_Learnt (54) push** (`StartPage.UpdateDisplay`, ~lines 640-643): QTAP shows
`"Remote Learned " + BitConverter.ToString(message.Data)` — it hex-dumps the **entire** payload,
checks no length and parses no field. No other handler exists in the customer app. → Provenance
limit: we may announce that a remote was learned and show the raw payload **labelled undecoded**;
the fob-ID byte layout/length is **not established**, so it must not be called a serial/fob ID or
matched to the 5-byte `READ_REMOTES` records.

**CAN_ReadFlag (19) button gating** (`StartPage.LoadButtons`, ~lines 1802-1851; query at ~374-376):
QTAP queries the flag only on the first mode read, for QT6 CAN v≥42 or DR1 CAN, then **hides
lock/unlock/silent-lock/silent-unlock when the returned byte is non-zero** (and, for Ford QT6 CAN,
hides them until any flag arrives). The hide branch has no model/version guard of its own, and the
flag's **meaning is not established** in the source. → We will surface a **non-hiding hint** only,
never hard-hide controls; the payload-free query is already hardware-confirmed on DR1 (see prior
update). QTAP's Ford default-hide is not reproduced.

**Violation-inhibit bit map** (`ViolationViewModel.cs`, ~lines 258-313), matches our
`ViolationInhibit.kt`: bit 0 shock, 1 driver/all doors (non-CAN), 2 hood, 3 trunk, 4 driver door
(QT6 CAN), 5 front-passenger, 6 rear-driver, 7 rear-passenger, 8 tilt. QTAP's Settings screen sends
`Write_all_settings`, waits ~150 ms, then `WriteInhibit()` (`Settings.cs:115, 221-238`). **Quirk not
to copy:** `Settings.cs:763` force-sets the tilt bit on load. → Queued app work: inhibit switches in
the unit-settings editor with current-mask pre-load and unknown/hidden-bit preservation (our no-hex
inhibit control currently lives only in the console and does not pre-load the mask, so a partial
selection clears the others).

**Out of scope / needs-RE:** scan-list battery from the BLE advertisement (`App.DeviceDiscovered`
reads `byte5 × 60 / 1000`) is **needs-RE** — the advertisement record must be confirmed on hardware.
Trips, logs, geofences, speed/push/SMS/email alerts, account/login, and server messaging
(request-position, remote lock/unlock, immobilizer on/off) are **server-side** in QTAP with no BLE
bytes, so they stay out of our Bluetooth-only scope.

## Update 2026-12-23 — inhibit writer builds the mask fresh; no-hex "Disable triggers" editor shipped

First-hand re-read of the customer app's inhibit **writer** (`ViolationViewModel.cs`): `WriteInhibit()`
(~line 320) sends `TransparentData.Send(Write_Violation_Inhibit, BitConverter.GetBytes(GetInhibit()))`,
and `GetInhibit()` (~line 277) builds its `ushort` from `num = 0`, OR-ing in only the eight named input
flags (`if (DriversDoor) …`, etc.). So the writer **builds the mask fresh and never preserves unmapped
(unknown) bits** — every `Write_Violation_Inhibit` the customer app sends has all non-named bits cleared.
This **corrects** the earlier queued-work note that assumed a write should *preserve* unknown/hidden bits:
the faithful behaviour is the opposite, and it is exactly our existing `ViolationInhibit.payloadOf`
(mask built from the selected inputs, unmapped = 0). The `UpdateInhibit`/`GetInhibit` pair still agree on
the bit map; this only concerns what the writer does with bits outside that map.

**Shipped (commit `5caa330`): a no-hex "Disable triggers" editor.** Rather than fold inhibits into the
settings editor (which would force a two-write `Write_all_settings` → ~150 ms → `WriteInhibit` sequence
the executor is not built for), inhibits get their **own single-command editor**, since
`Write_Violation_Inhibit` is independent of `Write_all_settings`. It mirrors the settings editor: a switch
per input, model-aware labels, its own Review-&-write confirmation, and one `Write_Violation_Inhibit` via
`payloadOf(selected)`. When a read shows unmapped bits, the editor cautions that writing will clear them —
the same as the customer app. The raw command console keeps its expert chips and gains a matching
"replaces the ENTIRE mask" caution. The editable mask is captured together with the address of the unit
that answered the read (bound like `readUnitAddress`) and used only while that address stays connected, so
one unit's mask can never seed a write to another. We did **not** copy QTAP's `Settings.cs:763`
force-tilt-on-load quirk. Reviewed adversarially on two lenses (write-path/provenance and Compose
state/cross-unit safety) before landing.

## Update 2026-12-23 — live status seeded from the handshake; decoder count now 14; "where I parked" provenance

**Live unit status seeded from the handshake and kept current (commit `ba8755c`).** The dashboard
status card no longer waits for the first user-run read: armed state and unit version are taken from
the connect handshake's `READ_MODE` and shown immediately, then kept in step with every later
`READ_MODE` (the passive heartbeats and the post-command mode re-read the controller already folds
into connection state). The armed decode is re-confirmed first-hand against the customer app —
`StartPage.cs:358` computes `Armed = ((Data[0] & 8) >> 3) | ((Data[0] & 0x80) >> 7)` (bit 3 OR
bit 7), the same mask the shared decoder uses; version is `Data[2]` and type/hardware `Data[1]`
(`UnitTypeQT.Update(Data[1], Data[2])`). No new protocol surface — the handshake already carried
these bytes; the change only stops discarding them. An independent review caught that seeding once
would let the card show a stale armed state after a later heartbeat refreshed the connection, so the
card tracks the live value, not a connect-time snapshot.

**Decoder count is now 14.** The "Decoder coverage" section above enumerates thirteen; the
fourteenth is the unsolicited `REMOTE_LEARNT` push (commit `1bf96c3`), decoded as an announce plus
the raw payload labelled undecoded — the fob-id layout is not established, so it is never read as a
serial or matched to `READ_REMOTES` records — and surfaced in the dashboard feed, which was
broadened from `VEHICLE_EVENT` alone and relabelled "Recent vehicle events" → "Recent unit events"
to fit both pushes. A spot re-audit of the event/state/violation decoders confirms each renders
every field it carries as a recovered-enum label (ignition, door id/state, bump kind, valet,
trigger source, arm/disarm inhibits, battery, GPS position) — no command with a recovered caller is
left as raw hex on the response card. The reads still shown raw remain the enum-only ones with no
caller, unchanged.

**Unit-reported GPS is already surfaced; QTAP's phone-location "where I parked" is a distinct,
server-bound feature we do not reproduce.** `READ_STATE`'s extended layout carries the *unit's own*
GPS, already decoded (`decodeVehiclePosition`) and plotted on the Map ("jump to reported").
Separately, QTAP's "store lock location" is the *phone's* GPS, captured on a lock via
`CrossGeolocator` (`StartPage.cs:333-336`; prompt "Please enable your gps to allow the app to store
lock location") and uploaded to QTAP's **server** through account-tied models — `LocationSave`
(`AccountVehicleId` + `SerialNo` + lat/lon + message) and `RequestLocation` (`accountvehicleid` +
`messagetype` + lat/lon + battery) — then shown via a "Last Location" button. We reproduce neither
the server upload nor the account. An on-device "where I parked" — store the phone fix locally on a
confirmed lock, show it on the Map, include it in "Clear map history" — remains the one customer-app
convenience not yet built. It is gated on the owner's privacy decisions, chiefly an "own / favourite
vehicle" gate: the app can connect to units that are not the user's, and must never store a
bystander's location. Recorded here as build-ready provenance; not built.

## Update 2026-12-23 — door-learn promoted to a guided no-hex operation

**`LEARN_DOORS` (43) is now four guided operations, not console presets.** The installer
door-learn routine — the four learn steps closed in the 2026-12-22 update (wired doors, trunk,
dome-light-fade confirm, dealer arm/disarm) — is now surfaced as four guided, no-hex operations
in the installer fitment catalog, driven like the other guided installer tests rather than
hand-picked from the advanced console. Because the console lists only commands that are not
already Operations, the old console preset was removed, so `LEARN_DOORS` now has exactly one
surface. No new caller and no new step: the same four recovered selectors, nothing invented. This
was a pure UX/surface change over already-confirmed payloads — a workflow that existed only as raw
console chips becoming a guided operation — found by auditing the recovered installer workflows
against our guided-operation catalog rather than our command coverage (which was already complete).

**Gating recorded, so the restrictions read as decisions and not omissions.** Three bounds sit on
top of the confirmed caller and payload:
- *Wired QT6 models only* (Blue, Green, Red; individual selectors are narrower). `LEARN_DOORS` is
  a hardwired door-trigger learn that the installer app exposes on wired QT6 units and hides on CAN
  units (QT6 CAN, DR1 CAN). Our earlier CAN-fitted gate was inverted and is corrected (decompile
  re-verified 2026-12-25, installer per-UnitId layout switch).
- *Installer mode only*, matching the bump test. Door-learn is a commissioning write issued from
  the installer app's fitment buttons, so it is gated to Installer mode; the app's implicit
  mode-driver then drives the unit to Installer mode (which authenticates with the dealer key)
  before sending, rather than letting a learn write go out in User mode under a customer key. This
  mode gate is an inference from the installer-app commissioning context — the original installer
  binaries are no longer on hand to re-confirm the exact live mode — taken as the conservative,
  consistent choice (its peer installer hardware routine, the bump test, is gated the same way). It
  narrows nothing that works: the mode-driver supplies the mode whenever the operator holds the
  dealer key.
- *Excluded from unattended auto-connect sweeps.* Each selector is one step of a
  physically-interactive, per-unit calibration (open a door, learn it, read back the result), not a
  fleet action; broadcasting one fragment out of order and out of physical context is meaningless,
  so it joins the existing per-unit sweep exclusions. A test pins this so the exclusion can never be
  dropped silently.

Confirmation is left one-tap: it is derived from the command classification (destructive /
experimental / arming) and `LEARN_DOORS` is a reversible state change, so a forced dialog would be
inconsistent with its peers (clear-violations, the installer output tests). The blast radius is
bounded instead by the installer role, the wired-model and Installer-mode gates, the sweep
exclusion, and the per-unit provisioned-key handshake (no bundled universal credentials).

## Update 2026-12-23 — UX-parity audit of the non-protocol surface; favorite-vehicle added

The protocol-coverage work above is complete, so this pass looked past the protocol at the
customer app's (QTAP) **non-protocol, user-facing surface** — the scan/connect flow, in-app
messaging and popups, the diagnostic screen, error-code wording, help/instructions, and the menu
pages — to find conveniences our apps had not mirrored. Method: parallel readers over the
decompiled page, view-model and service classes (`BluetoothScan`, `BleBond`, the message/toast
helpers, `DiagnosticMode` and its message models, the error enums, `KarrHelp`, `Instructions`,
the menu pages), each extracting only what the *user* sees and does, flagged for whether it leans
on the QTAP account/server.

**Conclusion: the non-protocol UX is overwhelmingly server/account-bound**, and that part is out
of scope by design (we run no server and hold no accounts): the command-delivery messages
("delivered -- 1-5 minutes to process", "the server responded ..."), the diagnostic screen (a
server-supplied code->message pass/fail catalog), account-filtered help, and login/logout. The
remainder is either already mirrored (our non-blocking Snackbar feedback vs. their toasts; the
scan and Bluetooth-off prompts) or an anti-pattern not worth copying (navigation handlers that
silently swallow exceptions).

**The one genuine, in-scope gap was the "favorite vehicle."** QTAP remembers a single favorite
unit and leans on it in the scan flow ("SEARCHING FOR FAVORITE" / "CONNECTING TO FAVORITE" /
"Favorite not in range"). Our apps had no favorite / saved / preferred-unit concept at all. This
is a pure usability feature over no new protocol, now added to both apps this session: persist
one chosen unit by BLE address, star it on its scan card, and pin it to the top of the list
(auto-connect-to-favorite deliberately deferred to a follow-up). Because our app can connect to
units that are **not** the user's, the favorite is also the prerequisite for an on-device "where
I parked" (the phone-GPS-on-lock convenience noted in the prior update): a parking memory must be
limited to a unit the user has marked as their own, or it could store a bystander's location.

Not pursued: QTAP's phone-location-on-lock upload to its server (we store nothing server-side);
the server diagnostic-message catalog; account / login and help filtering.

## Update 2026-12-23 — no-hex closure verified against QTAP's actual send sites

The recurring goal — a user should never have to type raw hex — is now verified from primary
sources rather than inferred from coverage. A pass over the customer app (QTAP) enumerated every
command it actually SENDS: `TransparentData.Send(EnumQTCommand, byte[])` (TransparentData.cs:430)
→ `QT_Protocol.Generate` → the single BLE write at `TransparentDataCharacteristic.WriteAsync`
(TransparentData.cs:134). Seventeen commands reach a send site, each with a literal enum value, so
the list is complete for this decompile. Cross-referenced by numeric code against the guided
operations (RecoveredWorkflowCatalog) and the console presets (researchedConsolePayloads), every
one is reachable WITHOUT hex:

- **13 guided no-hex operations:** read-all-settings (1), change-mode 01-05 (5), lock-doors (11),
  unlock-doors (12), can-read-flag (19), vehicle-control 0x0A (24), read-violations (31),
  clear-violations (32), read-mode (34), silent-lock (37), silent-unlock (38),
  read-violation-inhibit (40), read-vehicle-battery-voltage (44), remote-learn 00/01 (53).
- **2 dynamic-payload writes driven by no-hex editors:** Write_all_settings (3) via
  `UnitSettingsEditor`; Write_Violation_Inhibit (41) via `InhibitEditor` (plus console toggle
  chips). A user never hand-builds the settings blob or the 2-byte inhibit mask.
- **1 automatic:** ProvideAuth (15) is sent by the authentication handshake; no user action.

All 17 exist in our `QtCommand` enum. So the console's raw-hex field is now purely an expert escape
hatch: it carries only commands QTAP never sends a user — parked/dangerous/out-of-scope codes with
no recovered user-facing caller (secure-key, VIN, elite-mode, door-change, CAN/bootload transfers,
debug and unit-emitted marker codes). The last researched console preset, Remote_Test_Mode (58), is
confirmed defined-but-never-sent by QTAP (EnumQTCommand.cs:63 only; its Start/Stop payloads were
recovered from the installer APK, no longer on hand), so it stays a preset rather than a
guided operation whose role and gating we could no longer source faithfully.

Two differences surfaced by the same pass, under verification next (NOT hex gaps):
1. **Read framing.** QTAP's `Generate` emits a single `00` byte when a command's data is null, so
   its reads carry one `00`; our guided reads send an empty payload. Checking whether the recovered
   reads were hardware-confirmed in that empty form on real units, or whether the `00` matters.
2. **Role gating vs the customer app.** QTAP (the customer app, no role switching of its own) reads
   and clears violations from `ViolationViewModel` with no gate, yet our catalog builds the violation
   operations via `violationActions(DEALER_SOURCE)` under `dealer.violations`, and splits some
   change-mode operations under `installer.mode_switches`. Verifying whether our role gating
   under-serves a customer-role user relative to what QTAP's customer can do (an "edge out every bit
   of functionality" question), being careful that a mode change still needs the right key.

## Update 2026-12-23 — role-access verification: customer violation-clear restored; mode-switch gating confirmed correct

Observation 2 above resolved against primary sources (a four-way verification, then an adversarial
review of the fix).

**Violations — a real gap, now closed.** QTAP reaches its violations screen from `btnViolations`, a
button on the main `StartPage` (StartPage.cs:2270 -> :697 `PushModalAsync(new Violations())`), with
`ViolationViewModel` a global singleton (Shared.cs:716) — no diagnostic/dealer gate, no key prompt.
That screen both reads and clears violations over BLE. QTAP is the customer app with no role
switching of its own, so clearing violations is a plain customer action there. Our catalog, however,
built the violation operations only under the dealer-role `dealer.violations` feature: a customer
could read violations (they sit at the customer floor via the diagnostics feature) but not clear
them. We now expose read+clear at the customer floor through a new `customer.violation_log` feature,
faithful to the original. Two safety points preserved: the recovered clear is unchanged in payload
and still gated by the per-unit key and an authenticated BLE session; and because the erase is now
customer-reachable and also offered by the blanket auto-connect sweep, it was promoted from a
one-tap state-change to a *confirming* state-change (the tier the siren already uses) so every
surface confirms before wiping the log. It stays reversible-tier, not destructive — it cannot brick
or lock out a unit. The separate server-backed violation-history screen QTAP syncs to its account is
still out of scope (we hold nothing server-side).

**Mode switches — confirmed correct, no change.** The only mode changes QTAP's customer makes itself
are enter-valet and return-to-user, and both are already at our customer floor (the valet feature).
The Installer / Dealer / No-sale / Borrowed-Car transitions are split under the installer/dealer
surfaces because they come from the separate dealer and installer apps and each still requires the
corresponding key — gating them above the customer is faithful, not an over-restriction.

**Read framing — benign, no change.** The single `00` byte QTAP emits for a data-less read is a
null-payload framing artifact, not a selector; our empty-payload reads are equivalent. The one read
hardware-confirmed in the empty form (CAN flag, on a DR1 CAN unit) recorded the `00` explicitly as
an ignored placeholder. Confirming the remaining recovered reads in the empty form on hardware stays
a research to-do, not a code defect.

## Update 2026-12-23 — command-console retirement: full RE pass over every raw-console opcode

Goal from the maintainer: bring every "command console" listing forward into the guided operation
menu, fully RE each command so no operator ever types hex, and remove the "testing" area once that is
done. This update records the RE pass behind that work — a complete classification of every opcode
the raw console still exposes — and states, honestly, how far the console can go dark without
fabricating a single payload (which the closing rule forbids).

**What the raw console is.** It is the expert escape hatch: it lists every `QtCommand` that is *not*
already backed by a guided operation and *not* on the protocol (internal-only) layer, and lets an
operator send it by hand. Today that is exactly 40 of the 82 enum entries (82 − 33 operation-backed −
9 protocol-layer = 40). The retirement question for each of the 40 is: does it have a confirmed
caller *and* a concrete recovered payload (so it can become a no-hex operation), or not (so it
cannot, without inventing bytes)?

**The honest arithmetic.** 40 = 3 promotable + 2 already-covered-by-an-editor + 35 irreducible. Of
the 35 irreducible: 4 are inbound/automatic internals wrongly shown as operator-sendable (a defect,
fixed here); 1 is redundant with an existing operation; and 30 genuinely have no promotable form — 11
callerless core reads/state-changes with no recovered payload, and 19 destructive/parked workstreams
that were out of scope by safety from the start. Only the first 5 (3 + 2) plus the 5 defect/redundant
rows leave the console cleanly; the remaining 30 can only *lose their interactive surface*, not become
guided operations.

**Promotable (recovered caller + concrete payload → guided no-hex surface).**
- **REMOTE_TEST_MODE** — a start/stop RF remote-test window, recovered from the installer app only
  (the dealer app never sends it). Becomes two one-tap operations over the recovered start/stop bytes,
  mirroring the existing remote-learning start/stop pair. Floor: Installer (the only recovered caller),
  QT6 RED only.
- **SNOW_MODE** — the dealer "snow mode" temporary reduced-sensitivity window, recovered byte-exact
  from the dealer app's set/query callers: a set carrying a one-byte duration in hours, and an
  empty-payload query. The duration makes this a small no-hex editor (a duration field plus a query
  action), not a fixed one-tap, so it is promoted as its own feature-menu editor rather than a packet.
  Nuance preserved: the dealer reads current snow state from the unit's BLE *advertisement*, not from
  a reply to the query command, so a promoted "query" reads advertised state and does not expect a
  command reply. Floor: Dealer.
- **DISCONNECT_BT** — mechanically it qualifies (confirmed caller, fixed empty payload), but its only
  recovered caller is the app's *automatic* BLE-session teardown, not an operator action, and the
  app's own Disconnect control already ends the session through the transport. Disposition: drop the
  console row rather than promote a redundant "end session" button.

**Already covered by a no-hex editor (remove the duplicate console row).**
- **WRITE_ALL_SETTINGS** → the unit-settings editor (a confirmed whole-blob settings write).
- **WRITE_VIOLATION_INHIBIT** → the "Disable triggers" inhibit editor (replaces the entire inhibit
  mask, exactly as the customer app does).
Both are already reachable, no-hex and confirm-gated from the feature surface; their raw-console rows
are pure duplication and are suppressed.

**Inbound / automatic internals wrongly shown as sendable (a real defect, fixed).** Four commands
render today as hand-sendable console rows even though the RE shows they are never operator sends:
**VEHICLE_EVENT** (a unit→app event push — already surfaced correctly as the live event feed),
**REQUEST_AUTH** (the challenge the *unit* emits during the auth handshake), **PIC2_READY** (a
second-MCU handshake marker that two-MCU units emit *and* the installer sends automatically during
its PIC check — re-verified 2026-12-25 from `TransparentData.Send(EnumQTCommand.PIC2_Ready)` in the
installer, never an operator send), and **PROVIDE_AUTH** (sent only automatically inside the
auth handshake, its payload a per-challenge computed response the trace deliberately redacts).
VEHICLE_EVENT and REQUEST_AUTH are unit-emitted; PIC2_READY and PROVIDE_AUTH are automatic internal
sends, not operator sends. VEHICLE_EVENT, REQUEST_AUTH and PIC2_READY belong on the protocol
(internal-only) layer, and the automatic auth response (PROVIDE_AUTH) is suppressed from the console;
none loses any real capability. This is a no-fabrication correctness
fix and part of making the console go dark.

**Redundant (drop).** **ALARM_TRIGGER** — the siren is already reachable through the vehicle-control
alarm-output operation; the bare opcode did nothing on real DR1 hardware. Its console row is dropped,
not promoted.

**Irreducible — no promotable form without inventing bytes (kept documented, no interactive surface).**
Two buckets:
- *(a) Callerless core reads/state-changes with no recovered payload (13):* WRITE_SPECIFIC_SETTING,
  SET_TILT_SENSITIVITY, SET_MOVEMENT_SENSITIVITY, GET_MOVEMENT_SENSITIVITY, DOOR_CHANGE,
  LOW_POWER_OR_REPAIR_MODE, REMOTE_DEBUG, SECURE_ARM, SECURE_DISARM, READ_MODE_HISTORY, ELITE_MODE, BUS_STATE, GMLAN_TIMING_READ (the last two
  withdrawn as guided reads 2026-12-24 — neither a recovered caller nor hardware confirmation
  exists, so they return to this bucket; see the provenance update below).
  For these the gap is absence of evidence — no caller in any app on hand, and in several cases the
  request/response shape is unknown. Promoting any of them would mean fabricating a payload.
  (SECURE_ARM/DISARM and ELITE_MODE rest only on an a-priori profile guess; research has long flagged
  them "pending".)
- *(b) Out-of-scope-by-safety workstreams (19), parked even where a caller plausibly exists:* the
  bootloader/firmware-flash set (BOOTLOAD_ENTER/START/CHUNK/COMPLETE/STATUS and the second-MCU
  BOOTLOAD_ENTER_PIC2), the CAN-file transfer set (START_CAN_FILE_DOWNLOAD, CAN_FILE_CHUNK,
  CAN_FILE_DOWNLOAD_COMPLETE, CAN_BAUD_FILE, CAN_FILE_DELETE, CAN_LEARN_MODE), the secure-key transfer
  (SET_SECURE_KEY), the identity write (WRITE_VIN), the destructive reboot (RESET_UNIT), the raw
  IO/register ops (READ_GPIO, CONFIGURE_GPIO, READ_REGISTER), and the GM-LAN bus-timing write
  (GMLAN_TIMING_WRITE). These are signed-artifact, dynamic-slice, lock-out or raw-register operations
  — a multi-step workstream, not a one-tap guided op — and several carry a real brick/lock-out risk.
  They stay parked.

**So how dark can the console go?** Fully — *without fabricating any payload* — for every command
that has a real recovered use. After the promotions, editor routing, reclassification and drops
above, nothing with a concrete recovered payload remains as a raw-hex row. What is left is only the
32 irreducible opcodes, which cannot become guided operations without inventing bytes. Two defensible
end states, and the choice is the maintainer's — the one open decision in this workstream:
- **Option A (matches the stated goal):** delete the raw console entirely. The 32 keep their
  `QtCommand` enum and profile documentation for completeness but have no interactive surface. Net
  result: no testing area, and nothing promoted on a fabricated payload.
- **Option B:** keep one clearly-labelled, installer-gated, hidden-by-default "advanced protocol
  (unverified)" surface holding *only* the 32 irreducible opcodes, with raw entry and the existing
  accept/reject/timeout compatibility logging — i.e. a hardware-RE instrument, explicitly not
  presented as product features, retained only while on-hardware RE of the parked opcodes continues.
Either way the raw-hex surface disappears for every command that has a real recovered use, which is
the substance of the goal.

**Provenance caveat (SNOW_MODE, REMOTE_TEST_MODE).** Their payloads were recovered from
dealer (SNOW_MODE) and installer (REMOTE_TEST_MODE) decompiles that are no longer on hand. The bytes
are preserved in-code and attested here, which meets the closing-rule bar (confirmed caller + concrete
payload); each operation's role follows the app that held the caller (Dealer for SNOW_MODE, Installer
for REMOTE_TEST_MODE).

**Implementation status.** The promotions, editor routing, reclassification and drops land in the
apps as small increments (guided-operation catalog + console filter + protocol-layer profile); the
SNOW_MODE duration editor and the final A/B disposition of the raw console follow. No recovered
payload is fabricated or guessed at any step.

### Shrink landed (2026-12-23)

Both code increments are committed on `agent/refine-apps` (all five test suites green; not pushed):
- **Step 1 (10beaf1):** REMOTE_TEST_MODE promoted to two Dealer guided start/stop operations;
  VEHICLE_EVENT, REQUEST_AUTH and PIC2_READY moved to the PROTOCOL layer (they had been rendered as
  hand-sendable console rows — a defect); WRITE_ALL_SETTINGS, WRITE_VIOLATION_INHIBIT, ALARM_TRIGGER,
  DISCONNECT_BT and PROVIDE_AUTH suppressed from the console (each covered by a first-class surface
  elsewhere). Console 40 → 31.
- **Step 2 (4c0cbb5):** SNOW_MODE's recovered SET promoted to a guided Dealer duration-operation
  (`dealer.snow_window`, a no-hex hours field mirroring the READ_SPECIFIC_SETTING parameterized
  pattern). Console 31 → 30.

One honest refinement to the earlier "promotable" call for SNOW_MODE: its *query* (GetSnowMode) is
**not** shipped. The recovered dealer app reads the current window from the unit's BLE advertisement,
not from a reply to command 71, and no advertisement snow-state layout is recovered here — so a
standalone query could only ever time out. Reproducing that read faithfully needs the recovered
advertisement layout (a tracked research gap); the boundary is disclosed in-app via
`limitationFor("dealer.snow_window")`.

The console now lists exactly the 32 irreducible opcodes (13 callerless-with-no-recovered-payload +
19 out-of-scope-by-safety). Nothing promotable remains. The only open item is the console-fate
decision — Option A (delete the console entirely) vs Option B (keep one hidden, installer-gated
bench for the parked opcodes) — which is the maintainer's call. The 32 stay documented in the
QtCommand enum and QtCommandProfile regardless of that choice.

### Inbound decode re-verification (2026-12-23)

A fresh independent dual-sweep of the on-hand QTAP decompile — one pass mapping every
command-response parse site, one mapping scan-time advertisement parsing — re-confirms the
inbound decode surface is complete.

Every confirmed response parse site in QTAP is already decoded by `QtResponseDecoder`: unit
identity and armed state (Read_Mode), the full per-model settings layouts (Read_all_settings),
the violation-inhibit bitmap (Read_Violation_Inhibit), the violation history with each entry's
trigger source and age (Read_Violations), live vehicle events by input source (Vehicle_Event),
vehicle battery voltage (Read_VehicleBatteryVoltage), CAN-controller fault flags
(Check_CAN_Errors), the CAN read flag (CAN_ReadFlag), and the deliberately-undecoded
remote-learnt push. (Read_Remotes is decoded too, but its parse site is the installer app's
RemoteModel, not QTAP — see the remote-lifecycle correction below.) In several cases our decoder is a superset: the
Vehicle_Event dispatcher reproduces the installer's fuller HandleVehicleEvents (door, bump,
valet and bus detail), which the customer app only partially implements.

The sweep separately confirmed that enum definitions with no parse site — outputs, error codes,
learning state, and the door/bump/valet enums outside the event dispatcher — are correctly NOT
surfaced, consistent with the closing rule (a definition is not a caller).

One scan-time field remains. QTAP reads a battery-voltage byte carried in the advertisement and
shows it (a value, a colour band, and a pre-connect low-battery hint) before connecting. The
parse site is confirmed, but QTAP reads it from any advertisement record long enough to contain
it with no record-type check, substitutes a nominal placeholder when it is absent, and expresses
the position against the Xamarin Plugin.BLE record representation, which does not map one-to-one
onto the Android ScanRecord layout our client uses. Pinning the exact field in our representation
needs a real-unit advertisement capture, so it stays a tracked hardware-gated item: deliberately
not shipped, because a mis-mapped offset would display a wrong voltage. (Post-connect battery is
already decoded from Read_State and Read_VehicleBatteryVoltage.)

Net: the protocol's receive surface is exhausted to the same standard as its send surface. The
only remaining frontiers are hardware-gated (the advertisement battery) or require re-opening the
dealer/installer decompiles, which are not on hand this session.

## Update 2026-12-24 — firmware/hardware-revision display-parity question closed (no new protocol surface)

A standing live-status question — *should the card surface a firmware field, e.g. from
`READ_FIRMWARE_VERSION`?* — resolves to **no gap**. The live firmware the customer app shows is
`READ_MODE` `Data[2]`: `UnitTypeQT.Update` sets `firmware = Data[2]` (the byte analysis above, from
the `StartPage.cs` handshake parse), which is exactly the byte our dashboard already renders as the
unit version. So the card already carries QTAP's live firmware value under that label;
`READ_FIRMWARE_VERSION` is a separate on-demand command, not the source QTAP displays from, and its
absence from the card is not a parity gap.

The same `UnitTypeQT.Update` *computes* a hardware revision from `Data[1]`'s high nibble
(`(Data[1] >> 4) + 1`), but the recovered source shows no user-facing display of that revision — QTAP
shows the **model** (the low-nibble type), which `KarrUnitModel.fromTypeByte` already surfaces by
masking to that same low nibble. We therefore do not surface a separate revision number: rendering a
byte the original only computes and never shows would reach past the closing rule (a value with no
demonstrated display is not a recovered display field). This closes both the "firmware on the card"
and the "hardware revision" items as non-gaps — the card is at display parity with QTAP's.

This session's remaining changes were app reliability, carrying no new recovered-protocol surface:
fail-fast when the BLE link drops mid-command (`9963b4a`), foreground-pausing the live-status poll
(`0e0543e`), and thread-safe cross-thread publication of the desktop controller's session fields
(`7da61c8`) — each with an independent adversarial review. The send and receive surfaces remain
exhausted to the standard recorded above.

## Update 2026-12-24 — DR1 CAN `READ_SPECIFIC_SETTING` value decode confirmed against the on-unit capture

Cross-checking the evidence repo's `dr1_field_compatibility.md` — a Command-console pass against a
real **DR1 CAN** unit (firmware v7, User mode, captured 2026-08-17) — against our
decoder closes `READ_SPECIFIC_SETTING` for that model with **no gap, and with new hardware
provenance**. `QtResponseDecoder.decodeSpecificSetting` already renders the two-byte
`{selector, value}` response as plain text, and for `KarrUnitModel.DR1_CAN` routes the value byte
through `decodeDr1SpecificSetting` (selectors `0x00`–`0x15`), which reuses the recovered **FullSettings**
value tables (the same `Parse/GetBytes` layouts `decodeSettings` mirrors). Every one of the 13 current
values the capture recorded maps correctly through it — no raw bytes reach the user:

| Selector | Setting | On-unit value | Decoded |
|---|---|---|---|
| `0x00`/`0x01`/`0x07`/`0x15` | ignition auto-lock, ignition auto-unlock, OEM parking-light, BT-disconnect auto-lock | `0` | Off |
| `0x06` | arm / disarm tones | `1` | On |
| `0x02` | passive arm locks doors | `1` | Yes |
| `0x03` | user arming | `1` | Active |
| `0x04` | lock / unlock pulse | `2` | Double unlock |
| `0x05` | short-pulse duration | `1` | 400 ms |
| `0x0A` | confirmation chirp | `1` | 14 ms |
| `0x0B` | factory-alarm output | `2` | 3 seconds |
| `0x0E` | alarm output | `1` | Horn |
| `0x14` | dealer arming | `0` | Passive after doors |

(The `READ_ALL_SETTINGS` pass in the same capture read *Alarm color: Green* = selector `0x13` value
`0`, which `decodeDr1SpecificSetting` likewise renders "Green".) This raises the DR1 specific-setting
value tables from source-recovered to **source-recovered and hardware-confirmed**. The closing rule
is intact: the full option lists (e.g. `0x04`'s three choices) come from the recovered FullSettings
layout, not from the single observed value — the capture corroborates the decode, it is not its
source, and no field is exposed on the capture alone.

The capture's other half — which opcodes a DR1 CAN unit accepts vs. rejects (`ACK_ERROR 01` =
unsupported) — is exactly the per-model support data the on-device `CommandCompatStore` now records
automatically on every connected pass, so it needs no static table in code. The groups the overnight
Doze restart cut short — RF remotes, GM-LAN, PIC2 / 2nd MCU, bootloader, and protocol / response —
remain a hardware re-run to-do, not a code defect. The capture *did* record one no-reply pattern on
this unit, though: the lock variants (`LOCK_DOORS`, `SILENT_LOCK`) drew no unit reply while the
unlock variants ACK'd — a per-unit behavior note, not a send-surface gap, since both opcodes are
recovered and issued correctly.

## Update 2026-12-24 — provenance audit: two reads withdrawn, read citations made honest

An independent three-way audit of the catalog against this doc and the evidence — exposure
accounting, provenance, and an evidence gap-hunt, each a separate reader not primed by this doc's
conclusions — confirmed the functional surface is complete (every opcode is accounted for and no
user-operated BLE function with a recovered caller is missing), but caught a real provenance defect
that this doc's own "every catalog operation is caller-backed" invariant had masked.

**The defect.** The catalog's private `read()` helper stamped a single generic
`source = "Shared recovered BLE callers"` on every read but two. That string was applied both to
reads with a genuine recovered caller (`READ_MODE`, `READ_STATE`, `READ_VIOLATIONS`, `CAN_READ_FLAG`,
`CHECK_CAN_ERRORS`, `READ_REMOTES`, …) and to the eight this doc already recorded as **enum-only, no
caller** — blurring the exact distinction the closing rule turns on. Cross-checking those eight
against the evidence repo's `dr1_field_compatibility.md` split them cleanly:

- **Seven are hardware-confirmed.** `READ_SERIAL`, `DEBUG_MESSAGE`, `GET_TILT_SENSITIVITY`,
  `READ_RESET_CAUSE`, `READ_IO_PROTECTION`, `CAN_FILENAME`, and `CAN_FILE_VERSION` all appear in the
  DR1 capture's **Accepted (confirmed working)** table. No managed caller was recovered, but they
  provably respond on a real DR1 CAN unit — a legitimate, if weaker, empirical basis for exposing a
  payload-free read. They are now cited `HARDWARE_DR1_SOURCE`, not a false "recovered caller" claim.
  `READ_SPECIFIC_SETTING` is a related but distinct case: it carries a one-byte selector (so it is
  **not** payload-free) and has no recovered send caller, but its selector send was confirmed in the
  DR1 field survey and its response is decoded from the recovered FullSettings tables — cited
  `HARDWARE_DR1_SELECTOR_SOURCE` to state that hybrid basis exactly, not as a plain payload-free read.
- **Two have no basis at all.** `BUS_STATE` (`0x34`) and `GMLAN_TIMING_READ` are both in the
  capture's **"Not captured"** group and have no recovered caller, so they had been exposed as guided
  operations on enum/profile classification alone — precisely what the closing rule forbids.
  `GMLAN_TIMING_READ` is GM-LAN-specific and cannot even apply to the CAN units the dealer read was
  offered on. **Both are withdrawn** from the guided catalog. They stay classified in `QtCommand`/
  `QtCommandProfile` and reachable through the raw console, which grows **30 → 32** as a result — the
  honest home for a classified-but-unverified opcode.

**The fix in code.** `read()` now maps each command to an explicit provenance — caller-recovered
(`CUSTOMER_SOURCE`) or hardware-confirmed (`HARDWARE_DR1_SOURCE`) — and **fails closed**
(`error(...)`) on any unmapped read, so a read can never again be exposed under a generic "recovered"
label. The guided surface drops from 35 to **33 distinct commands** (49 command+payload operations);
the counts above are reconciled to match.

**The invariant reconciled.** This doc previously called every catalog operation "caller-backed". The
honest statement is **caller-backed _or_ hardware-confirmed**: a payload-free read confirmed on real
hardware is an acknowledged, named basis distinct from caller-recovery, never extended to a mutating
command. The one selector-carrying read, `READ_SPECIFIC_SETTING`, is cited distinctly
(`HARDWARE_DR1_SELECTOR_SOURCE`) as a hardware-confirmed selector plus a caller-derived decoder, so
its one-byte payload is never passed off as a plain payload-free read. Everything mutating still
requires a recovered caller.

**Firmware alarm sweep — examined, not a bug.** The audit also flagged that the M5Stick firmware's
`AutoSweep` can fire the alarm output (`VEHICLE_CONTROL` selector `0x07`, the siren) at each unit it
authenticates, where the Kotlin app excludes that experimental output from `autoConnectOperations`.
The firmware (`ui.cpp`) documents this as a deliberate, **explicit-user-requested** change — every
row sweepable and single-press-no-confirm — on the maintainer's own hardware RE bench. It is an
intentional divergence from the safety-gated consumer apps, not an oversight, and is left as-is.

No recovered payload was fabricated or guessed at any step; the change only withdraws unverified
exposures and makes the remaining reads' provenance honest.

## Update 2026-12-24 — settings-read surface confirmed complete (no per-selector build)

Chasing "edge out every bit of functionality", the DR1 field survey
(`dr1_field_compatibility.md`) was re-examined for `READ_SPECIFIC_SETTING` (`0x02`). It confirms a
two-byte `[echoed selector, value]` response and captures 13 meaningful selectors on real DR1
hardware (`0x00`–`0x0B`, `0x0E`, `0x14`, `0x15`; `0x08`/`0x09` respond but are unmapped, and
`0x0C`/`0x0D`/`0x0F`–`0x13` were not captured). The app exposes `READ_SPECIFIC_SETTING` only with
selector `0x00`, which raised the question of surfacing the rest as named reads.

It is **not worth building.** Every DR1-meaningful selector is already read, decoded, grouped and
**made editable** by the shipped `READ_ALL_SETTINGS` operation ("Read all unit settings"). The
specific-setting selector id equals the all-settings byte offset — e.g. `0x00`→offset 0 "Auto-lock
with ignition", `0x0E`→14 "Alarm output", `0x14`→20 "Dealer arming", `0x15`→21 "Auto-lock on
Bluetooth disconnect" — so `decodeSettings()` already covers the whole set in one read, while
per-selector operations (`qtSpecificSettingOptions` + `decodeDr1SpecificSetting()`) would only
re-surface the same fields one at a time. They would add operations-list clutter, not functionality,
and no setting is reachable *only* via `READ_SPECIFIC_SETTING`. The settings-read surface is
therefore complete; the single `read-specific-setting` operation is retained as a targeted-read
demonstration of the recovered command, and no further selectors are warranted.

## Update 2026-12-24 — first-hand decompile of all three apps (provenance upgrade; live-CAN, firmware and CAN-profile questions resolved)

An earlier note closed with the one open caveat that the remaining frontier "require[s] re-opening
the dealer/installer decompiles, which are not on hand this session." With the maintainer's
authorization to use local RE tooling, that is now done. All three APKs' managed assemblies were
extracted and decompiled first-hand — Xamarin `assemblies.blob` (XABA assembly store) → per-assembly
`XALZ`/LZ4 inflate → `ilspycmd` — and read directly: dealer `FRMBLEDealerApp` + `WebhouseStandard`,
installer `FRMSWTBLEInstaller` + `WebhouseStandard`, customer `QTAP`. This upgrades the basis for the
protocol findings from summarized (`KNOWN_DATA.md` + the on-hand QTAP pass) to **direct source**, and
it surfaced **no new app feature or decoder gap**. The confirmations, the live-CAN answer, and the
firmware / CAN-profile findings (a maintainer request) follow.

### Protocol confirmations (now first-hand)

- **Command enum — exact (dealer only).** The dealer app uses `Quantam.Protocol.EnumQtCommand` (in
  `WebhouseStandard`), contiguous `0..78` plus `CanMessage=253 / None=254 / AckError=255`, and our
  `QtCommand` is byte-for-byte identical to it (`LOW_POWER_OR_REPAIR_MODE(46)` = dealer `LowPowerMode`).
  The **installer does not carry this enum** — it ships its own `FRMSWTBLEInstaller.EnumQTCommand`, the
  smaller `0x00`–`0x3F` + `PIC2_Ready=67` set (same shape as customer QTAP; `Repair_Mode=46`, none of
  `0x40`–`0x4E`). So two of the three apps (customer and installer) run the older/smaller set and only
  the dealer runs the full `0..78`; this was checked per app, not assumed from the dealer.
- **Framing / crypto — dealer.** The dealer's `QtProtocolParser` (`WebhouseStandard`) is the recovered
  three-mode frame: `0xAA` original, `0xBB` counter, `0x55` encrypted (16-byte IV + AES-128-CBC over the
  counter packet, `PaddingMode.Zeros` on encrypt / `None` on decrypt, key = first 16 bytes of the
  caller-supplied encryption key), two's-complement additive checksum. The **installer's** `QT_Protocol`
  implements **only** the `0xAA` original frame (same checksum) — no `0xBB`/`0x55`, no counter or
  encrypted path.
- **Caller census — including the callerless set.** Every send goes through `TransparentData.Send` /
  `SendToQueue`. First-hand, **no app sends** `BUS_STATE`, `CAN_LEARN_MODE`, `REMOTE_DEBUG`,
  `GMLAN_TIMING_READ`, `READ_GPIO`, or `READ_REGISTER` — confirming their callerless status from source,
  not only the summaries. (`CHECK_CAN_ERRORS` has a receive handler in both dealer and QTAP but no
  recovered sender.)
- **Auth / ReadMode — exact.** `TransparentData.DataUpdate` drives `RequestAuth → GenerateHash(mode,
  challenge, serial, key?) → ProvideAuth`; `AuthSuccess` in counter mode with encryption off provisions
  `SET_SECURE_KEY` from the `CustomKey` (Section C, out of scope); `READ_MODE` decodes
  `Mode = Data[0] & 7`, `Armed = (Data[0] & 8) >> 3`, matching `decodeMode`. Behavioral note not
  previously recorded: the dealer app refuses to transmit any command while device geolocation is off
  (it geotags operations) — a client gate, not a protocol requirement.

### Live-CAN question — resolved

There is **no live raw-CAN-frame read** in any of the three apps. `CAN_MESSAGE` (`0xFD`) is defined in
every command enum but across all three full decompiles appears **only** in those enum definitions — no
sender, no receive handler — so it is firmware-internal/reserved and must never be presented as a usable
live push. The one unsolicited/live channel is `VEHICLE_EVENT` (`0x0D`); the installer's
`CanSettings.HandleVehicleEvents` renders its stream live, `Bus Active` / `Bus Sleep` (CAN-bus
wake/sleep) included, and our `QtResponseDecoder.decodeVehicleEvent` reproduces that dispatcher
byte-for-byte (ignition at `Data[1]`; door id `Data[2]` + state `Data[1]`; bump kind and valet button at
`Data[1]`, valet count a little-endian u16 at `Data[2..3]`; arm/disarm and bus state detail-free). CAN
state otherwise comes from request/response reads — `CHECK_CAN_ERRORS`, `CAN_READ_FLAG`, `CAN_FILENAME`,
`CAN_FILE_VERSION` — never a stream. In short, "reading the CAN bus live" in these apps *is* the
`VEHICLE_EVENT` feed, which the app already ships.

### Customer `QTAP` v2.15 runs an older, smaller command set

The customer app carries its own `QTAP.EnumQTCommand`, defined only `0x00`–`0x3F` plus
`CAN_Message=253 / NONE=254 / ACK_Error=255` and a `PIC2_Ready=67` appended out of order. It has **none**
of the *other* `0x40`–`0x4E` commands the newer dealer/firmware set carries (`READ_RESET_CAUSE` …
`SET_SECURE_KEY`) — only that `PIC2_Ready=67` (`0x43`) — and names `0x2E` `Repair_Mode`. The installer
app shares this same smaller shape. This bears on a QT bench session: a QT unit driven by the customer or
installer app exercises only the older opcode range; whether a given QT unit answers opcodes above `0x3F`
is a per-unit/firmware question, not an app-surface one.

### Firmware — not bundled; fetched server-side (maintainer request)

No firmware image ships in any APK (the only non-UI assets are PNGs, fonts, and a Kotlin debug-probe
stub). The dealer/installer fetch firmware at runtime: on a `READ_FIRMWARE_VERSION` reply the app calls
`Shared.GetFirmwareFile(version)`, which reads an XML `FirmwareFile` (`<Version>`, `<File>` = Base64
binary) from the backend firmware list (keyed by unit type and hardware version via
`AvailableFirmwareUpdates` / `Processor`), caches it offline, and flashes it over
`BOOTLOAD_ENTER/START/CHUNK/COMPLETE` (second MCU via `BOOTLOAD_ENTER_PIC2`). Extracting an actual image
therefore needs a backend fetch with dealer credentials — it is **not recoverable from the app package
alone**. The delivery format and flash path are recorded; the binary is server-side.

### CAN profiles — not bundled; fetched server-side, decryption scheme recovered (maintainer request)

CAN profiles are likewise not in the APKs. The app fetches them from the backend
(`/api/vehiclecansupport/dev/002/getallfiles` and the per-vehicle `.../filter` lookups; cached offline as
`offlineSavedCanFiles.*`), each as a Base64 string, then decrypts client-side. The scheme is fully
recovered from `FRMSWTBLEInstaller.Droid/CanDecrypter.cs` + `BluetoothLE.Example/AesFunction.cs`:

- Decoded bytes are `[16-byte IV][ciphertext]`; `CanDecrypter` splits the leading 16 bytes as the IV.
- `AesFunction.Decrypt` is **AES-CBC with ISO10126 padding under a static 16-byte key compiled into the
  installer app** (the `Key` constant in `AesFunction.cs`), with the prepended IV. (The code sets
  `KeySize = 256` but then assigns a 16-byte `Key`, so the effective cipher is AES-128.)

So a CAN profile obtained from the backend can be decrypted with the recovered scheme; the profile
*contents* still originate server-side. This is also a security finding — a static, app-embedded content
key is weak protection, consistent with this doc's earlier "credential-like constants shipped in managed
code" note. Per the standing rule against reproducing recovered secret values, the literal key bytes are
**not** committed here; they are a 16-element `byte[]` at the cited source location, recoverable by
anyone decompiling the installer APK. Separately, app/API string data uses `Crypto.Decrypt` — PBKDF2
(`Rfc2898DeriveBytes`, fixed salt `"Xamarin Encryptx.QTAP application"`) → Rijndael with a
caller-supplied password.

Net: a verification and provenance upgrade, not new function. The command space and decode surface remain
exhausted to the standard recorded above — now confirmed against the actual dealer and installer source —
and the firmware and CAN-profile delivery/crypto are documented, with the one static key deliberately left
uncommitted.

## Update 2026-12-24 — no-hardware frontier: independent completeness sweep + APK re-verification

A four-agent adversarial sweep — three independent survey lenses (protocol/decoder completeness,
cross-platform UX/parity, and extractable research artifacts) plus a completeness critic that
re-verified every "implementable now" candidate against on-disk source — was run to decide, with
evidence rather than memory, whether any app or research work remains that does not need a real unit.
Verdict: the **functional and research frontiers are exhausted**; the only genuinely new no-hardware
work was client-side UX polish, now shipped. No fabricated surface was proposed or accepted — every
candidate was held to the closing rule (confirmed caller + known payload).

**Protocol & decoder — exhausted (concur).** `QtResponseDecoder.decode` dispatches the same 14 commands
one-for-one with the confirmed QTAP parse sites, and `decodeVehicleEvent` is a superset reproducing the
installer `HandleVehicleEvents` dispatcher; no command with a recovered parser reaches the decoder's
`else -> null`. The five residual candidates are all correctly withheld: the pre-connect advertisement
**battery byte** (confirmed caller + known formula `byte5 × 60 / 1000`, reconstruction infra already in
`BleAdvertisementData.kt`) is **hardware-gated** on the exact `ScanRecord` offset vs Xamarin's Plugin.BLE
layout — a mis-map would show a wrong voltage; `REMOTE_TEST_RECEIVED` (60), `VEHICLE_EVENT` sources 14–17
(GSM/GPS/server-test/GPS-position — telematics, outside the BLE-only scope), and the `READ_SERIAL` ASCII
body have **no recovered parse layout**; and the `READ_MODE` hardware-revision nibble `(Data[1] >> 4) + 1`
is computed by `UnitTypeQT.Update` but **never displayed** by the original, so surfacing it would breach
the closing rule.

**Extractable artifacts — exhausted, and independently re-verified.** A fresh read-only `zipfile`
enumeration of all three APKs (customer, dealer, installer) — SHA-256 of each matched
`research/manifest.json` — swept every entry (top-level dirs, extension histogram, full `assets/` and
`res/raw/` listings, and a firmware/CAN/key/db/baud/profile name-pattern pass). It confirms the
`Firmware — not bundled` and `CAN profiles — not bundled` findings above **byte-for-byte**: no firmware
image, no CAN profile/baud/config blob, and no key/cert/db artifact file ships in any package. The only
substantive non-UI binary is each app's Xamarin `assemblies.blob`, already extracted and mined. The
bundled-vs-server question therefore stays settled: both are server-fetched (firmware needs dealer
credentials; CAN profiles decrypt client-side with the already-recovered scheme).

**UX/parity — four hardware-free items, now shipped (`a3eba3f`).** The only genuinely new no-hardware
work the sweep surfaced was client-side polish, implemented and pushed to `main`: the desktop dashboard
gained the phone's credits/support card and "Why this matters" explainer; both platforms now surface an
app version (desktop from a build-stamped `karr-version.properties`, one source of truth for the About
line and the outbound user agents); the desktop "Locate me" control now discloses that it estimates
location via a third-party service (`ipwho.is`), not GPS, before the click; and desktop scan-ordering plus
the user-disconnect journaling were de-duplicated onto the shared `orderedForConnection` helper and a new
`OperationJournal` / `journalDisconnect`. An independent Opus review verified the disconnect refactor
preserves the `DISCONNECT_BT` behavior across all three call sites.

**The hardware-gated next tier** (unchanged by this sweep, recorded for the live-unit session): the
advertisement battery byte (one real-unit advertisement capture settles the offset); the uncaptured
hardware groups in `dr1_field_compatibility.md` — RF remotes (incl. `REMOTE_TEST_RECEIVED` result fields),
GM-LAN, PIC2, bootloader, protocol/response, and `CHECK_CAN_ERRORS` / `LEARN_DOORS` / `DOOR_CHANGE` /
`BUS_STATE` behavior; and `VEHICLE_EVENT` on a telematics-capable unit (it is rejected `code 01` on the
DR1 CAN test unit, and sources 14–17 are name-only). Firmware images and CAN-profile blobs remain
**server-gated** (backend fetch with dealer credentials), not unlocked by bench hardware. Two small
verification residuals — the `REMOTE_TEST_RECEIVED` handler shape and whether the installer
`HandleVehicleEvents` expands sources 14–17 — could be closed in-session by re-extracting the APK managed
assemblies (a decompile step, not a hardware one); the most recent first-hand pass reported no decoder
gap for either.

Net: no new protocol surface. This is a completeness checkpoint plus an independent re-verification of the
firmware/CAN-profile determination. No-device progress is exhausted; the remaining frontier is hardware-
or dealer-credential-gated.

### Residuals closed first-hand (2026-12-24) — VEHICLE_EVENT 14–17 and REMOTE_TEST_RECEIVED

The two verification residuals the sweep flagged were closed this session by re-extracting the dealer and
installer managed assemblies first-hand (XABA AssemblyStore → XALZ/LZ4 inflate → ILSpy; both APKs' SHA-256
matched `manifest.json`). The installer assembly `FRMSWTBLEInstaller.dll` carries the full-fidelity
`EnumQTInputs` — the dealer app's copy stops at `Remote_Start = 10`, so it has no 14–17 at all.

**VEHICLE_EVENT sources 14–17.** Caller chain confirmed: the BLE characteristic-updated handler
`DataUpdate` → `UpdateDisplay(QT_Protocol)` dispatches `Vehicle_Event` through `HandleVehicleEvents` plus a
`switch ((EnumQTInputs)message.Data[0])`. Of the four:

- **17 `GPS_Position_Update` — a real, recovered decode (confirmed caller + known payload).** The installer
  parses two little-endian `uint32`s from the payload into a latitude/longitude:
  `lat = u32LE(Data[1..4]) / 1_000_000 − 90`, `lon = u32LE(Data[5..8]) / 1_000_000 − 180`, stored as
  `UnitModel.Current.Position`. (Endianness is the Android runtime's `BitConverter`, little-endian on ARM.)
  This is the one `VEHICLE_EVENT` source beyond the already-decoded set whose handler reads payload bytes.
- **14 `GSM_Test_Result`, 15 `GPS_Test_Result`, 16 `Server_Test_Result` — name-only.** All three sit in a
  single grouped fall-through `case` with an empty `break` in the real dispatcher, and reach only the enum
  `.ToString()` name in `HandleVehicleEvents`. No payload byte beyond `Data[0]` is read.

**REMOTE_TEST_RECEIVED (opcode 60 / 0x3C) — name-only (confirmed).** Only the installer handles it (in
`UpdateDisplay`, on `message.Command == Remote_Test_Received`): it sets a UI label to "Remote Pressed",
flips and persists a validation flag, and logs "Remote Test". It never touches `message.Data` — there is no
field-bearing parse. The dealer app defines the enum value but has no dispatcher branch for it.

Net for the app: `GPS_Position_Update` (source 17) is the only newly-confirmed decodable field, and it is a
vehicle GPS position. Decoding it is provenance-clean (confirmed caller + exact layout recovered), but
**surfacing a unit-reported position falls under the standing "where-I-parked" privacy decision**, so it is
recorded here and left for the maintainer to green-light rather than surfaced unilaterally. Sources 14–16
and `REMOTE_TEST_RECEIVED` carry nothing to decode. This closes the two residuals with first-hand evidence;
no new autonomously-shippable decode results, and the no-device frontier stands exhausted.

## Update 2026-12-24 — "reading the CANbus live" is firmware-side, not app-recoverable

Closing the standing question of whether the apps read live CAN traffic, with a first-hand decompile of the
dealer (`FRMBLEDealerApp`/`WebhouseStandard`) and installer (`FRMSWTBLEInstaller`/`WebhouseStandard`)
assemblies:

- `CAN_MESSAGE` (`0xFD`/253) and `BUS_STATE` (`0x34`/52) are **enum definitions with no handler**: each
  appears exactly once in these assemblies — the `enum` member itself (`CanMessage`/`CAN_Message = 253`,
  `Bus_State = 52`) — with no caller, switch case or payload decode anywhere in them. By the closing rule
  ("a definition is not a caller") both stay withheld; there is no recovered live-CAN decode to surface.
- Every CAN-related type in the installer is **CAN-profile management**, not live traffic: `CanFile` /
  `GetCanFileBytes`, `VehicleCANInformation`, `GetCanFilter` / `GetCanFile` / `ResponseVehicleCANFile`,
  `CanSettings`. These select and download the vehicle-specific CAN **profile** (the config flashed to the
  unit) — already documented as server-fetched and AES-decrypted client-side. No monitor / stream / sniff
  path appears in the assembly.
- So "reading the CANbus live" is a **unit-firmware** function (the firmware drives the physical bus using
  the flashed profile); it is server-gated and bundled in no APK. The app side is limited to the CAN
  **status** reads already exposed (`CHECK_CAN_ERRORS` four fault-flag bytes, `CAN_READ_FLAG`,
  `CAN_FILENAME` / `CAN_FILE_VERSION`) and CAN-**file** flashing (out of scope).

This closes the live-CAN research thread with first-hand evidence: nothing app-recoverable remains,
consistent with the firmware and CAN profiles being server-side.

## Update 2026-12-24 — read-surface re-sweep: exhausted; two confirmed, zero new

A fresh adversarial sweep (two independent hunters, over `FRMBLEDealerApp` 3.131 and `FRMSWTBLEInstaller`
1.39 respectively, plus a separate verifier applying the closing rule) looked specifically for **READ /
status / diagnostic / capability** operations the apps send that our catalog does **not** already surface —
the read-side analogue of the send-surface audit above. Scope excluded the state-changing writes, the
key/VIN/door provisioning family, firmware/CAN-file flashing and anything returning owner PII.

Only two operations survived the hunt with a confirmed caller **and** a recovered response decode:

- **`Read_Violations` (31)** — caller `btnViewTriggers_Click` (plus a second `readViolations()` site) in the
  installer; response is a `uint` reference timestamp followed by twelve 5-byte records (a `uint` per-event
  stamp + a one-byte trigger-source code) parsed into `Timestamp` / `Name` / `TriggerSource`.
- **`Read_Remotes` (57)** — caller `btnViewRemotes_Click` in the installer; response is eight 5-byte
  `RemoteModel` records (little-endian serial + a flags byte: bit0 active, bit1 battery-low), only the
  active ones kept.

Both are **already exposed and decoded** by the app — `READ_VIOLATIONS` → `decodeViolations` ("Violation
history") and `READ_REMOTES` → `decodeRemotes` ("Learned remotes"), each a guided read action with test
coverage, and both layouts were already recorded first-hand above. So the sweep added **no new
surface-able read**: the read surface is exhausted, matching the send surface and the extractable-artifact
audit. The verifier rejected both candidates as "gaps" precisely because the app already mirrors them.

**Incidental hygiene finding (fixed in the app, commit `fb76ef6`).** Tracing `Read_Remotes` through our own
code showed that the app's exportable **debug trace** (the decoded-response "PROTO" channel) logged each
response's human-readable lines verbatim — which for `READ_VIN`, `READ_STATE` and `READ_REMOTES` carry the
VIN, the GPS "Position:" coordinates and the per-fob serials: the same class of leak the earlier
MAP-channel GPS cleanup addressed. The decoder now carries a trace-safe `traceLines` form that masks those
three identifiers (fail-closed, exact-value match) while the UI keeps the full lines; one MAP-channel GPS
log the earlier pass missed was also closed. Raw-hex channels stay intact by design. Not a protocol
finding — a data-handling fix in our app — but recorded here because it came out of this sweep.

## Update 2026-12-24 — PII-at-rest audit: identifiers are encrypted at rest; the plaintext export is an owner choice

Following the trace-channel hygiene fix above (`fb76ef6`), a full audit traced where the three decoded
identifiers — the VIN (`READ_VIN`), the vehicle GPS "Position:" line (`READ_STATE`) and the per-fob serials
(`READ_REMOTES`) — actually come to rest in our app: on disk, in any export, and over the network. The
question was whether a device backup could carry a user's identifiers off the phone.

**At rest: sound — every sensitive store is Android-Keystore-encrypted.**

- `LocalMapHistoryStore` (map observations: device MAC + phone GPS + the vehicle's reported GPS) — encrypted
  SQLite, every sensitive column `encrypted_*` via a Keystore-backed cipher.
- `LocalDeviceReadStore` (the decoded READ snapshots, whose lines carry VIN/GPS/serial) — encrypted SQLite,
  same cipher; the device address is encrypted with a randomized IV and matched in memory, not in SQL.
- `LocalVehicleIdentityStore` (the VIN→make/model decode cache) — encrypted.
- The operation journal persists only outgoing command payloads (opcode-level control bytes; reads are
  payload-free), never a decoded identifier.
- A device backup therefore carries only ciphertext, and the Keystore key is not itself backed up. There is
  no at-rest identifier leak to close.

**Two surfaces are plaintext / outbound by design — owner-controlled, disclosed choices, not defects:**

1. **The WiGLE map-history export.** Export is user-initiated (a file the owner explicitly writes through the
   system file picker). The WiGLE wardriving format inherently carries the device MAC and GPS, and the app
   additionally embeds the decoded READ snapshot (which can include VIN/GPS/serial) in a trailing
   `KarrReadData` column. Because this is the owner deliberately exporting their own captured data, the
   decision (2026-12-24) is to **leave the export as-is** rather than redact it. (A redaction that masked only
   the identifier lines in that export cell — paired with a freshest-wins import guard so a re-import could
   not degrade the fuller encrypted local copy — was prototyped and then set aside under that decision;
   nothing was committed.)
2. **The NHTSA vPIC VIN decode.** On a `READ_VIN` the app forwards the VIN to the public NHTSA vPIC API to
   decode make / model / year. This is disclosed in-app ("sends the VIN to the public NHTSA vPIC service") and
   in the manifest; it is the owner's own VIN going to a public government decoder. Whether that send stays
   automatic or is gated behind an explicit tap remains the maintainer's call.

Not a protocol finding — a data-handling posture note — but recorded here as the close of the
identifier-hygiene thread the trace fix (`fb76ef6`) opened.

## Update 2026-12-25 — M5Stick reaches guided-catalog parity; live armed/mode now actively polled

Two threads since the 2026-12-24 entries: the phone / desktop / Android-Auto clients took a few
UX-parity fixes, and the M5StickC-Plus firmware caught up to the recovered guided operation catalog.

**Live armed/mode is now actively re-read, not only observed passively (supersedes the
2026-12-24 "live status" note).** The earlier design refreshed the armed flag and device mode only
passively — from unsolicited heartbeats and a re-read fired after each command — so a connected unit
that changed state with no traffic could show a stale security indicator until the next command. All
three live clients now add `READ_MODE` to the live-status poll (shared `refreshUnitMode` /
`refreshLiveStatus`), so armed and mode track within the poll interval. The merge is state-only on the
`READ_STATE` leg, so a poll can never itself flip the armed indicator — that stays on the authenticated
`READ_MODE` path. No new protocol surface; a fidelity fix in how two already-recovered reads are consumed.

**App UX-parity fixes (no new protocol surface).** Android-Auto scan/connect failures are now surfaced
and the scan-list row budget no longer overflows; the desktop operations screen shows the same
connection-status banner the phone already had; and the phone shows a one-time Bluetooth-permission
rationale before the first scan.

**M5StickC-Plus firmware now exposes the full guided catalog, in category sub-menus.** The device UI
previously surfaced 19 operations in one flat list. It now presents the complete recovered guided set —
49 operations across 10 categories (Status, Settings, Violations, Lock & doors, Mode, Remotes, Output
tests, Door learn, CAN & diag, Maintenance) — via two-level category → operation navigation on the three
buttons. This brings the firmware to the same guided-operation coverage as the phone / desktop /
Android-Auto clients, with these deliberate exceptions: write editors stay out (multi-field editing is
impractical on three buttons; the matching reads are included); the two value operations (snow-mode
duration, read-specific-setting selector) ship with the recovered default value, on-device pickers a
follow-up; and the out-of-scope / dangerous opcodes remain absent from the firmware's command enum and
menu table, exactly as in the apps' guided catalog (the WRITE_*, BOOTLOAD_*, DOOR_CHANGE, GMLAN,
SECURE_ARM/DISARM, ELITE_MODE and SET_SECURE_KEY family).

Every menu row's command+payload was traced to `RecoveredWorkflowCatalog.kt` and every added opcode to
`QtCommand.kt` (20 opcodes ported; a pre-existing `qtCommandFromCode` gap for `READ_VIOLATIONS` fixed in
passing). The menu table was extracted into a framework-free, unit-tested model (`command_menu.*`, 12
native tests). On-device safety: the immobilizer-output test (VEHICLE_CONTROL output 2) is the one
operation the apps gate behind a mandatory ignition-off preflight a three-button device can't reproduce,
so it keeps a single on-device confirm; and the unattended auto-sweep excludes the immobilizer and alarm
tests, the mode switches, door-learn, snow-mode and read-specific-setting. Verified: `pio test -e native`
110/110 across six suites, `pio run -e m5stick-c-plus` clean (flash 67.3%), an adversarial three-lens
review (provenance, UI-safety, menu model) with no findings, and a flash to the test device confirmed to
upload and boot.

**Open follow-up (maintainer's call).** The device auto-sweep has no pre-arm confirmation (a deliberate
earlier simplification). The newly-reachable destructive operations that are sweep-eligible —
factory-reset, clear-remotes, clear-violations — would therefore fire on every unit in range once a sweep
is armed. Tightening the device's sweep set to the app's `autoConnectOperations` exclusions, or adding a
single pre-arm confirm, was resolved the same day in `09ddb6c`: a mutating pick now routes through a
one-time pre-arm confirmation (a new `SweepArmConfirm` screen stating the blast radius) before the sweep
arms, while reads still arm immediately. The gate is the unit-tested `sweepArmNeedsConfirm` predicate, and
`startAutoSweep()`'s two callers are both gated, so no mutating op can arm unconfirmed.

## Update 2026-12-25 (cont.) — M5Stick decodes four more reads; READ_MODE armed mask corrected; firmware Serial logs made PII-safe

Three firmware threads after the guided-catalog parity above, each provenance- or safety-driven.

**Four more reads now decode on-device instead of showing raw hex.** The M5's Response screen previously
decoded seven reads (mode, state, battery, firmware, violations, violation-inhibit, settings) and showed
everything else as hex. It now also decodes the four newly-surfaced reads whose app decoders are confirmed
and test-backed: `CAN_READ_FLAG` (set/clear, from the recovered `startPage.ValueZero` handler),
`CHECK_CAN_ERRORS` (the four controller-status bytes the two recovered handlers both build the same string
from), `READ_REMOTES` (the recovered `RemoteModel(byte[], index)` 5-byte records — little-endian u32 serial
plus a flags byte, active records only), and `READ_SPECIFIC_SETTING` (the recovered selector→label table
plus the DR1 value decode). Each firmware decoder mirrors its `QtResponseDecoder.kt` counterpart
byte-for-byte; the reads with **no** confirmed decoder (CAN filename/version, reset cause, IO protection,
tilt sensitivity) deliberately stay hex — no byte meaning is invented. An adversarial port-fidelity review
found zero divergences, and the native suite gained the decoder-coverage tests it was missing
(`test_response_decode` 39→50).

**READ_MODE armed bit corrected (0x08 → 0x88).** The firmware's `kModeArmedMask` read the armed state from
bit 3 only. QTAP's recovered `StartPage` decodes it as `Armed = ((Data[0] & 8) >> 3) | ((Data[0] & 0x80) >> 7)`
— bit 3 **or** bit 7 — which the shared decoder encodes as `MODE_ARMED_MASK = 0x88`. A unit that reported
armed only on the high bit therefore decoded as "Disarmed" on the M5: a false-safe for a security tool. The
firmware now uses 0x88 (a superset of 0x08, so no regression), with a bit-7-only parity test guarding it. An
exhaustive grep confirmed `decodeModeResponse` is the firmware's only armed-from-mode derivation — the
`READ_STATE` secondary-byte armed flag uses its own 0x04 mask, matching the app's `decodeState`, and is
unaffected.

**Firmware Serial channel made PII-safe (extends the `fb76ef6` trace-hygiene thread to the device).** Two
temporary "remove before release" diagnostics in `handleSendCommand` dumped raw payload bytes to Serial —
the read-response one would have emitted the VIN (`READ_VIN`), GPS (`READ_STATE`) and, once remotes decode,
per-fob serials; both now print only payload length and kind, never the bytes. Separately, the
scan/connect/sweep code logged candidate labels and result strings containing the unit's BLE **MAC** (PII
under the standing no-PII-in-logs rule) to Serial; those six sites now route through a framework-free,
unit-tested `redactMacForLog()` that masks the MAC to its final octet (`**:**:**:**:**:xx`) in the log while
the on-screen label stays full.

Verified by a four-agent adversarial workflow (port fidelity, PII sweep, test adequacy, armed-mask
provenance), `pio test -e native` 142/142 across seven suites, and `pio run -e m5stick-c-plus` clean
(flash 67.9%). Committed `974286c` (decoders + armed mask + DIAG redaction) and `d2b93ef` (MAC redaction),
pushed to main. The flash to the test device is pending its next reconnect — it was unplugged at commit
time, carrying the earlier `09ddb6c` build and the provisioned keys.

## Update 2026-12-25 (cont.) — M5Stick on-device value pickers (read-specific-setting selector, snow-mode hours)

The firmware's guided catalog carried two "value operations" that need a user-chosen payload byte but had
been shipping the recovered default: `READ_SPECIFIC_SETTING` ("Setting #", which selector to read) and
`SNOW_MODE` ("Snow mode", how many hours). They now open a new on-device **ValuePick** screen so the user
chooses the value on the three buttons before it is sent, closing the last gap between the firmware's
guided catalog and the phone/desktop clients (which have always let the user pick these). The former fixed
payloads become the picker's opening position (selector `0x00`, 1 hour), so nothing regresses.

- **Read-specific-setting** cycles the 22 confirmed selectors `0x00..0x15` with their labels (the same
  `qtSpecificSettingOptions` table the response decoder uses); B steps to the next, A sends the read, which
  lands on the existing Response screen (decoded per the DR1 value table where the unit is a DR1 CAN model).
- **Snow mode** cycles `1..255` hours (SnowMode.kt `MIN_HOURS`/`MAX_HOURS`); B steps +1 and a B hold steps
  +10, both wrapping the 1..255 ring; A sends the mutating set. PWR or a long-A press cancels back to the
  operation list without sending or disconnecting, and a mid-pick unit drop is handled exactly as on the
  Confirm screen.

**No new protocol surface.** Both opcodes and their payload semantics were already recovered and shipped
(with the default byte); the picker only lets the user choose among values that are already valid per the
cited provenance — it adds no opcode, selector, or byte meaning. The 22-selector table was lifted into a
framework-free `specific_setting_options.*` shared by the response decoder (which labels an answer) and the
picker (which chooses what to ask for), so the two can't drift; the picker model `value_picker.*` is
framework-free and unit-tested the same way `command_menu.*` is.

Verified: `pio test -e native` 153/153 across eight suites (11 new `test_value_picker` cases), and
`pio run -e m5stick-c-plus` clean (flash 68.0%). A four-lens adversarial review
(provenance / correctness / integration-safety / tests) returned **clean on provenance and correctness**
— including an explicit check that raising `BtnB`'s hold threshold to 700 ms globally (needed for the
hold-B coarse step) does not regress any other screen's button handling. Its two surviving findings were
folded in before commit: the `drawValuePick` value-label loop is now capped at six rows so a future
long/renamed selector label can't overprint the button hints (the sibling confirm screens already bound
their text), and a test pins `valuePickerForCommand`'s documented "leaves `out` untouched on a no-picker
command" contract. Committed `865b1ed`, pushed to main; flash to the test device pending its next
reconnect (still unplugged, on the `09ddb6c` build plus the provisioned keys).

## Update 2026-12-25 (cont.) — M5Stick surfaces unsolicited unit events (closes the last app-parity decode gap)

With the requested-read decoders at full parity (the twelve `QtResponseDecoder` read handlers are all ported),
the only decode paths the app had that the firmware lacked were the three **unsolicited pushes** the unit sends
spontaneously and the apps show in their "unit events" feed: `VEHICLE_EVENT` (13), `REMOTE_LEARNT` (54) and
`REMOTE_TEST_RECEIVED` (60). The M5 received these on its notify characteristic and silently discarded them. It
now decodes each and, while connected and idle on the command menu, shows it briefly on the transient overlay —
so, for example, the `REMOTE_LEARNT` confirmation is visible on the device during a remote-learn session instead
of being lost.

- The three opcodes were added to the firmware's `QtCommand` enum and `qtCommandFromCode()` recognition list.
  They are **receive-only** — no new menu rows, nothing the user can send. `sendCommand()`'s response matching
  is unchanged: a push arriving mid-command still falls through to its "skip and keep waiting" branch exactly as
  it did while the code was unrecognized, and the auth handshake still ignores them (both verified in review).
- A new non-blocking `BleClient::pollUnsolicited()` takes at most one queued notification and returns it only
  when it is one of the three pushes (deleting the dequeued payload, same ownership discipline as
  `sendCommand()`). `Ui::update()` calls it only on the command menu and only when no overlay is up, so an event
  can't overwrite a Sent/Failed acknowledgment or interrupt a confirm / value-pick / send flow. Both run on the
  same loop task, so the "between commands" contract holds and a push can never be stolen from a command that
  needs it.
- The decoders are byte-for-byte ports of `QtResponseDecoder`'s `decodeVehicleEvent` / `decodeRemoteLearnt` /
  `decodeRemoteTestReceived`. `REMOTE_LEARNT`'s fob bytes are hex-dumped and labelled "(undecoded)" exactly as
  the app does — no invented fob-id structure. Serial logs only the event code and payload length, never the
  bytes (the fob serial is treated as the same class of identifier the MAC/PII redaction already covers). The
  M5 keeps **no event history** (recorded in `ui.h`), unlike the phone/desktop apps — a transient overlay is the
  deliberate choice on a three-button device.

Verified: `pio test -e native` 163/163 across eight suites (new decoder cases cover each event source, the
missing-byte "unknown"/"Door" fallbacks, the empty "Unable to decode" edge, the valet count both present and
absent and independent of the press state, and the undecoded hex dump incl. "(no payload)"), and
`pio run -e m5stick-c-plus` clean (flash 68.3%). A four-lens adversarial review
(provenance / correctness-safety / integration-hygiene / tests) returned **clean on the first three**; its one
finding was a test-hardening nit (pin that the valet count is appended independently of the press state), folded
in before commit. Committed `b57643f`, pushed to main; flash pending the test device's next reconnect.

With this, the firmware's decode surface matches the app's `QtResponseDecoder` dispatch in full — every read the
app decodes and all three pushes it surfaces are now handled on the device. The reads that still render as hex
(CAN filename/version, reset cause, IO protection, tilt) remain so by design: the app has no decoder for them
either, so interpreting their bytes would be fabrication.

## Update 2026-12-25 (cont.) — M5Stick marquee-scrolls the highlighted menu row (cut-off labels)

User-reported usability issue: labels wider than their on-screen column were truncated on every row, so a
category/operation name (~7 glyphs in the command menu) or a scanned-unit name (~8 glyphs in the scan list)
could not be read in full on the device. The firmware now marquee-scrolls the **highlighted** row's label when
it overflows; every other row, and every label that already fits, is unchanged (plain truncation, byte-for-byte
as before).

- The scroll math is a new pure, framework-free, host-tested function `karr::marqueeSlice()` (src/marquee.h/.cpp):
  it holds the label at the start for 900 ms, then advances one glyph every step, wrapping around a 3-space gap so
  it loops continuously. It returns **at most `maxChars` glyphs**, so it can never overrun the label column into
  the warning triangle (`drawTextAt` does not clip). Guards cover `maxChars==0`, a label that fits (returned
  unchanged), `stepMs==0` and `gap==0` without dividing by zero or reading out of bounds.
- `ui.cpp` owns the animation clock in a thin `rowLabel()` helper — it scrolls only the selected overflowing row
  and otherwise falls back to the previous `fitText()` path — wired into both list renderers (`drawMenuRow`,
  `drawScanRow`). The step (400 ms) is a 2× multiple of the 200 ms render tick, so each glyph dwells evenly and a
  late frame cannot skip a step. `Ui::update()` clears the remembered label on any screen change, so returning to
  a menu restarts the highlighted row's scroll from the beginning rather than resuming mid-word.
- Animation is free: the device already re-renders every 200 ms on all non-logo screens, so the marquee adds no
  extra wake-ups or battery cost — it only changes what those existing frames draw. Nothing in the
  BLE / auth / protocol / sendCommand path is touched.

Verified: `pio test -e native` 174/174 across nine suites (11 marquee cases: fit / exact-width / hold /
sub-step-dwell / one-step / wrap-with-gap / full-loop and the three guard cases), and
`pio run -e m5stick-c-plus` clean (flash 68.4%). A four-lens adversarial Opus review (pure-function correctness,
ui integration, the screen-change reset, regression/overrun safety) returned **no blocker/high/medium findings —
"ship it"**; its one test nit (the sub-step-dwell vector) was folded in before commit. Committed `a39efe6`, pushed
to main; flash pending the test device's next reconnect.

## Update 2026-12-25 (cont.) — M5Stick verifies a mode change with a follow-up READ_MODE (stale-mode correctness)

A verified multi-surface gap sweep (3 Sonnet finders → Opus adjudication) run after the decode surface reached
parity found that the protocol/decode surface is exhausted but **non-protocol** work remains; its highest-value
item was a real correctness bug on the M5. The firmware set its menu-header mode (`g_readyMode`) exactly once, at
auth, and never updated it, and a mutating command — CHANGE_MODE included — showed a bare "Sent" with no
verification. So a silently-rejected or no-op mode change still read as success, and even an explicit Status > Mode
read left the header stale. The apps (`DeviceOperationExecutor` / `BleModeChangeExchange.changeAndConfirm`) instead
read the mode back after a CHANGE_MODE and report the change confirmed only on a match.

The firmware now ports that behavior:

- After a CHANGE_MODE ack, `verifyModeChange()` issues a follow-up READ_MODE, compares the observed mode to the
  requested one, and shows **"Now &lt;MODE&gt;"** on a match (green) or **"Got &lt;X&gt; not &lt;Y&gt;"** on a mismatch (the
  change is reported not-confirmed). A missing mode byte or a READ_MODE that doesn't return is likewise reported
  not-confirmed, and — exactly like the apps — the CHANGE_MODE is **never repeated**. A link drop during the
  read-back routes to the same `handleUnpromptedDisconnect()` path a mid-command drop on the primary send already
  uses. Either way `g_readyMode` is refreshed to the unit's real mode, and an explicit Status > Mode read now
  refreshes the header too (both were previously stale-until-reconnect).
- `classifyModeChange()` (new framework-free `mode_change.{h,cpp}`) is the pure, host-tested 4-way outcome
  classifier (Confirmed / Mismatch / NoModeByte / Unverified); 5 Unity cases.
- `sendCommand()` gained an `acceptGenericAck` flag (default true, so every existing caller is byte-identical).
  The read-back passes **false**, so a bare ACK_OK is skipped and the loop waits for the real READ_MODE data frame
  — a 1:1 port of `changeAndConfirm`'s `acceptedCodes = {command, AckError}`. Without it, a unit that acks before
  (or instead of) its data frame would make a genuinely successful change look like a no-mode-byte failure with a
  stale header — the exact symptom this fix targets.

The mode is the low 3 bits of READ_MODE `payload[0]` (`modeFromStatusByte` masks the armed bits, same as
`decodeModeResponse`); each CHANGE_MODE row's payload byte is the target mode code. Nothing in the auth/handshake
path is touched. Verified: `pio test -e native` 179/179, `pio run -e m5stick-c-plus` clean (flash 68.5%). A
six-lens adversarial Opus review (provenance, the second blocking send's lock/re-entrancy/queue safety, the
disconnect routing, the header-semantics change, regression, tests) refuted every speculative concern against the
code and found exactly one real fail-safe fidelity gap — the generic-ack acceptance above — which was folded in
before commit. Committed `b83bc3b`, pushed to main; flash pending the test device's next reconnect.

## Update 2026-12-25 (cont.) — M5Stick expires stale scan/sweep candidates (10s freshness)

Same verified gap sweep, next item (MEDIUM). The M5's scan-candidate map (`g_candidates` in ble_client.cpp)
was never pruned for staleness. A unit that left range stayed in the scan list with a frozen RSSI, and the
auto-sweep kept it as an eligible target, spending a full connect-timeout retrying a departed unit every
cooldown for the rest of the sweep. The apps already prune via a shared `DiscoveryFreshness` window
(MAX_AGE_MILLIS = 10_000) + `pruneStaleDevices`.

Ported to the firmware:

- Each `BleCandidate` carries a `lastSeenMs` timestamp, stamped `= millis()` on every advertisement sighting
  (both the new-candidate and repeat-sighting branches of `ScanCallbacks::onResult()`, under
  g_candidatesMutex), mirroring the app overwriting its device record's last-seen on each scan result.
- `BleClient::candidates()` drops entries older than `kCandidateMaxAgeMs` (10_000 ms) before returning the
  list. candidates() is the single access point for the map, so one prune covers **both** the scan list
  (drawScanList's snapshot) and the auto-sweep (runSweepTick), and keeps the map bounded. A selected unit that
  leaves range is dropped within ~10 s and the scan-list selection falls back to row 0 (bounds-safe).
- `isCandidateStale()` (new framework-free candidate_freshness.{h,cpp}) is the pure, host-tested predicate:
  `(now - lastSeen) >= maxAge`, unsigned and wraparound-safe. The `>=` boundary is an exact match for
  `DiscoveryFreshness`, whose own unit test asserts a device is expired at exactly `lastSeen + MAX_AGE_MILLIS`.
  6 Unity cases (fresh, zero-elapsed, boundary-exact-is-stale, just-over, and both millis()-wrap directions).

Concurrency: the prune reads `now = millis()` **inside** g_candidatesMutex. onResult() stamps under the same
mutex, so reading `now` inside the critical section guarantees `now` >= every stored stamp (off-wrap) and
avoids the unsigned underflow that reading `now` before the lock would allow — a sighting firing in the gap
could stamp `lastSeenMs > now` and wrongly prune a just-seen unit. This race was caught and fixed before the
review. Verified: `pio test -e native` 185/185, `pio run -e m5stick-c-plus` clean (flash 68.5%). An adversarial
Opus review (provenance, the mutex/now-inside-lock ordering, the erase-while-iterating prune, return-by-value
aliasing, the sweep interaction, the selection-index regression) found no correctness or memory-safety defect
and one real provenance off-by-one — the firmware's original strict `>` vs the app's `>=` — which was corrected
(the operator, the comments, and the boundary test that had asserted the wrong side) before commit. Committed
`e3f25e1`, pushed to main; flash pending the test device's next reconnect.

## Update 2026-12-25 (cont.) — M5Stick in-flight feedback during a blocking send

Same verified gap sweep, next item (LOW). handleSendCommand() calls the blocking sendCommand() (up to
kCommandTimeoutMs, and twice back-to-back for a CHANGE_MODE via verifyModeChange's read-back) with no update()
tick in between, so the display sat frozen for the whole send. Worse, a BtnPWR click made during the block is
latched by the AXP192 PMIC independently of M5.update()'s polling cadence, so it fired an unintended "back" on
the next tick — and update()'s PWR handling is not gated by the post-send ack overlay, so even showing the
"Sent"/"Failed" ack would not absorb it. The apps/Auto show in-flight feedback; PLAN.md section 9 planned a
Sending→Response state that was never built.

- `drawWorking(header, action, detail)` draws a transient "Sending &lt;label>" / "Verifying change" screen
  **synchronously** (canvas + pushSprite) right before each blocking send — the same contract drawStatus() already
  uses for the blocking connect (no update() tick runs during a blocking BLE call, so the screen must push
  itself). The next render overwrites it (forceRenderNow is already set at every send site), so it is purely
  transient with no stuck frame.
- `drainLatchedButtonsAfterBlockingSend()` = one M5.update() after each blocking send, to read-and-clear the
  AXP192's latched PWR short-click so it cannot fire on the next tick. A BtnA/BtnB press fully within the block
  needs no drain (plain GPIO, no PMIC latch — M5.update() never ran during the block to see it, so it is
  harmlessly lost); a still-held press is left alone and registers normally on release. The auto-sweep's own
  blocking send is deliberately **not** drained — there a mid-send PWR click is the intended "stop the sweep"
  gesture (attemptSweepCandidate).

Additive only (42 insertions, 0 deletions in ui.cpp); nothing in auth/handshake/sendCommand/transport/protocol
touched. Verified: `pio test -e native` 185/185 (ui.cpp is hardware-only, outside the native build set),
`pio run -e m5stick-c-plus` clean (flash 68.5%). An adversarial Opus review traced the vendored M5Unified 0.3.0
source line-by-line to confirm the drain's mechanism: M5.update() derives BtnPWR from the AXP192 PEK (throttled at
4 ms), and the PEK read at IRQ reg 0x46 write-1-clears the latch — so one M5.update() provably consumes a completed
PWR click (any human click spans ≫ 4 ms) and the next tick's poll returns 0, no misfire. The review found no
correctness or regression defect; its one cosmetic nit (the read-back screen's header) was folded in before
commit. The empirical no-misfire behavior still wants an on-device check at the next COM8 reflash (the device is
unplugged this session), but the mechanism is source-verified, so it ships build-verified. Committed `8387b0c`,
pushed to main.

## Update 2026-12-25 (cont.) — Android map persists sightings after a mid-session location grant (field-reported pin loss)

Field report: the user scanned their own and a neighbour's unit, kept scanning while walking out of range, and the
pins vanished from the phone map. Root-caused to the map's persistence path, **not** to scan-list staleness (the
live list's 10s `DiscoveryFreshness` prune never reaches the map layer). Map history has two independent location
consumers: the Map screen's own tracker, which draws the live pins, and an app-level recorder in `KarrKeyApp` that
writes every sighting to the encrypted map-history store during ANY scan on ANY tab. The recorder's tracker was
started by a one-shot `DisposableEffect(context)` that checked `hasForegroundLocationPermission()` exactly once at
first composition, keyed on the stable Activity context. So a location permission granted AFTER launch — via the
Map's "Enable location" button, or an "Only this time" grant Android drops between sessions — never started the
recorder's tracker. With `recorderLocation` null, every sighting was discarded at `recorderLocation ?:
return@collect` and nothing was persisted, while the Map screen's own tracker still drew live pins. Those unsaved
pins then disappeared on the next Map rebuild (tab switch, rotation, process death) — exactly the reported symptom.
The Android Auto map (loads stored history once) and the desktop map (shows only stored/imported history) do not
have this fault.

- **Persistence fix (`76fb478`):** the recorder re-checks `hasForegroundLocationPermission()` on each `ON_RESUME`
  (every real grant path — the system permission dialog and a trip to Settings both resume the activity) via a
  `LifecycleEventObserver`, and keys the tracker's `DisposableEffect` on the result, so a grant at any time starts
  recording and a revoke stops it. No behaviour change when permission is already held at launch.
- **Live-tracker follow-up (`1203ba7`):** the Map screen's own tracker (blue dot + live pins) had the identical
  one-shot pattern — `locationGranted` was set only at first composition and in the in-app button callback, so a
  Settings grant did not light it up until a rebuild. The same `ON_RESUME` re-check was applied for parity; its
  `DisposableEffect(locationGranted)` already gated start/stop, so no other change.

An adversarial Opus review of the persistence fix returned SAFE TO COMMIT: the `ON_RESUME` re-check fires on every
realistic grant path (the permission dialog and Settings both resume the activity; only developer `adb pm grant`
avoids a resume); `mutableStateOf`'s structural-equality write-coalescing plus the effect's key-change gating mean
no stop/start thrash while permission stays granted; `start()`/`stop()` pair correctly across flips and
`removeUpdates` on a never-started tracker is a documented no-op; the already-granted-at-launch path is unchanged;
all `recorderLocation`/`locationGranted` reads and writes are main-thread, so the recorder coroutine sees no race.
It rated the secondary "reload race" (a live sighting arriving during the Map's slow decrypt-on-open load being
clobbered by `history = loaded` / `estimates = emptyList()`) a transient, self-healing display gap — the data is
already on disk and reappears on the next sighting or rebuild — so a low-priority, pre-existing, separate issue,
not bundled here. Verified: `:android:app:testDebugUnitTest` + `:android:app:assembleDebug` BUILD SUCCESSFUL on
both commits. Both pushed to main.

## Update 2026-12-25 (cont.) — Android Auto toasts a learned remote (REMOTE_LEARNT parity with phone/desktop)

The verified non-protocol queue's remaining shippable Auto item (gap 5 from the 2026-12-25 hunt; gap 4, long-read
truncation, stays DHU-gated — it cannot be confirmed without a head unit here). The phone and desktop already
collect the unit's unsolicited event stream (`vehicleEvents`) into a scrolling log; the Android Auto car session
subscribed to none of it, so a remote learned while connected over Android Auto was silent. Added a
REMOTE_LEARNT-only surface:

- Shared `remoteLearntEvents(notifications)` + `parseRemoteLearnt(frame)` in `VehicleEventObserver.kt` — emit only
  the REMOTE_LEARNT (54) push, rejecting the VEHICLE_EVENT (13) and REMOTE_TEST_RECEIVED (60) pushes that
  `vehicleEvents` surfaces, plus the REMOTE_LEARN (53) request and REMOTE_LEARN_TIMEOUT (55) response. A dedicated
  filter (not the full feed) so the car shows only a deliberate, rare pairing event, not a driving-distraction
  stream. `parseRemoteLearnt` and `parseVehicleEvent` now share one `parsePushFrame` body so the two can't drift.
- `KarrCarSession` collects `remoteLearntEvents(bleController.notifications)` under `repeatOnLifecycle(STARTED)` and
  shows a fixed "A remote was learned" `CarToast` per event. Receive-only: the broadcast notifications SharedFlow is
  observed alongside the command exchange, which never consumes these frames, so sends and auth are provably
  unchanged. The fixed string avoids surfacing the push's undecoded raw payload (a possible fob identifier). STARTED
  gating means it never toasts over another car app; the flow's replay is 0, so a STARTED restart never re-shows a
  past learn.

An adversarial Opus review returned SAFE TO COMMIT across filter correctness, protocol-code fidelity (no
53/54/55/60 off-by-one), SharedFlow back-pressure (not a real risk — the collector's per-frame cost equals the
command exchange's and both drain on Main, matching the already-shipped phone/desktop collectors), lifecycle (no
leak, no duplicate toast), spurious-fire paths (none — only a valid checksummed command-54 frame decodes), and PII
(the raw payload is computed then discarded, never toasted). Its one actionable nit — the two parse bodies were
duplicated — was folded in as `parsePushFrame`; the rest (debounce, ignored record, empty-payload test) it judged
acceptable. Verified: `:shared:transport:test` + `:android:auto:testDebugUnitTest` + `:android:auto:assembleDebug`
BUILD SUCCESSFUL (new filter tests green, car module recompiles). Committed `eb4e840`, pushed to main. With this,
**every shippable item on the 2026-12-25 non-protocol M5/Auto queue is done; only the DHU-gated Auto long-read
truncation remains unverifiable without a head unit here.**

## Update 2026-12-25 (cont.) — Live-state command gating: arm commands disabled while the ignition is on

New field finding (owner report on a real DR1 CAN unit, engine running; recorded in the evidence repo's
`dr1_field_compatibility.md`): the unit refuses `LOCK_DOORS` arming while the ignition is on — it will not arm a
running vehicle. The 2026-08-17 field pass was captured ignition-off, so this is the first engine-running
observation; a full engine-running accept/reject pass remains a tracked capture item (only arming is characterized
so far).

Acted on it with a PROACTIVE live-state gate. The app already reads the unit's live state (the 10 s `READ_STATE`
poll feeds `LiveUnitStatus`: ignition/doors/hood/trunk/battery) but only enforced an ignition precondition
*reactively* — the installer immobilizer-output test's send-time `RecoveredActionPreflight.IGNITION_OFF`, a
`READ_STATE` round-trip that denies after the tap — wired to one op. The proactive gate surfaces the precondition
before the tap:

- New shared `RecoveredStatePrecondition.IGNITION_OFF` (protocol module) with `blockReason(LiveUnitStatus?)`: a pure
  function returning a reason only when the live status positively reports ignition on; an unknown (null) ignition
  never blocks, so it fails open to the unit's NAK. A new `statePrecondition` field on `RecoveredDeviceAction`
  carries it.
- Gated the vehicle-arming actions: `lock-arm` and the installer `test-lock` (the same `LOCK_DOORS[0]` arming packet
  — they merge into one operation, so the gate follows the packet regardless of which role-binding `preferredBinding`
  selects), `silent-lock`, and the immobilizer test (now proactively greyed in addition to its unchanged reactive
  preflight). Disarm/unlock, mode returns, trunk, and every read — anything a driver might need with the engine
  running — are deliberately NOT gated, so a running car can always be disarmed.
- Fed `LiveUnitStatus` into the proactive gate on every interactive surface: phone + desktop `executionAccess` (a new
  `stateBlocked` signal + a last-precedence block, below role/auth/model/mode) drives the list- and detail-Send
  disable with a "Switch the ignition off first." reason (attached to the control's a11y `stateDescription`); and
  Android Auto `CarOperationPolicy.blockingReason` (threaded the car session's polled `LiveUnitStatus`, held on
  `CarCommandExecutor`) so the Auto row grey-out, confirm screen and send guard honor it too.
- Scope is interactive-surface. The auto-connect sweep is NOT pre-gated (its per-unit poll is off and it reads no
  state before sending), so a swept arm relies on the unit's NAK — the backstop everywhere. The user-facing string is
  an app-side precaution making no cross-model protocol claim: only DR1 CAN is hardware-confirmed; the precaution is
  applied across models because arming a running vehicle is never intended.

A 3-lens adversarial Opus review (correctness/integration, safety/semantics, provenance/honesty/UX) ran before
commit. It confirmed the core safety properties — disarm/unlock never gated; unknown/stale status can only ever
wrongly block an *arm*, never a disarm; a state block returns before any operation-store record or mode hop — and
surfaced fixes that were applied: (1) the `LOCK_DOORS[0]` arm operation merges the gated customer `lock-arm` with the
installer `test-lock`, and `preferredBinding` resolves a dealer/installer-only session to the (previously ungated)
`test-lock` — closed by gating `test-lock` too, with an installer-session regression test; (2) reworded the reason
from a unit-behavior assertion to an app-side instruction (honesty rule — only DR1 confirmed); (3) replaced a
fragile reason-string comparison with a typed `stateBlocked` signal on the access object; (4) hardened `execute()`
so a pure state block never triggers a mode-change hop for a command it will then refuse; (5) attached the reason to
the disabled Send button's a11y semantics; (6) extended the gate to Android Auto so `CarOperationPolicy` can't drift
from the phone's `executionAccess`. The sweep scope was reviewed and judged safe (no retry storm, no false success,
not left armed) and documented as interactive-only rather than claimed universal. Verified: `:shared:protocol:test`
(184) + `:android:app:testDebugUnitTest` (109) + `:android:app:assembleDebug` + `:android:auto:testDebugUnitTest`
(76) + `:desktop:app:test` (58) all BUILD SUCCESSFUL. Pushed to main.

## Update 2026-12-25 (cont.) — Two verified quick wins: bump-test "Stop" + LEARN_DOORS gate inversion

Both recovered from the installer app and verified against its decompiled source (a Sonnet investigation plus an
adversarial Opus cross-check, each high-confidence with exact citations into `FRMSWTBLEInstaller.decompiled.cs`), then
an independent Opus review of the built diff. One reviewer disagreement on a single selector was adjudicated against
the source (below) rather than taken on either reviewer's word.

**Bump-test "Stop" (BUMP_TEST / opcode 48, payload [0]).** We modeled only payload [1] (start). The installer sends
[1] on entering the bump-test screen (and from the "Enable Shock Sensor (if not responding)" button) and [0] when
backing out of that screen to CAN settings (installer :13161 / :16665). Added an installer-mode `bump-test-stop`
action (payload [0], QT6 + DR1 CAN, Installer mode). The [0]=stop reading is an INFERENCE — the app never labels the
byte and its only Bump_Test reply handler just logs "Bump_Test Changed", so the unit's behaviour is unobservable from
the app; the action description says so and that it is untested on hardware. BUMP_TEST is now excluded from the
auto-connect fleet sweep (both payloads): a per-unit interactive sensor self-test, and a blanket "stop", are not
fleet actions — matching the existing LEARN_DOORS / SNOW_MODE exclusions. (A user whose stored sweep op was the
bump-test start now falls back to read-state, which is harmless.)

**LEARN_DOORS gate was inverted (opcode 43).** The four installer door-learn steps were gated to CAN-fitted units
{QT6_CAN, DR1_CAN} on the assumption LEARN_DOORS is a CAN-bus command (Section B and `QtCommandProfile` both said so).
The source shows the opposite: door-learn is a hardwired door-trigger learn that the installer's per-UnitId layout
switch exposes on WIRED QT6 units and HIDES on CAN units (QTCAN→QT6_CAN and DRDEALER→DR1_CAN hide every learn button).
Corrected to per-selector wired sets: selector 0 (learn-wired-doors) → {Blue, Green, Red}, shown only when
ActiveLowDoors=On; selector 1 (learn-trunk) → {Blue, Red}, when ActiveLowTrunk=On; selector 3 (confirm-dome-light-fade)
→ {Blue, Red}, the second step of the dome-fade flow; selector 4 (learn-arm-disarm) → {Blue} only. The command-profile
layer was relabelled `CAN_BUS` → `CORE` (a wired door-trigger learn on the unit's own MCU; `DOOR_CHANGE` stays
`CAN_BUS`). The automatic LEARN_DOORS [4] step the installer fires on "Next" for ALL models (no unit check) is a fixed
wizard sequence, not a door-learn button, and is deliberately NOT exposed as a standalone CAN/DR1 operation — reproduce
it only inside a faithful installer wizard if one is built.

**Selector-4 Blue-only, adjudicated against source.** The built-diff reviewer flagged {Blue} as possibly too narrow
(arguing Red supports arm/disarm) while the verification cross-check had concluded Blue-only; the reviewer explicitly
could not verify trigger-type reachability per model. The source settles it: in `LoadSettings` the `ddltriggertype`
picker is non-interactive for wired units (`IsVisible=false`, `IsEnabled=false`, installer :18013-18016) and its index
is preset per model — Green=0, Blue=1, Red=2 (:18081-18087). `btnLearnArmDisarm.IsVisible=true` occurs at exactly one
site (:18699), inside the `SelectedIndex==1` branch only. Red is locked at index 2 (its ==2 branch sets the button
false) and Green at 0, so only Blue reaches selector 4. {Blue} is correct; the "in practice Blue only" description is
accurate, not an overclaim.

Verified: `:shared:protocol:test` (184) + `:android:app:testDebugUnitTest` (109) + `:android:app:assembleDebug` +
`:android:auto:testDebugUnitTest` (76) + `:desktop:app:test` (58) all BUILD SUCCESSFUL (re-run independently of the
builder). Pushed to main. The inline Section-B and gating-rationale notes above were corrected in the same change.

M5 firmware (`command_menu.cpp`) is NOT updated: it has no stop-bump-test row and still marks "Bump test" sweepable
(the apps now exclude it). A parity pass is queued for the next on-device flash — the device is currently unplugged.

## Update 2026-12-25 (cont.) — Settings-write wizard: raw-baseline patch + re-read verify (the flagship)

The WRITE_ALL_SETTINGS editor already shipped on phone and desktop; this hardens it into a safe wizard rather than a
new feature. Grounded in a 3-agent decompile/source map (app write-flow, settings model, decompiled callers), designed
around a table-free patch, implemented by one builder, then put through a 4-lens adversarial Opus review — all four
lenses (patch byte-math, re-read/transport safety, Compose-state/regression, provenance/safety) returned **zero**
findings after reading source and, in two cases, running the byte math.

**The defect being fixed (confirmed in our code AND the decompiled apps).** The old write re-serialized the WHOLE
edited form (`editedSettings.serialize(model)`). `serialize()` writes literal `0` to every offset the per-model layout
does not understand and rewrites values that `parse()` clamped on read. On DR1 CAN that **clobbers bytes 8
(CrashSensitivity), 9 (NoDealerLocks) and 15 (DomeLightFade) on every save, even an unchanged one**; GREEN/RED zero
still more offsets. The decompiled **customer** app (QTAP) does exactly this zero-fill (`GetBytes` writes 0 at 8/9/15),
which is what our Kotlin mirrors; the **installer** app does serialize those three, but with its own parser bugs
(CrashSensitivity read from `data[7]`, `data[15]` never parsed), so no app is a clean source of truth for them. Neither
app keeps a raw baseline, diffs, confirms, or re-reads to verify a settings write — our flow is now safer than both
originals.

**The fix — a raw-baseline patch needing no new per-model tables** (`QtUnitSettingsWrite.kt`, shared). We retain the
raw READ_ALL_SETTINGS payload (`editableBaseline`), bound to the same BLE address as the parsed settings. The write
payload is computed as: `before = seed.serialize(model)`, `after = edited.serialize(model)`, then every baseline byte
is kept **except** the offsets where `before != after` (the bytes the edit actually changed), which take the edited
value. Consequences, all covered by `QtUnitSettingsWritePatchTest`:
- Unmodeled bytes (DR1 8/9/15) are **preserved** — `before`/`after` both hold the literal 0 there, so they never count
  as "changed" and the real unit value survives.
- Clamped/out-of-range bytes are **preserved** when their field is untouched (both sides clamp identically → no diff →
  baseline byte kept), and only rewritten when the user edits that field.
- An unchanged edit reproduces the baseline **byte-for-byte** → nothing is written (Send is disabled at 0 changed
  offsets).
- The payload grows past the baseline length only for QT6 BLUE's 23rd parking-light byte on a unit that returned 22
  bytes, and only when that byte itself changed; trailing bytes the layout does not emit are kept.

**Safety rails added (phone + desktop, mirrored; shared logic so they cannot drift).**
- A visible **"This write has not been verified on hardware."** disclosure on the write-confirm dialog, alongside the
  existing "overwrites ALL unit settings / physical effect not confirmed" text and a byte-offset change list.
- **Block, do not auto-drive:** writing is disabled (with a reason shown) unless the unit is in **User or Valet mode**
  and the model is one `writePatch` supports. New `USER_OR_VALET_MODE` requirement; checked at the editor gate **and**
  re-checked at send time; the write never issues CHANGE_MODE itself (mirrors the customer app, which only exposes
  Settings in User/Valet).
- **Post-write re-read verification:** after the write ACK, one fresh READ_ALL_SETTINGS (same empty payload/codec as a
  normal read, same-unit-address guarded before and after) is compared byte-for-byte to the bytes sent →
  **Verified / Differs(offsets) / Unknown**. It **never retries** the destructive write; a failed/absent re-read fails
  safe to Unknown; the message notes the unit may normalize values since the path is not hardware-verified.
- The write stays **single-shot** and remains structurally **out of the auto-connect sweep and the raw console** (it is
  an ad-hoc action, not a catalog operation). Baseline and verify are both bound to the live unit, so a snapshot read
  from one unit can never be patched or verified against another.

**Deliberate scope limits (not defects).** The baseline is the read that seeded the editor, not a second fresh read
taken immediately before the write — the post-write verify is the safety net for any drift. Inhibits remain a separate
manual editor, not coupled as an "only if changed" step of the settings write. A 22-byte QT6 BLUE unit now receives 22
bytes (unless the parking-light byte changed), where the original always sent 23; whether such a unit accepts 22 is, like
the rest of this path, untested on hardware. There is no Compose UI test harness in these modules, so the editor/dialog
wiring is covered only indirectly (the shared patch/verify/gate logic is unit-tested).

Verified: `:shared:protocol:test` (193) + `:android:app:testDebugUnitTest` (109) + `:android:app:assembleDebug` +
`:android:auto:testDebugUnitTest` (76) + `:desktop:app:test` (58) all BUILD SUCCESSFUL. Firmware and Android Auto source
are untouched.

## Update 2026-12-25 (cont.) — Remote lifecycle: provenance, QT6-RED gating, sweep safety

A 3-agent map (recover the remote flows from all three decompiled apps; map what our catalog already exposes;
adversarially verify the attribution claims) established the true caller of every remote opcode first-hand, then one
builder applied the corrections and an independent Opus pass reviewed the diff (clean on all of: attribution
completeness, gating, sweep invariant, test non-vacuity, dead-code/fail-closed, the Auto send-gate, and provenance
honesty). This is a correctness pass — every remote opcode was already decoded and exposed; only *who* calls it, *which
unit* it is offered on, and *whether it belongs in the unattended sweep* were wrong.

**Verified caller truth (opcode → the app(s) that actually send it, all QT6 RED only):**
- `REMOTE_LEARN` (53, start [1]/stop [0]) — CUSTOMER (QTAP `btnLearnRemotes_Click`) and DEALER
  (`UnitSettingsRefreshed.btnLearnRemotes_Clicked`). Shown only for QT6 RED (customer ProductCode contains `QTRED`;
  dealer `UnitType.TypeEnum == 3`). The installer never sends it.
- `CLEAR_REMOTES` (56, no payload) — DEALER only (`btnClearRemotes_Clicked`), QT6 RED, destructive.
- `READ_REMOTES` (57) — INSTALLER only (`btnViewRemotes_Click` sends it; the 8×5-byte `RemoteModel` response parser is
  installer-only). The customer app has neither a sender nor a parser; the dealer app never sends 57.
- `REMOTE_TEST_MODE` (58, start [1]/stop [0]) — INSTALLER only (`btnTestRemotes_Click`), QT6 RED, ~42 s app-side window.
- `REMOTE_LEARN_TIMEOUT` (55) and `REMOTE_DEBUG` (59) — enum-only in every app, never transmitted; correctly remain
  unexposed as operations.

**Corrections applied:**
- `READ_REMOTES` was sourced `CUSTOMER_SOURCE` and gated to all four recovered QT6 models. Both were wrong: re-sourced
  to `INSTALLER_SOURCE` (its only real caller/parser) and narrowed to QT6 RED. Its role floor therefore moves from
  Dealer to Installer. It lives only under `installer.checks`.
- `REMOTE_TEST_MODE` was sourced `DEALER_SOURCE` under `dealer.remotes`, but the dealer app never sends opcode 58 and it
  had **no installer-surface home at all**. Re-homed to `installer.tests` with `INSTALLER_SOURCE`, QT6 RED.
- `dealer.remotes` previously carried read + test + learn + clear (a shared six-op list). Trimmed to exactly what the
  dealer app calls — learn start/stop and clear — with `DEALER_SOURCE`, QT6 RED. (The earlier "remote management is
  installer-only" framing was **refuted**: learn and clear are genuine dealer operations; only read and test are
  installer-only.)
- Every remote operation (customer learn, dealer learn + clear, installer read + test) is now gated to `QT6_RED_ONLY`,
  matching all three originals, which expose remote UI only on QT6 RED. On Android Auto the learn ops ride the customer
  binding and the gate is enforced at send time (`CarCommandExecutor` returns `Blocked` on a non-RED unit), not merely
  greyed out.
- `REMOTE_LEARN`, `REMOTE_TEST_MODE` and `CLEAR_REMOTES` are excluded from the unattended auto-connect sweep (an
  interactive learn/test window needs someone pressing a fob; a clear erases every paired fob) — joining the existing
  bump-test / door-learn / snow-mode exclusions. `READ_REMOTES` stays in the sweep (a plain read). The
  destructive-sweep-confirm set correctly drops `clear-remotes`.

**User-facing consequence (flagged):** these ops no longer appear on a DR1 (or any non-RED) unit. This is grounded — no
original app offers RF-remote functions outside QT6 RED, and the DR1 has no confirmed RF-remote support
(dr1_field_compatibility.md). It is trivially reversible (widen the gate) if a hardware capture later shows a DR1 does
respond. No decode or opcode was removed; only the surfacing was corrected.

Also corrected the stale inline claims this surfaced: the "parse sites in QTAP" list no longer includes `Read_Remotes`
(its parser is the installer's `RemoteModel`), the REMOTE_TEST_MODE promotable/caveat notes now read installer-only, and
`DEVELOPMENT.md` + `HARDWARE_CAPTURE_PLAN.md` now say READ_REMOTES is QT6 RED / installer-access.

Verified: `:shared:protocol:test` (194) + `:android:app:testDebugUnitTest` (109) + `:android:app:assembleDebug` +
`:android:auto:testDebugUnitTest` (76) + `:desktop:app:test` (58) all BUILD SUCCESSFUL. Firmware untouched; no Android
Auto source change was needed (the existing policy honors the model gate).

## Update 2026-12-26 — Recovered install-finish & door-learn flows (structure, guards, build decisions)

After the remote lifecycle and the settings-write wizard landed, a fresh decompile-grounded re-map (one agent to
investigate, an independent adversarial pass to verify) asked whether any remaining *flow* — a multi-step original-app
sequence, not a single opcode — is still a shippable gap. The decode/opcode surface was already exhausted; this looked
only at STRUCTURE (the user's standing complaint that recovered sequences are flattened into out-of-order buttons). The
result was one small shippable prompt (now shipped) and a set of larger flows deliberately left unbuilt. All cites below
are first-hand against the installer 1.39 managed decompile (`FRMSWTBLEInstaller`), regeneratable from the committed
APKs via `managed-decompile/extract_managed.py`. Recorded here so the recovered structure and the decisions survive the
temporary scratchpad decompile.

**Door-learn wire warnings — SHIPPED (app commit c972a95).** The original's door-learn is not a wizard: it is the four
`LEARN_DOORS` selectors we already expose (0 wired doors / 1 trunk / 3 dome-light-fade confirm / 4 arm-disarm learn) plus
two warnings the button handlers raise before sending. `btnLearnDoor` (`:16226`) does
`DisplayAlert("Warning", "Learning Doors Requires the door wire to be connected. Continue?", "Yes", "No")`;
`btnLearnTrunk_Click` (`:19321`) asks the trunk equivalent. Our two ops sent with no confirmation at all. Added a
per-operation `confirmationPrompt` on `RecoveredDeviceAction` carrying each string verbatim; `requiresSendConfirmation`
derives from it (so it cannot drift from the classification); the shared `ConfirmActionDialog` leads with the original
question, then our command/layer detail. Selectors 3 and 4 send with no `DisplayAlert` in the original
(`btnDomeLightOkay_Clicked` → `[3]`, `btnLearnArmDisarm_Click` → `[4]`), so they stay unprompted — no invented text. A
fail-fast invariant now requires every binding of an operation to agree on the prompt, so the operation-level prompt and
the per-binding gate can never diverge. Installer mode, wired QT6 only; stays out of the sweep and not surfaced in
Android Auto (customer-binding ops only).

**Install-finish — recovered in full, deliberately NOT built.** `btnFinish_Click` (`:18991`–`:19049`) is the installer's
end-of-fitment sequence:
- *Guard — ignition off:* refuses while `lblIgnitionFinal.Text == "On (switch off to finish fitment)"` ("Please switch
  off the ignition before finishing the installation.").
- *Guard — connected:* refuses while the link is reconnecting.
- *Model tweak:* for CAN/Green units a dealer-arm-type index of 1 sets `validationConditions.IgnoreDoors`.
- *Guard — all tests passed:* `if (!validationConditions.Finished())` it refuses and names the missing tests via
  `GetMissing()`.
- *Writes:* `install`/`replace` → `Send(Write_Vin, UTF8(vehicleVin.ToUpper()))`; `repair` → requires a fault reason
  (`ddlFault`) then `Send(Write_all_settings, AlarmSettings.GetBytes())`.
- *Mode + verify:* then `CheckMode()` (async) does `if (currentmode != EnumQTMode.Dealer) Send(Change_Mode, { 1 })` and
  re-reads, resending until the unit reports Dealer.

CORRECTION to an earlier assumption: install-finish ends in **Dealer** mode, not User. `Change_Mode { 1 }` is Dealer
(`KarrDeviceMode.DEALER.code == 1`; `{ 2 }` is User, used on the service-return path at `:14865`). *Why not built:* it
chains three destructive, never-hardware-tested writes (`Write_Vin` + `Write_all_settings` + `Change_Mode`); a faithful
version depends on the installer's full physical test checklist (`validationConditions.Finished()`), and a version that
dropped that guard would be *less* safe than the original; and the real close also waits on a Webhouse server response
before `Disconnect_BT`. The component ops already exist individually (`WRITE_VIN` is raw-console-only, settings go
through the write wizard, the mode switches are their own operations) — only the guarded sequence is unbuilt, by choice.
It needs dealer/installer keys, the server, and a real unit to attempt responsibly.

**Auto-reset on a fresh install — recovered, deliberately NOT copied.** `DefaultResetCheck` (`:17765`): on an `install`
job where `TransparentData.InstallResetCheck` is still false, it auto-sends `Reset_to_default`; otherwise it reads all
settings. Our catalog keeps `reset-to-default` a manual, confirmed installer operation and never auto-fires it —
recovering a destructive auto-step is not a reason to reproduce it.

**RESET_TO_DEFAULT in the unattended sweep is intentional, not a bug.** `reset-to-default` is a confirmed member of the
auto-connect sweep's arm-time-confirm set (`{reset-to-default, lock-doors-00, silent-lock-00, clear-violations}`, pinned
by `autoConnectSweepConfirmsDestructiveOrArmingOperationsAtArmTime`). `CLEAR_REMOTES` is *excluded* from the sweep not
for raw destructiveness but as part of the RF-remote family (interactive / RED-only / erases paired fobs); the factory
reset is treated like every other destructive installer/arming op — permitted in a fleet sweep but gated behind an
explicit arm-time confirmation. The asymmetry is principled and left as-is; do not reclassify it without cause.

**Session-end remote stop (app commit 3e1ae70).** Separately, dismissing the remote learn/test listening panel now
sends the matching `REMOTE_LEARN`/`REMOTE_TEST_MODE` stop (payload 0) so a unit is not left in learn/test mode, and
records it in the operation history (navigate-away and disconnect are left to the unit's own timeout, by design).

**Net:** the safe, valuable, provenance-clean command-flow frontier is exhausted. The remaining flow work (install-finish,
the installer physical-test checklist, the dealer sale / BCA / return sequences) is gated on dealer/installer keys, the
Webhouse server, or a real unit, or was judged too destructive to reproduce without hardware to verify against.
Single-command decode/opcode parity remains complete.

Verified: door-learn change built, adversarially reviewed (SHIP; the one latent binding-divergence nit folded in as the
invariant), and shipped (c972a95). `:shared:protocol:test` (195) + `:shared:transport:test` (93) +
`:shared:persistence:test` (45) + `:android:app:testDebugUnitTest` (109) + `:android:app:assembleDebug` +
`:android:auto:testDebugUnitTest` (76) + `:desktop:app:test` (58) all BUILD SUCCESSFUL. Firmware untouched.

## Update 2026-12-27 — Caller-less opcode frontier map (apps × DR1 hardware)

The standing question — how much of the protocol surface is *defined but unexercised* — is now answered precisely. A
four-agent workflow (one Sonnet send-inventory per app across all five decompiled assemblies — customer `QTAP`, dealer
`FRMBLEDealerApp` + `WebhouseStandard`, installer `FRMSWTBLEInstaller` + `WebhouseStandard` — then an independent
adversarial Opus pass that tried to *refute* every caller-less candidate) classified all 82 `QtCommand` entries by
whether any app actually **sends** them. Cites are first-hand against the scratchpad decompiles (regeneratable from the
committed APKs via `managed-decompile/extract_managed.py`); the result is then cross-referenced against the 2026-08-17
DR1 field-compat capture (`dr1_field_compatibility.md`).

**Sent vs caller-less.** 38 of the 82 enum entries are sent by at least one app; **44 are caller-less** (no app sends
them). The Opus verify pass returned **zero corrections** — it re-searched all five files for named sends, numeric
`(EnumQtCommand)N` casts, and variable/loop dispatch, and confirmed every candidate. Per-app send counts: customer 17,
installer 31, dealer 18 (union 38). The send path is uniform — `TransparentData.Send(EnumQT…, byte[])` →
`QT_Protocol.Generate` → `WriteAsync`; a `null` payload still puts a single `0x00` byte on the wire.

**The 44 caller-less opcodes, by app role:**

- **Auth / framing machinery (7)** — handled by the transport layer, never a catalog command: `ACK_OK`(0),
  `REQUEST_AUTH`(14), `AUTH_SUCCESS`(16), `AUTH_FAILED`(17), `CAN_MESSAGE`(253), `NONE`(254), `ACK_ERROR`(255). (The apps
  *do* send `PROVIDE_AUTH`(15) as the handshake reply, so it is not caller-less.)
- **Received-only (6)** — decoded on receive, never sent: the three unsolicited unit pushes `VEHICLE_EVENT`(13),
  `REMOTE_LEARNT`(54), `REMOTE_TEST_RECEIVED`(60); plus `BOOTLOAD_STATUS`(29) and `CHECK_CAN_ERRORS`(42) (read during
  their flows, never requested by that opcode); plus `WRITE_SPECIFIC_SETTING`(4), which exists only as a dead
  `SentCommand` ACK branch in the customer app and is never actually sent.
- **Unreferenced (31)** — present only in an enum definition, with no send and no handler anywhere.

**Structural find — the dealer superset enum.** The customer and installer command enums are contiguous `0`–`63` plus
`PIC2_READY`(67). The dealer app's shared `WebhouseStandard` enum is the full superset, extending to `SET_SECURE_KEY`(78).
Opcodes **64–66 and 68–77** (`READ_RESET_CAUSE`, `READ_IO_PROTECTION`, `RESET_UNIT`, `SECURE_ARM`/`SECURE_DISARM`,
`READ_MODE_HISTORY`, `READ_REGISTER`, `ELITE_MODE`, `CAN_FILE_DELETE`, `ALARM_TRIGGER`, `SET`/`GET_MOVEMENT_SENSITIVITY`)
exist *only* in that superset — the customer/installer apps cannot emit them even in principle. Of that high range the
dealer app actually sends only `SNOW_MODE`(71) and `SET_SECURE_KEY`(78, key provisioning via
`Convert.FromBase64String(chosenvehicle.CustomKey)`); the rest are declared-but-unused even there.

**Cross-reference with the DR1 hardware capture (the key result).** "Caller-less in the apps" does *not* mean "unknown to
us": the 2026-08-17 DR1 Command-console pass drove opcodes directly, independent of whether any app sends them. Against
that capture the 44 split as:

- *Hardware-confirmed usable on DR1 (10):* `READ_VIN`(35), `READ_SERIAL`(39), `CAN_FILENAME`(18), `CAN_FILE_VERSION`(20),
  `DEBUG_MESSAGE`(47), `GET_TILT_SENSITIVITY`(50), `READ_RESET_CAUSE`(64), `READ_IO_PROTECTION`(65) accepted;
  `READ_SPECIFIC_SETTING`(2) and `WRITE_SPECIFIC_SETTING`(4) recognized (reject `02`/`04` = needs a parameter), with the
  full `READ_SPECIFIC_SETTING` selector table captured. **This closes an apparent provenance gap:** our
  `RecoveredWorkflowCatalog` exposes `READ_VIN`/`READ_SERIAL`/`READ_SPECIFIC_SETTING` even though no app sends them —
  correctly, because they are grounded in *this hardware capture*, not in an app send-site. No catalog change is implied.
- *Hardware-confirmed unsupported on DR1 (reject `01`, "does not recognize") (9):* `READ_GPIO`(9), `VEHICLE_EVENT`(13 as a
  sent command), `SECURE_ARM`(68), `SECURE_DISARM`(69), `READ_MODE_HISTORY`(70), `READ_REGISTER`(72), `ELITE_MODE`(73),
  `ALARM_TRIGGER`(75), `GET_MOVEMENT_SENSITIVITY`(77). DR1 CAN does not implement these; a QT6 unit may differ (untested).
  Note DR1 recognizes `GET_TILT_SENSITIVITY` but rejects `GET_MOVEMENT_SENSITIVITY`.
- *Behaviorally dark — never exercised by an app OR the DR1 pass (the real target, 14):* skipped as destructive on the
  pass — `CONFIGURE_GPIO`(10), `LOW_POWER_OR_REPAIR_MODE`(46), `SET_TILT_SENSITIVITY`(49), `RESET_UNIT`(66),
  `SET_MOVEMENT_SENSITIVITY`(76); and never captured before the overnight Doze restart cut the pass short —
  `CAN_LEARN_MODE`(21), `CAN_BAUD_FILE`(22), `DOOR_CHANGE`(51), `BUS_STATE`(52), `CAN_FILE_DELETE`(74),
  `GMLAN_TIMING_READ`(62), `GMLAN_TIMING_WRITE`(63), `REMOTE_LEARN_TIMEOUT`(55), `REMOTE_DEBUG`(59). (The received-only
  pushes 13/29/42/54/60 are decoded by our tooling even where the console never probed the opcode as a *send*.)

**The real remaining frontier**, therefore, is not opcode *breadth* — every opcode's existence and wire framing is known —
but *behavior* for those ~14 caller-less opcodes that neither an app nor the DR1 pass has exercised. They are precisely
the hardware re-run target list (the on-device `CommandCompatStore` now persists results across a Doze restart, so a
resumed pass survives leaving the screen), and for the CAN / GM-LAN / bootloader / RF-remote families, also the
Webhouse-server and firmware sources that remain out of reach.

**Enriched send facts recovered in passing** (these confirm/extend existing catalog entries; no change needed):
`CHANGE_MODE`(5) payloads map `{1}`=Dealer, `{2}`=User, `{3}`=deactivate/no-sale, `{4}`=BCA, `{5}`=Valet (customer
`btnValet_Click`); the dealer app owns the bootloader / CAN-file chunk sequence (`25`–`28`, `7`) and `SET_SECURE_KEY`(78);
the installer owns `WRITE_VIN`(36, `btnFinish_Click`), the `LEARN_DOORS`(43) selectors `{0,1,3,4}`, `BUMP_TEST`(48)
`{0,1}`, and the `VEHICLE_CONTROL`(24) output ordinals `{0,1,2,3,4,10}` (OEM-disarm / horn / immobilizer / park-lights /
OEM-output / trunk-pop).

**Method caveats.** Static decompile analysis only. The dealer app (≈68k lines) has a generic `UnitCommandData` dispatch
where the opcode is carried in a variable rather than a literal cast; the verify pass traced it and found it funnels only
the literal-cast codes already inventoried (no hidden send). The DR1 data is a single unit — DR1 CAN, firmware v7, User
mode, ignition off — not a general model matrix; unsupported/accepted verdicts can differ on a QT6 unit.

**Net:** 82 opcodes = 38 sent + 44 caller-less (7 framing / 6 received-only / 31 enum-only). Of the 44, 10 are
hardware-confirmed usable on DR1, 9 hardware-confirmed unsupported on DR1, and ~14 remain behaviorally dark pending a
resumed hardware pass or server/firmware sources. No app send-site remains undiscovered, and no catalog correction is
implied — the apparent `READ_VIN`/`READ_SERIAL`/`READ_SPECIFIC_SETTING` divergence is resolved by the hardware capture.
This is a map of the frontier, not new exposable functionality: everything safe and provenance-clean is already built.
