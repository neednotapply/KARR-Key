# Hardware capture plan: live-unit session

Authorized research on a live DR1 CAN unit and, later, a live QT unit. This is a plan, not a record of results. Anything marked **unknown** has no
recovered or captured basis; write down what the unit does and do not fill it in from the name.

Sources: `QtCommand.kt`, `QtCommandProfile.kt`, `RecoveredWorkflowCatalog.kt`,
`CommandCompatStore.kt`, the console and operation screens, `OPERATION_COVERAGE.md` (with its 2026-12-24 first-hand-decompile and no-hardware-frontier updates), and the evidence
repo's `dr1_field_compatibility.md` (capture of 2026-08-17).

## 1. Objective and scope

| Session | Unit | What it adds |
|---|---|---|
| A (first) | DR1 CAN, firmware v7 at last capture | The commands the earlier pass missed, settings selectors `0x0C`, `0x0D`, `0x0F`-`0x13`, raw response frames, the advertisement battery byte |
| B (later) | A live QT unit (record the exact variant) | The first hardware data for any QT unit: accept/reject map and raw layouts for differences known so far only from reverse engineering |

QT differences the app encodes that session B can observe with reads alone:

- Settings blob layout differs per QT6 variant (22 bytes; 23 on QT6 BLUE).
- `READ_REMOTES` is offered only on QT6 RED (eight 5-byte records expected).
- The violation-inhibit driver-door bit is bit 4 on QT6 CAN and bit 1 elsewhere. A read shows the
  mask; proving the mapping needs a write, which is out of scope.
- The customer app queries `CAN_READ_FLAG` on QT6 CAN v42 or later. The flag's meaning is unknown.
- `GMLAN_TIMING_READ` only means something on a GM-LAN vehicle.

QT7 GREEN is a known model code but is not in the app's QT6 operation gates.

**Note on the earlier capture.** Its introduction says it covers `0x01`-`0x26`, but its tables also
list results for codes up to `0x4D`. This plan follows the tables. A command is "captured" if it
appears under Accepted, Unsupported, Needs input or No response.

## 2. Safety classification

**Profile** is the risk in `QtCommandProfile` (`SAFE_READ`, `STATE_CHANGE`, `DESTRUCTIVE`).
**Danger** is its `dangerScore` (0-10). **Tier** is this plan's rule. Where the plan is stricter than
the profile, the table says so.

- **Tier 1, read-only.** Fire in order. For the caller- or hardware-confirmed reads, no expected
  vehicle state change. `READ_MODE_HISTORY` and `GET_MOVEMENT_SENSITIVITY` also sit here: they have no
  recovered caller, but their `READ_`/`GET_` names and the tilt-read analogue make them very likely
  genuine reads.
- **Tier 1b, unverified direction.** `BUS_STATE`, `REMOTE_DEBUG`, `GMLAN_TIMING_READ`, `READ_GPIO`,
  `READ_REGISTER`. That these only read is a-priori (name or classification), not confirmed by a
  caller or hardware. Fire one at a time, announce each out loud and keep your eyes on the vehicle.
  No revert is planned, so **STOP at any physical or state effect**.
- **Tier 2, state change.** Optional. Say the command out loud, confirm, send once, verify, revert.
- **Tier 3, DO NOT FIRE.** Not part of a compatibility sweep. Only with the vehicle owner's explicit
  go-ahead for that one command, a written reason and a known recovery. "Unknown recovery" means no.

**The app does not protect you here.** In the console, only `DESTRUCTIVE` commands and a few others
(for example `WRITE_VIN`, `GMLAN_TIMING_WRITE`) ask for confirmation. `DOOR_CHANGE`, `SECURE_ARM`,
`SECURE_DISARM`, `ELITE_MODE`, `CAN_LEARN_MODE`, `LOW_POWER_OR_REPAIR_MODE` and the sensitivity
writes **send on a single tap**. So do several guided operations, including the door-learn steps.

Corrections to the group names used when planning this session:

