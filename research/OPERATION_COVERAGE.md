# Operation coverage: recovered command space vs. exposed operations

A cross-app audit of **which recovered device commands the KARR Key apps
actually expose as guided operations**, and — for the ones they do not — what
is still missing before they safely could. It exists to serve the project goal
of surfacing every bit of original-app functionality *without* asserting
protocol provenance the retained notes do not support.

This is written findings only. It names commands and classifications; it does
not contain payloads, keys, captures, or reconstructed source. Exact caller
payloads live in the evidence repository (`neednotapply/KARR-Key-research`),
not here.

## Sources

| Source | Role in this audit |
|---|---|
| `shared/protocol/.../QtCommand.kt` | The recovered command space: `0..78`, `253`, `254`, `255`. |
| `shared/protocol/.../QtCommandProfile.kt` | A-priori risk/layer classification of **every** command (exhaustive `when`, no `else`). |
| `shared/protocol/.../RecoveredWorkflowCatalog.kt` | The curated, caller-backed operations the apps actually surface. Invariant: every visible operation sends one distinct recovered packet. |
| `shared/protocol/.../QtResponseDecoder.kt` | The recovered response decoders (9 commands decoded to human-readable fields). |
| `karr_*/KNOWN_DATA.md` | Per-app recovered feature lists (Customer v2.15, Dealer v3.131, Installer v1.39). |

## What is exposed today

The catalog surfaces **31 distinct commands** as guided operations or reads
(authorization- and model-gated), covering the common field workflow:

- **Controls:** `LOCK_DOORS`, `UNLOCK_DOORS`, `SILENT_LOCK`, `SILENT_UNLOCK`,
  `VEHICLE_CONTROL` (trunk / experimental alarm- and immobilizer-output tests),
  `CHANGE_MODE` (Installer/Dealer/User/No-sale/BCA + valet/return), `BUMP_TEST`,
  `REMOTE_LEARN` (start/stop), `CLEAR_REMOTES`, `CLEAR_VIOLATIONS`.
- **Reads (20):** `READ_ALL_SETTINGS`, `READ_SPECIFIC_SETTING`, `READ_STATE`,
  `READ_MODE`, `READ_VIN`, `READ_SERIAL`, `READ_FIRMWARE_VERSION`,
  `READ_VIOLATIONS`, `READ_VIOLATION_INHIBIT`, `READ_VEHICLE_BATTERY_VOLTAGE`,
  `READ_RESET_CAUSE`, `READ_IO_PROTECTION`, `GET_TILT_SENSITIVITY`,
  `READ_REMOTES`, `BUS_STATE`, `CAN_FILENAME`, `CAN_FILE_VERSION`,
  `CAN_READ_FLAG`, `CHECK_CAN_ERRORS`, `GMLAN_TIMING_READ`, `DEBUG_MESSAGE`.

The raw command console can additionally send **any** classified command with
its risk/layer tag; this audit is about the *guided* operation surface, which is
deliberately narrower (caller-backed only).

## The gap

Commands that are classified in `QtCommandProfile` and, per the per-app
`KNOWN_DATA.md`, correspond to **real original-app features**, but are not yet
exposed as guided operations. Grouped by what is still needed. None is a code
defect — each is an intentional omission pending evidence, recorded here so the
decision is visible rather than forgotten.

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
| `SNOW_MODE` (71), `ELITE_MODE` (73) | State change, CORE | Dealer **"tent / snow modes"** | The payload (on/off? a level byte?) and the recovered caller. The feature is confirmed; the exact packet is not in the retained notes. |
| `LOW_POWER_OR_REPAIR_MODE` (46) | State change, CORE | Customer **"repair mode"** / local diagnostic | Caller + payload; define the reversible transition and its confirm-read. |
| `SECURE_ARM` (68), `SECURE_DISARM` (69) | State change, CORE | Customer arm/disarm family (distinct from `LOCK`/`UNLOCK`/`SILENT_*`) | Caller + payload; clarify how they differ from the exposed arm/disarm controls so two near-identical operations are not shown without cause. |
| `SET_TILT_SENSITIVITY` (49), `SET_MOVEMENT_SENSITIVITY` (76) | State change, CORE | Sensitivity configuration (the write side of the reads above) | The value-byte range/encoding from the recovered caller. |
| `LEARN_DOORS` (43), `DOOR_CHANGE` (51) | State change, CAN bus | Installer door-learn routine | Caller + the multi-step learn sequence; CAN-fitted units only. |

### C. Intentionally out of scope (not gaps to close casually)

Left out on purpose; exposing any of these is a deliberate, separately-reviewed
decision, not parity work:

- **Destructive / provisioning:** `WRITE_ALL_SETTINGS`, `WRITE_SPECIFIC_SETTING`,
  `WRITE_VIN`, `WRITE_VIOLATION_INHIBIT`, `RESET_TO_DEFAULT`, `RESET_UNIT`,
  `SET_SECURE_KEY`, `CONFIGURE_GPIO`.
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

`QtResponseDecoder` decodes **9** commands to fields (`READ_ALL_SETTINGS`,
`READ_SPECIFIC_SETTING`, `READ_STATE`, `READ_MODE`, `READ_VIN`,
`READ_VIOLATIONS`, `READ_VIOLATION_INHIBIT`, `READ_FIRMWARE_VERSION`,
`READ_VEHICLE_BATTERY_VOLTAGE`). Other exposed reads (`READ_SERIAL`,
`READ_RESET_CAUSE`, `READ_IO_PROTECTION`, `GET_TILT_SENSITIVITY`, the CAN reads,
`GMLAN_TIMING_READ`) are shown raw. The M5Stick firmware now mirrors **7 of the 9**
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