- `CAN_LEARN_MODE` is not a read. The profile says `STATE_CHANGE`, and `OPERATION_COVERAGE.md` parks
  it with the CAN-file workstream. It is Tier 3.
- "Bootloader" has one read by profile (`BOOTLOAD_STATUS`). The rest are `DESTRUCTIVE`. The coverage
  audit parks the whole set, STATUS included, so it is in no tier and not part of the sweep.
- "PIC2 / 2nd MCU" has nothing safe to send: `BOOTLOAD_ENTER_PIC2` is destructive and `PIC2_READY`
  is emitted by the unit.
- "Protocol / response" codes are not commands. Record them only if they arrive on their own.

## 3. Ordered capture sequence

### Step 0: before going to the car

1. Install a **debug** build of the Android app. Trace logging and `adb run-as` need it. Do not
   uninstall an existing install first; that erases the stored results.
2. Back up any existing results (command in section 4).
3. **Turn off "Auto-connect & send" and favorite auto-connect**, including from Android Auto. A sweep
   must never reach a vehicle on its own, especially with any other unit in range.
4. Power off any M5Stick running the KARR firmware. Its AutoSweep can sound the siren.
5. Have the keys for the roles you need. `Read specific unit setting` needs installer access.
   The CAN reads need dealer or installer access; `Read learned remotes` needs installer access.
6. Carry the mechanical key and a working fob **on your person**, not in the car.
7. Vehicle outdoors or in open air, in Park, parking brake on, nobody inside or in the trunk,
   not needed for the next few hours.
8. Start a log and leave it running (the phone's logcat buffer does not survive a reboot):
   `adb logcat -s KARR/Ble KARR/Cmd KARR/Compat KARR/Proto > capture.log`
9. Recommended: enable Android's Bluetooth HCI snoop log (developer options) and restart Bluetooth.
   It keeps advertisements and every frame. It also holds the auth exchange, so treat it as secret.
10. Keep the phone charged and awake. The last session lost on-screen results to a Doze restart.
11. **Account for auto-mode-change; it changes the unit's mode for you.** When an operation is blocked
    only by unit mode, the app sends `CHANGE_MODE` (to Installer mode, for some) before the send.
    There is no setting to turn this off. Watch for "Switching to ... mode first" (guided) or
    "Switched to ... mode first" (console). Skip any operation you know needs another mode. If either
    message appears, note it, read the mode and switch back (see **Mode changes**, step 7) before the
    next send.

### Step 1: advertisement, before connecting

Use a BLE scanner that shows raw advertisement bytes (for example nRF Connect), or the HCI snoop log.
The app's trace logs only a count of manufacturer records, not their bytes.

1. Copy the **whole** raw advertisement and scan response, several samples, with time.
2. Note engine off. Later (step 3) read battery voltage and pair it with these bytes.
3. Optional, owner present, Park, open air: repeat with the engine running to get a second voltage.
   Two voltages help identify which byte moves.

`OPERATION_COVERAGE.md` records that the customer app computes `byte5 x 60 / 1000` from a record in
its own library's representation. **Which byte that is in the Android advertisement is unknown.** Do
not conclude from one sample. The app's `BleAdvertisementData` already rebuilds the manufacturer record
to the layout the customer app indexed (restoring the 2-byte company id), so capture the **full**
manufacturer-specific record each sample; pinning `byte5` against two voltages turns the known formula
into a shippable scan-card value. Where snow-mode state sits in the advertisement is also **unknown**.
DR1 rejected `SNOW_MODE`, so on DR1 this is a baseline only.

### Step 2: identify the unit

Connect manually, then run guided reads: **Read unit mode**, **Read unit state**, **Read vehicle
battery**, **Read firmware version**, **Read unit serial**, **Read stored VIN**.

Write down model, firmware, **starting mode**, armed state and door states. The starting mode is what
you must leave the unit in. Stop if the model is not what you expected.

### Step 3: baseline snapshot

**Read all unit settings**, **Read violation inhibit settings**, **Read violations**. Save the raw
frames. This is the record to compare against at the end.

### Step 4: CAN reads

**Read CAN file name**, **Read CAN file version**, **Read CAN flag**, **Check CAN errors** (the one
here that DR1 has not been tested with).

Raw targets:

- CAN file name and version: the full payload hex, including any trailing `00`, `0D`, `0A` or
  padding. This shows how the unit frames the *response*. Framing and terminator of a CAN file
  **upload** cannot be captured without writing a file, which is out of scope. It stays unknown.
- `Read unit serial`: the full RX frame, to see the start byte, length, checksum and any terminator
  inside the payload.
- `Check CAN errors`: all payload bytes (four flag bytes are expected from the recovered parser).

### Step 5: remaining settings selectors

**Read specific unit setting**, choose from the dropdown, one at a time:
`0x0C`, `0x0D`, `0x0F`, `0x10`, `0x11`, `0x12`, `0x13`. Record the two response bytes or the reject
code. On session B do all of `0x00`-`0x15`.

### Step 6: console reads (Tools, Command console)

Leave the payload field **blank**. Check the command name on the card before tapping Send.

`BUS_STATE`, then `REMOTE_DEBUG`, then `GMLAN_TIMING_READ`. All three are Tier 1b: one at a time,
announced out loud, eyes on the vehicle, STOP at any physical or state effect.

- `REMOTE_DEBUG` is tagged as a read from its name. No caller was recovered. If anything physical
  happens, stop.
- Response layouts for all three are unknown. Record bytes only.

**Session B only:** **Read learned remotes** (guided; it is blocked on DR1), then console
`READ_GPIO`, `READ_MODE_HISTORY`, `GET_MOVEMENT_SENSITIVITY`, `READ_REGISTER` (blank payload; do not
guess an address). `READ_GPIO` and `READ_REGISTER` are Tier 1b; the same rule applies.

**Not part of the sweep (out of tier, optional):** console `BOOTLOAD_STATUS`. It is a read by profile,
but the coverage audit parks the whole bootloader set, no caller payload is confirmed here, and a
wrong assumption costs the most there. Skipping it is fine. Never follow it with any other bootloader
command.

### Step 7: optional Tier 2, each with an explicit go-ahead

Skip this step unless you need the answer. On a vehicle you do not own, skip unless its owner is
present and agrees to each one.

| Command | How | Verify | Revert |
|---|---|---|---|
| `REMOTE_TEST_MODE` | Start remote test, press a fob | Unit pushes, if any; the app now logs `REMOTE_TEST_RECEIVED` (0x3C) as **"Test remote detected"** in unit events | **Stop remote test** |
| `REMOTE_LEARN` | Start remote learning. Press no fob you do not want paired | Unit pushes, if any | **Stop remote learning** at once. A learned fob can only be removed by clearing all of them (Tier 3) |
| `UNLOCK_DOORS` / `SILENT_UNLOCK` | Guided | Look at the doors; Read unit state | Lock with the fob |
| `LOCK_DOORS` / `SILENT_LOCK` | Guided, door open, fob in hand | Look at the doors; Read unit state | Unlock with the app or fob |
| `BUMP_TEST` | Guided, Installer mode | Response and pushes | Restore the starting mode (below) |
| `VEHICLE_CONTROL` named output tests (horn, park lights, OEM disarm, OEM trigger, trunk) | Guided, one at a time, area clear | Watch and listen; an ACK is not proof | Close trunk by hand. Other outputs' duration and reset are unknown |
| `CHANGE_MODE` | Guided mode switches | **Read unit mode** | Switch back (below) |
| `SNOW_MODE` (session B) | Set snow-mode window, 1 hour | Advertisement before and after | **No cancel command is known.** It should lapse after the duration; unverified |
| `DISCONNECT_BT` | Use the app's Disconnect button | Link drops | Reconnect |

`LOCK_DOORS` and `SILENT_LOCK` drew **no reply** last time, while both unlocks were acknowledged.
They are already captured, so only retest to resolve that. The guided operations send payload `00`;
whether the earlier console test did is not recorded.

**Mode changes.** Guided operations that need another mode switch the unit **before** sending, and you
should assume the app does not switch it back. The console does the same when a command and payload
match a mode-gated operation. There is no setting to turn this off (step 0, item 11), so no sweep step
should change mode unseen. From Installer mode the app offers no direct path to
User: go **Installer to Dealer, then Dealer to User**, then read the mode. Do not leave User mode
unless you hold the keys to get back.

### Step 8: close out

Read unit mode, state, all settings and violation inhibit again and compare with step 3. Confirm the
mode matches the start, remote learn and test are stopped, the vehicle starts, and lock/unlock works
from the fob. Then export (section 4).

## 4. How results are recorded

**Not everything is saved automatically.**

| Send path | What persists |
|---|---|
| Command console | `CommandCompatStore` (SharedPreferences): `"<modelCode>:<COMMAND>:tx=<HEX or ->"` to `OK rx=<NAME>:<payload hex>`, `REJ:0x..`, `TIMEOUT` or `LINK`. Survives leaving the screen and app restarts |
| Guided **Read specific unit setting** | Same store |
| **Every other guided operation** | **No response bytes in that store.** The operation history keeps only type and state. The raw frame is on screen and in the debug logcat |

So for guided operations, rely on the running `capture.log`, and use Copy on each result as a backup.
The on-screen preview is cut at 48 bytes; the logcat `RX` line has the full frame.

Limits of the store:

- Re-sending the same command and payload **overwrites** the earlier result.
- Keys are by model code only, with no unit serial, mode or time. A second unit of the same model
  overwrites the first. Export between sessions.
- It stores the payload, not the full frame.
- Nothing is stored if the unit model is unknown.
- Operation history's Clear button erases the journal. Do not use it during a session.

Export before leaving the car:

```
adb shell run-as com.karr.key cat /data/data/com.karr.key/shared_prefs/karr_key_command_compat.xml > compat.xml
```

Also keep `capture.log`, the advertisement samples, your notes and, if enabled, the snoop log. Then
turn snoop logging off. (The desktop app writes the same kind of map to `command_compat.json`.)

**Before anything goes into a repository**, remove VINs, GPS coordinates, BLE addresses, unit serials, remote serials and any auth bytes. After session B, remove any non-owned unit key from your devices unless its owner wants you to keep it.

## 5. STOP and skip rules

**Stop the session** if any of these happen:

- The vehicle will not start, or an immobilizer or starter output appears active.
- Doors lock or unlock, the trunk opens, or the siren sounds when you did not ask for it.
- The unit reports a mode you did not select and you cannot switch it back.
- A read causes any physical effect.
- The unit stops advertising or reconnecting.

Recovery, in order: **Unlock and disarm** (the recovered installer step for returning to a
disarmed state), the fob, the mechanical key, then the installer. Do not try `RESET_UNIT`,
`RESET_TO_DEFAULT` or other console commands as a fix. For a link-loss stop, the app cannot send
anything: go straight to the fob or mechanical key.

**Never fire in this session:** `VEHICLE_CONTROL` selector `02` (experimental immobilizer output; the
earlier capture shows it wanted a different mode, so do not supply one). Selector `07` (siren) is not
needed. Do not type payloads by hand into the console.

**If a command hangs or times out** (5 seconds):

1. Do not tap again. Do not repeat any state change.
2. **Wait about 10 seconds before the next send.** A late generic `ACK_OK` or `ACK_ERROR` could be
   counted as the next command's reply.
3. Run **Read unit state** to see what actually happened.
4. If the link dropped, reconnect, read mode and state, then decide.

**Silence proves nothing.** `TIMEOUT` means no matching reply was seen. It does not mean the command
failed, was unsupported or did nothing. The reverse also holds: an acknowledgement does not prove a
physical action. Judge by looking at the vehicle and reading state back.

**Skip, do not force:** a reject `01` (unsupported) is a complete result. `02`/`04` (needs a valid
payload) and `03` (needs another mode) are also results. Do not guess payloads or change mode just to
turn a reject into an accept.

## 6. Checklist

Send via: **G** guided operation, **C** console (blank payload), **-** do not send.
DR1 status: `OK`, `REJ xx`, `silent`, `open` (never captured). Session B treats every row as open.

### Tier 1: read-only

| Done | Command | Opcode | Danger | DR1 | Via | Record | Notes |
|---|---|---|---|---|---|---|---|
| [ ] | READ_MODE | 0x22 | 0 | OK | G | frame, model, mode | Baseline |
| [ ] | READ_STATE | 0x21 | 0 | OK | G | frame | Contains GPS; redact |
| [ ] | READ_VEHICLE_BATTERY_VOLTAGE | 0x2C | 0 | OK | G | voltage, frame | Pair with advertisement |
| [ ] | READ_FIRMWARE_VERSION | 0x1E | 0 | OK | G | frame | |
| [ ] | READ_SERIAL | 0x27 | 0 | OK | G | full frame | Serial framing target |
| [ ] | READ_VIN | 0x23 | 0 | OK | G | present/blank | Redact |
| [ ] | READ_ALL_SETTINGS | 0x01 | 0 | OK | G | full blob, length | Baseline |
| [ ] | READ_VIOLATION_INHIBIT | 0x28 | 0 | OK | G | mask bytes | Baseline |
| [ ] | READ_VIOLATIONS | 0x1F | 0 | OK | G | frame | Do not clear |
| [ ] | CAN_FILENAME | 0x12 | 1 | OK | G | full payload | Terminator/padding |
| [ ] | CAN_FILE_VERSION | 0x14 | 1 | OK | G | full payload | |
| [ ] | CAN_READ_FLAG | 0x13 | 1 | OK | G | byte | Meaning unknown |
| [ ] | CHECK_CAN_ERRORS | 0x2A | 1 | open | G | all bytes | |
| [ ] | READ_SPECIFIC_SETTING | 0x02 | 0 | partial | G | per selector | `0C 0D 0F 10 11 12 13` open |
| [ ] | READ_REMOTES | 0x39 | 0 | blocked | G | full frame | QT6 RED only; redact serials |
| [ ] | READ_IO_PROTECTION | 0x41 | 0 | OK | G | byte | Recheck optional |
| [ ] | READ_RESET_CAUSE | 0x40 | 0 | OK | G | bytes | Recheck optional |
| [ ] | GET_TILT_SENSITIVITY | 0x32 | 0 | OK | G | byte | Recheck optional |
| [ ] | DEBUG_MESSAGE | 0x2F | 0 | OK | G | outcome | Recheck optional |
| [ ] | READ_MODE_HISTORY | 0x46 | 0 | REJ 01 | C | outcome, bytes | Session B; no recovered caller |
| [ ] | GET_MOVEMENT_SENSITIVITY | 0x4D | 0 | REJ 01 | C | outcome, bytes | Session B; no recovered caller |

### Tier 1b: unverified direction

One at a time. Announce each out loud and keep your eyes on the vehicle. No revert is planned:
**STOP at any physical or state effect.**

| Done | Command | Opcode | Danger | DR1 | Via | Record | Notes |
|---|---|---|---|---|---|---|---|
| [ ] | BUS_STATE | 0x34 | 1 | open | C | outcome, bytes | Layout unknown |
| [ ] | REMOTE_DEBUG | 0x3B | 0 | open | C | outcome, bytes | Effect unverified |
| [ ] | GMLAN_TIMING_READ | 0x3E | 1 | open | C | outcome, bytes | GM-LAN only |
| [ ] | READ_GPIO | 0x09 | 0 | REJ 01 | C | outcome, bytes | Session B |
| [ ] | READ_REGISTER | 0x48 | 0 | REJ 01 | C | outcome | Session B; no address guessing |

### Out of tier: optional probe, not part of the sweep

Skipping it is fine. Never follow it with any other bootloader command.

| Done | Command | Opcode | Danger | DR1 | Via | Record | Notes |
|---|---|---|---|---|---|---|---|
| [ ] | BOOTLOAD_STATUS | 0x1D | 2 | open | C | outcome, bytes | Bootloader set is parked |

### Tier 2: state change, confirm each

| Done | Command | Opcode | Danger | DR1 | Via | Record | Notes |
|---|---|---|---|---|---|---|---|
| [ ] | UNLOCK_DOORS | 0x0C | 5 | OK | G | reply, doors | |
| [ ] | SILENT_UNLOCK | 0x26 | 5 | OK | G | reply, doors | |
| [ ] | LOCK_DOORS | 0x0B | 5 | silent | G | reply, doors, state | Arms; app confirms |
| [ ] | SILENT_LOCK | 0x25 | 5 | silent | G | reply, doors, state | Arms; app confirms |
| [ ] | CHANGE_MODE | 0x05 | 4 | OK | G | mode before/after | Note return path |
| [ ] | BUMP_TEST | 0x30 | 4 | REJ 03 | G | reply, pushes | Needs Installer mode |
| [ ] | VEHICLE_CONTROL | 0x18 | 5 | `02`: REJ 03 | G | reply, physical result | Named tests only; never `02` |
| [ ] | REMOTE_LEARN | 0x35 | 4 | open | G | reply, pushes | Stop immediately |
| [ ] | REMOTE_TEST_MODE | 0x3A | 4 | open | G | reply, pushes | Stop after |
| [ ] | SNOW_MODE | 0x47 | 4 | REJ 01 | G | reply, advertisement | Session B; no known cancel |
| [ ] | DISCONNECT_BT | 0x2D | 4 | open | - | link behavior | App's Disconnect button |

### Tier 3: DO NOT FIRE

| Command | Opcode | Profile | Danger | DR1 | Why |
|---|---|---|---|---|---|
| WRITE_ALL_SETTINGS | 0x03 | DESTRUCTIVE | 8 | open | Overwrites every setting |
| WRITE_SPECIFIC_SETTING | 0x04 | STATE_CHANGE (stricter here) | 4 | REJ 04 | Write; no recovered sender |
| START_CAN_FILE_DOWNLOAD | 0x06 | DESTRUCTIVE | 9 | open | Begins CAN file write |
| CAN_FILE_CHUNK | 0x07 | DESTRUCTIVE | 9 | open | Partial write leaves bad config |
| CAN_FILE_DOWNLOAD_COMPLETE | 0x08 | DESTRUCTIVE | 9 | open | Finalizes CAN file write |
| CONFIGURE_GPIO | 0x0A | STATE_CHANGE (stricter) | 4 | open | Can misdrive outputs |
| CAN_LEARN_MODE | 0x15 | STATE_CHANGE (stricter) | 5 | open | No recovered payload or exit |
| CAN_BAUD_FILE | 0x16 | DESTRUCTIVE | 9 | open | Sets CAN baud file |
| RESET_TO_DEFAULT | 0x17 | DESTRUCTIVE | 8 | open | Factory reset |
| BOOTLOAD_ENTER | 0x19 | DESTRUCTIVE | 10 | open | Can brick |
| BOOTLOAD_START | 0x1A | DESTRUCTIVE | 10 | open | Can brick |
| BOOTLOAD_CHUNK | 0x1B | DESTRUCTIVE | 10 | open | Can brick |
| BOOTLOAD_COMPLETE | 0x1C | DESTRUCTIVE | 10 | open | Can brick |
| CLEAR_VIOLATIONS | 0x20 | STATE_CHANGE (stricter) | 5 | OK | Erases the log for good |
| WRITE_VIN | 0x24 | STATE_CHANGE (stricter) | 5 | open | Re-provisions identity |
| WRITE_VIOLATION_INHIBIT | 0x29 | STATE_CHANGE (stricter) | 4 | open | Replaces whole mask; can disable triggers |
| LEARN_DOORS | 0x2B | STATE_CHANGE (stricter) | 5 | open | Installer door-learn step, not a read; one tap |
| LOW_POWER_OR_REPAIR_MODE | 0x2E | STATE_CHANGE (stricter) | 4 | open | No payload or exit known |
| SET_TILT_SENSITIVITY | 0x31 | STATE_CHANGE (stricter) | 4 | open | Value encoding unknown |
| DOOR_CHANGE | 0x33 | STATE_CHANGE (stricter) | 5 | open | No caller; effect unknown |
| CLEAR_REMOTES | 0x38 | DESTRUCTIVE | 8 | open | Erases all paired fobs |
| BOOTLOAD_ENTER_PIC2 | 0x3D | DESTRUCTIVE | 9 | open | Second-MCU bootloader |
| GMLAN_TIMING_WRITE | 0x3F | STATE_CHANGE (stricter) | 6 | open | Wrong value can break bus comms |
| RESET_UNIT | 0x42 | DESTRUCTIVE | 8 | open | Reboots the unit |
| SECURE_ARM | 0x44 | STATE_CHANGE (stricter) | 4 | REJ 01 | No caller; may immobilize, unknown |
| SECURE_DISARM | 0x45 | STATE_CHANGE (stricter) | 4 | REJ 01 | No caller; effect unknown |
| ELITE_MODE | 0x49 | STATE_CHANGE (stricter) | 4 | REJ 01 | No caller; effect unknown |
| CAN_FILE_DELETE | 0x4A | DESTRUCTIVE | 9 | open | Deletes the loaded CAN file |
| ALARM_TRIGGER | 0x4B | STATE_CHANGE (stricter) | 5 | REJ 01 | Siren; not offered in console |
| SET_MOVEMENT_SENSITIVITY | 0x4C | STATE_CHANGE (stricter) | 4 | open | Value encoding unknown |
| SET_SECURE_KEY | 0x4E | DESTRUCTIVE | 8 | open | Can lock you out |
| PROVIDE_AUTH | 0x0F | STATE_CHANGE (stricter) | 4 | REJ 01 | Automatic in the handshake only |

### Never sent: record only if the unit emits them

`ACK_OK` 0x00, `VEHICLE_EVENT` 0x0D, `REQUEST_AUTH` 0x0E, `AUTH_SUCCESS` 0x10, `AUTH_FAILED` 0x11,
`REMOTE_LEARNT` 0x36, `REMOTE_LEARN_TIMEOUT` 0x37, `REMOTE_TEST_RECEIVED` 0x3C, `PIC2_READY` 0x43,
`CAN_MESSAGE` 0xFD, `NONE` 0xFE, `ACK_ERROR` 0xFF.

**If the unit emits one of these, what to record (2026-12-24 first-hand decode of the installer):**

- `VEHICLE_EVENT` 0x0D — record the source byte (`Data[0]`) and the full payload. DR1 rejects it `01`,
  so it fires only on a telematics-capable unit. The installer parses source **17**
  (`GPS_Position_Update`) as `lat = u32LE(Data[1..4]) / 1_000_000 − 90`,
  `lon = u32LE(Data[5..8]) / 1_000_000 − 180` — capture those 8 bytes to confirm the layout, then
  **redact the coordinates** before anything leaves the car. Sources 14–16 (GSM/GPS/server test) are
  name-only (no payload parse).
- `REMOTE_TEST_RECEIVED` 0x3C — payload-free. The app now recognises it and logs "Test remote
  detected"; record that it fired (nothing to decode). Pair with `REMOTE_TEST_MODE` in step 7.
- `REMOTE_LEARNT` 0x36 — the app decodes it and keeps the undecoded payload; capture the full frame so
  the payload can be read later.
