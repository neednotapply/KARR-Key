# M5Stick BLE research client — architecture plan

**Status:** build starting (stage 1, §11). This is a design for a small
standalone firmware that reproduces the authorized BLE research workflow
already implemented in `shared/protocol` + `shared/transport` + `android/ble`,
on an ESP32-class M5Stick, with buttons standing in for touch/mouse and the
built-in screen standing in for the phone/desktop UI.

**Confirmed target device: M5StickC Plus** (PlatformIO board
`m5stack-stickc-plus` — no hyphen between "stick" and "c"; confirmed during
the stage-1 build, see §11 note below). The board/library choices below
(`M5Unified`) still
keep a later move to StickC or StickC Plus2 a one-line `platformio.ini`
change — see §12 — but every concrete instruction in this plan now targets
the StickC Plus specifically.

Same scope and the same rule as the rest of this repository: authorized
research/testing only, no bundled universal keys, per-unit key material
supplied by the user.

## 1. Feasibility verdict

Yes, and it's a good fit. The wire protocol
([`QtProtocolCodec.kt`](../../shared/protocol/src/main/java/com/karr/key/protocol/QtProtocolCodec.kt))
is a hand-rolled framed packet with an additive checksum, and the legacy auth
([`DeviceAuthentication.kt`](../../shared/protocol/src/main/java/com/karr/key/protocol/DeviceAuthentication.kt))
is an 8-byte-challenge, djb2-style multiplicative hash — no TLS, no modern
crypto, no BLE 5 extended-advertising dependency. All of it fits comfortably
in a few hundred lines of C++ and a few KB of RAM. The only real work is
porting ~3 small Kotlin files byte-exactly and driving NimBLE's central-mode
API instead of Android's `BluetoothGatt`.

## 2. Which board, exactly

"M5Stick" covers boards with different chips. Only the first two work here:

| Board | Chip | BLE? | Notes |
|---|---|---|---|
| M5StickC / M5StickC Plus / M5StickC Plus2 | ESP32 (classic) | Yes | Target this. 2 buttons (A, B) + side power button, small TFT (0.96"–1.14"). |
| M5StickV | Kendryte K210 (RISC-V) | **No radio at all** | A vision/AI unit, not usable for this. |

To confirm which one is on the desk: the model name is printed on the back
label, or `pio device list` / the boot splash over USB-serial will show it.
Plan below assumes **M5StickC Plus / Plus2** (most common today) but the
library choice (`M5Unified`, see §3) makes the original M5StickC a one-line
`board =` change in `platformio.ini`, not a rewrite.

## 3. Toolchain

- **PlatformIO**, Arduino framework, board `m5stick-c` (classic) or
  `m5stack-stickc-plus` / `m5stack-stickc-plus2` (no hyphen before the model
  letter). `m5stack-stickc-plus` only exists in the official
  `platformio/platform-espressif32` release line as of `8.0.0` — pin
  `platform = espressif32@8.0.0` explicitly in `platformio.ini`, since some
  default PlatformIO installs resolve the bare `espressif32` platform to the
  community `pioarduino` fork, which doesn't (yet) ship this board's JSON.
- **[NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino)** for the BLE
  GATT **central** role (scan + connect + discover + write + notify). Much
  smaller flash/RAM footprint than the stock Bluedroid `BLEDevice` stack and
  the standard choice for ESP32 BLE-central sketches.
- **[M5Unified](https://github.com/m5stack/M5Unified)** for buttons/screen —
  one API that runs unmodified across StickC, StickC Plus, and StickC Plus2,
  so the hardware answer from §2 only changes the `board` line.
- `Preferences` (ESP32 NVS wrapper) for on-device key storage.

## 4. Module layout (mirrors the existing `shared/*` separation)

```text
src/firmware/m5stick/
  platformio.ini          -- [env:m5stick-c-plus] hardware env (stage 1)
  .gitignore               -- .pio/ and .vscode/ build/editor noise
  src/
    main.cpp              -- state machine glue + loop()
    protocol.h / .cpp      -- port of QtProtocolCodec + QtCommand + QtPacket
    auth.h / .cpp          -- port of DeviceAuthentication + KarrAuthenticationSession
    ble_client.h / .cpp    -- NimBLE central: scan filter, connect, GATT, notify, write
    key_store.h / .cpp     -- Preferences-backed per-unit key entry/storage
    ui.h / .cpp            -- M5Unified screen + 2-button menu
  lib/
    karr_protocol/         -- stage 2 moves protocol.*/auth.* here (see note below)
  test/
    test_protocol.cpp      -- PlatformIO Unity test, runs on [env:native]
```

This keeps the protocol/auth port framework-agnostic (plain, framework-free
C++ — no NimBLE or M5Unified types in `protocol.*`/`auth.*`), same reason
`shared/*` stays platform-free in the Kotlin tree (see
[`DEVELOPMENT.md`](../../../DEVELOPMENT.md) §Architecture) — it's what lets
`test_protocol.cpp` run as a native/host unit test instead of needing real
hardware to catch a framing or hash bug.

**Stage 2 build note:** `platformio.ini` as of stage 1 only defines the
`m5stick-c-plus` hardware environment, and PlatformIO's test runner doesn't
build `src/` into unit tests by default. Stage 2 should either add
`[env:native]` with `platform = native` and move `protocol.*`/`auth.*` into
`lib/karr_protocol/` (so both the hardware env and the native test env can
link it), or set `test_build_src = true` for a simpler same-tree layout.
Decide which before writing the stage 2 files, not after, since moving
`protocol.h`/`auth.h` later would also move everything that already
`#include`s them.

## 5. Protocol port — byte-for-byte

### Packet framing (`ProtocolMode.ORIGINAL`, marker `0xAA`)

Only the legacy `0xAA` mode is needed — Customer and Installer apps (and this
project's intended use) never use `0xBB`/`0x55`. Port of
`QtProtocolCodec.generateOriginal` / `parseOriginal`:

```c
// [0xAA][lenHi][lenLo][cmd][payload...][checksum]
// length = payload.size + 1 (covers cmd byte, not checksum)
// checksum = byte such that sum(bytes[1..end)) mod 256 == 0
```

### Legacy auth response (`LegacyDeviceAuthenticator`)

```c
// response: 32 bytes, 16 iterations, index 0..15
// hash(uint32) starts as:
//   key[index]                                         if mode != CUSTOMER-purpose
//   serial[7]/[8]/[9] (ASCII code)                      if purpose==CUSTOMER and index==3/6/9
//   key[index]                                          otherwise (CUSTOMER, other indices)
// then for each of the 8 challenge bytes: hash = hash*33 + challengeByte  (uint32 wraparound)
// response[index*2]   = hash & 0xff
// response[index*2+1] = (hash >> 8) & 0xff
```

`mode.keyPurpose` is CUSTOMER only for `USER`/`VALET` modes; everything else
(INSTALLER/DEALER/NO_SALE/BCA/BOOTLOAD/UNCONFIGURED) is the DEALER-purpose
key and uses the key bytes unconditionally (no serial substitution) — port
`KarrDeviceMode.keyPurpose` as a small lookup table.

### Known-answer test (carry over, don't re-derive)

[`DeviceAuthenticationTest.kt`](../../shared/protocol/src/test/java/com/karr/key/protocol/DeviceAuthenticationTest.kt)
already has an independently-verified vector — use it as `test_protocol.cpp`'s
first test so the C port is checked against the same ground truth as the
Android/desktop apps, not re-derived from reading the algorithm twice:

```text
key      = 00 01 02 03 04 05 06 07 08 09 0A 0B 0C 0D 0E 0F
serial   = "DR 12345678"
mode     = DEALER (key used unconditionally, no serial substitution)
challenge= 00 01 02 03 04 05 06 07
response = 1C 1F 1D 90 1E 01 1F 72 20 E3 21 54 22 C5 23 36
           24 A7 25 18 26 89 27 FA 28 6B 29 DC 2A 4D 2B BE
```

Pull the matching USER/CUSTOMER-mode vector from the same test file for a
second case that exercises the serial-substitution branch.

### Auth session state machine (`KarrAuthenticationSession`)

A tiny explicit state enum is enough (no coroutines needed):
`IDLE → (REQUEST_AUTH rx) → AWAITING_MODE (tx READ_MODE) → (READ_MODE rx,
compute response) → AWAITING_RESULT (tx PROVIDE_AUTH) → (AUTH_SUCCESS rx) →
READY`, with `AUTH_FAILED` or a timeout dropping back to `IDLE`/disconnect.
This is the same shape as `KarrAuthenticationSession.onPacket`, just driven
from NimBLE's notify callback instead of a Kotlin `Flow`.

### Commands (`QtCommand.kt`)

Port the enum as a C `enum`/`#define` table — only need the handful actually
used by v1 (§8), not all 70+ entries.

## 6. BLE central flow

GATT identifiers (from
[`BleModels.kt`](../../shared/transport/src/main/java/com/karr/key/ble/BleModels.kt)),
unchanged:

```text
Service        49535343-FE7D-4AE5-8FA9-9FAFD205E455   (Microchip transparent UART)
Characteristic 49535343-1E4D-4BD9-BA61-23C647249616   (write + notify, same characteristic)
CCCD           00002902-0000-1000-8000-00805F9B34FB   (standard, NimBLE handles this for you)
```

Flow, using `NimBLEScan` / `NimBLEClient`:

1. **Scan** with a lightweight filter mirroring
   [`CompatibleKarrDevice.classify`](../../shared/transport/src/main/java/com/karr/key/ble/CompatibleKarrDevice.kt):
   advertised name starts with `"DR "` / `"QT "` (case-insensitive), **or**
   advertised service UUID matches the UART service above. Don't try to port
   the full manufacturer-data dealer-frame decoding for v1 — that's a
   nice-to-have, not required to connect.
2. Show matches on screen as a scrollable list (name + RSSI); button A
   cycles, button B selects.
3. **Connect**, discover the UART service/characteristic, subscribe to
   notifications (NimBLE: `subscribe()` on the characteristic).
4. Wait for the unit's unsolicited `REQUEST_AUTH` notification → drive the
   auth state machine from §5 → `READY`.
5. On `READY`, show the command menu (§8). On disconnect at any point, show
   the reason and drop back to the scan list (no auto-reconnect in v1 — see
   §10).

## 7. Key provisioning

Never hardcoded, never bundled — same principle as `DeviceKeyProvisioning` in
the Kotlin tree. On first boot (or via a menu item), the firmware reads a
32-hex-character (16-byte) key typed over the USB-serial console and a
customer/dealer purpose tag, and stores it with the `Preferences` library
(ESP32 NVS) keyed by the normalized unit serial — not the raw typed string,
since NVS keys are capped at 15 characters and a serial like `"DR 12345678"`
leaves little room to also encode the purpose tag in the key name. Nothing
is logged back over serial after entry, and the value never appears in
source or in a committed file. Add a compile-time-removable logging macro
before this stage, not after, so it's structurally easy to keep the key
entry path off of it rather than relying on remembering not to add a stray
`Serial.println` near the key bytes.

**Caveat to flag to the user, not silently work around:** `Preferences`/NVS
is unencrypted by default on a classic ESP32 — anyone with physical USB
access to the device can read the flash back out with `esptool
read_flash` and recover a stored key. ESP32 flash encryption fixes this but
permanently burns eFuses (irreversible, and affects re-flashing workflow).
Decide with the user before stage 7 whether that trade-off is worth it, or
whether "don't leave the device somewhere it can be taken and dumped" is an
acceptable accepted risk for a research tool.

## 8. v1 command catalog (curated, not the full 70+ command set)

Deliberately small for a 2-button device — a short, flat menu, not
`RecoveredWorkflowCatalog`'s full role/feature matrix. Reads first, mutating
commands behind an explicit confirm step (§9):

| Label | Command | Payload | Kind |
|---|---|---|---|
| Read unit state | `READ_STATE` (33) | — | read |
| Read unit mode | `READ_MODE` (34) | — | read |
| Read firmware version | `READ_FIRMWARE_VERSION` (30) | — | read |
| Read vehicle battery | `READ_VEHICLE_BATTERY_VOLTAGE` (44) | — | read |
| Read stored VIN | `READ_VIN` (35) | — | read |
| Read unit serial | `READ_SERIAL` (39) | — | read |
| Lock and arm | `LOCK_DOORS` (11) | `00` | **mutating** |
| Unlock and disarm | `UNLOCK_DOORS` (12) | `00` | **mutating** |

Response bytes that aren't obviously text are shown as hex on screen — no
attempt at v1 to replicate `QtResponseDecoder`'s full structured decoding;
that's a good phase-2 addition once the basics are proven on real hardware.

## 9. UI / button mapping

Small screen, two buttons, so the design has to be unambiguous:

- **Button A** (short press): move selection down the current list (scan
  results, or command menu), wrapping at the end.
- **Button B** (short press): select / advance.
  - On a **read** command: send immediately, show the response.
  - On a **mutating** command: go to a confirm screen ("Lock and arm? B=yes
    A=cancel") — requires a second explicit B press. No mutating command
    fires on a single button press.
- **Button B** (long press, ~700ms): back — cancel a confirm screen, or
  disconnect and return to the scan list.
- **Power button double-press**: existing M5 firmware-level power toggle;
  left alone.

Screen states: `Idle/Scan → Connecting → Authenticating → Ready/Menu →
Sending → Response → (back to Menu)`, each with a one-line status string at
the top, matching the spirit of `BleSessionState` in the Kotlin tree without
porting its full reconnect/diagnostics surface.

## 10. Explicitly out of scope for v1 (note, don't build yet)

- `0xBB` counter-mode and `0x55` AES-encrypted packets (Dealer-only paths) —
  the legacy `0xAA` mode covers the Customer/Installer workflows this device
  is sized for.
- Auto-reconnect / `ReconnectPolicy` — a dropped connection just returns to
  the scan screen; re-select the unit.
- Map, operation journal, role system, Android-Auto-style surfaces — none of
  that applies to a standalone hardware key fob.
- Full `QtResponseDecoder` structured parsing of `READ_STATE`/`READ_MODE` —
  v1 shows hex; decode the specific fields once hardware testing confirms the
  byte layout on the unit(s) available.

## 11. Build order (so implementation can land in reviewable stages)

1. Skeleton: PlatformIO project boots, M5Unified shows a static screen,
   buttons log to serial. No BLE yet.
2. Protocol/auth port + `test_protocol.cpp` passing the known-answer vector
   from §5, run with `pio test` (native, no hardware needed for this step).
3. BLE scan + classify + scrollable list on screen (no connect yet).
4. Connect + GATT discovery + notify subscription + raw auth handshake,
   verified against one real unit with a provisioned key.
5. Read-command menu wired to §8's read rows, hex display of the response.
6. Mutating commands with the two-press confirm flow from §9.
7. Key-provisioning serial command (§7) — move it earlier if testing needs
   it sooner than step 4.

## 11a. Stage 1 status

Built, reviewed, and fixed up. `pio run` passes (SUCCESS, RAM 8.6% / Flash
35.8% used), with `build_src_flags = -Wall -Wextra` now in `platformio.ini`
itself (verified clean against just `src/`, not the framework/library
code) rather than only passed by hand during the original build. Skeleton
(`main.cpp`, `ui.h/.cpp`) plus stage 2–4/7 stub headers (`protocol.h`,
`auth.h`, `ble_client.h`, `key_store.h`) are in `src/firmware/m5stick/`.
Libraries pinned to exact versions: `M5Unified@0.3.0`,
`NimBLE-Arduino@2.5.2` (in `lib_deps`, not yet `#include`d — stage 3/4 wires
it in). `.pio/`/`.vscode/` are gitignored.

A review caught a real bug in the first draft: `wasReleaseFor(700)` alone
left a 500-699ms button hold uncategorized, because M5Unified's own
internal hold threshold defaults to 500ms independently of that check.
Fixed by calling `M5.BtnB.setHoldThresh(kLongPressMs)` in `Ui::begin()` and
switching the long/short distinction to the library's own
`wasReleasedAfterHold()` / `wasClicked()` pair, which are mutually
exclusive by construction — confirmed by reading `Button_Class.inl`'s
actual state machine, not just taking the review's word for it. Rebuilt
clean after the fix.

**On-device verification: done.** Flashed to the real M5StickC Plus (COM8,
chip ESP32-PICO-D4). Note: the default upload speed (460800) failed with
"Unable to verify flash chip connection" on this USB-serial setup — a
common bridge-reliability issue, not a board fault, since the initial
handshake/chip-ID always succeeded; `upload_speed = 115200` in
`platformio.ini` flashes reliably. With a serial monitor attached, a real
A press/release, a real short B press/release, and a real B long-press
each logged correctly and distinctly (no double-fire, no dead zone) —
confirming the `setHoldThresh`/`wasReleasedAfterHold` fix above holds on
actual hardware, not just in the source-level review.

## 11b. Stage 2 status

Built and Opus-reviewed; verdict is **byte-exact and correct**, no
correctness bugs. `protocol.h`/`protocol.cpp` and `auth.h`/`auth.cpp` now
live in `lib/karr_protocol/` (moved out of the stage-1 `src/` stubs, per
§4's stage-2 build note), ported from `QtProtocolCodec.kt`/`QtPacket.kt`/
`QtCommand.kt` (ORIGINAL/0xAA framing only) and `DeviceAuthentication.kt`/
`KarrAuthenticationSession.kt` (legacy challenge/response + the auth state
machine). `test/test_protocol.cpp` is an 11-case native Unity suite —
checksum/framing known-answer vectors, both `LegacyDeviceAuthenticator`
known-answer vectors (dealer, and customer with the serial-substitution
branch), and state-machine happy/failure paths — all 11 passing under
`pio test -e native`. The review didn't just trust the tests: it
hand-traced the dealer vector and the customer serial-substitution vector
(index 3) through the C++ by hand, including the point where intermediate
sums exceed 2^32, to confirm `uint32_t` wraparound reproduces Kotlin's
`UInt` wraparound rather than the test and the implementation sharing the
same bug. `pio run -e m5stick-c-plus` still builds clean with the new
library linked in (added a `karr_protocol` line to that env's `lib_deps`,
needed because PlatformIO's chain-mode LDF won't otherwise compile a
`lib/` library that nothing `#include`s yet — `main.cpp` still doesn't,
intentionally; that's stage 3/4's job).

Two documentation gaps from the review, now closed by this paragraph and
the note below: `pio test -e native` needs a host C/C++ toolchain (gcc/g++)
on PATH — PlatformIO's `native` platform doesn't bundle one on Windows;
this was run against a pre-installed MSYS2 mingw64 toolchain
(`C:\msys64\mingw64\bin`), and whoever next runs it on a different machine
needs an equivalent toolchain reachable. Separately: `auth.h`'s
`hasUnitModel_`/raw-byte storage is a deliberate stage-2 simplification —
Kotlin's `KarrUnitModel.fromTypeByte` can report "unrecognized model" for
an unexpected byte, but `KarrUnitModel` itself is out of scope until a
later stage, so the C++ side currently just holds the raw byte rather than
validating it. Stage 3/4 should port `fromTypeByte`'s validation when
`KarrUnitModel` is ported, not assume every observed byte is already a
known model id.

## 11c. Stage 3 status

Built, Opus-reviewed, fixed, and reverified (23/23 native tests, clean
hardware build). The review found real bugs this time, unlike stages 1-2's
clean passes — all fixed:

- **(HIGH)** `ble_client.cpp`'s scan was using NimBLE-Arduino's default
  duplicate filter, which only called the result callback roughly once per
  address — so "update RSSI/name on repeat sightings" almost never ran.
  Fixed with `setScanCallbacks(&g_scanCallbacks, /*wantDuplicates=*/true)`.
- **(HIGH)** NimBLE's own internal scan-result cache defaults to unlimited
  and is only cleared when a scan *ends* — since this scan runs
  indefinitely, every advertisement seen (not just candidates) would have
  accumulated there forever. Fixed with `g_scan->setMaxResults(0)`, which
  (confirmed directly from `NimBLEScan.cpp`, not just the review's word for
  it) erases each device from that cache right after its callback fires.
- **(MEDIUM)** `ble_classify.cpp`'s name check was a single case-insensitive
  "DR "/"QT " prefix test — looser than the real `CompatibleKarrDevice.kt`,
  which case-sensitively prefix-matches the ORIGINAL-case name and
  separately, case-insensitively, checks the exact serial shape (`DR`/`QT`
  + space + 7-8 hex digits). The merged version would have wrongly matched
  look-alikes like "Dr Pepper Speaker". Fixed to reproduce both checks
  separately; added `test_case_mangled_lookalike_does_not_match` and
  `test_short_name_without_space_does_not_match`.
- **(MEDIUM)** `ui.cpp` tracked the list selection as a plain index, but
  `g_candidates` is a freshly RSSI-sorted snapshot taken on every poll —
  candidates can reorder between polls, so a fixed index could silently
  point at a different device than the one highlighted when pressed. Fixed
  by tracking the selected candidate's MAC address and resolving it back to
  an index each time; matters for stage 4, where B will mean "connect."
- **(LOW-MEDIUM)** The candidate-map lock was a `portMUX_TYPE` spinlock
  (disables interrupts) guarding heap-allocating operations (map/string/
  vector growth) — safe in principle since both callers are task context,
  but exactly the pattern ESP-IDF's own docs warn against. Switched to a
  FreeRTOS mutex (`SemaphoreHandle_t`), the correct primitive for two tasks
  sharing a heap-allocating critical section.
- **(LOW)** Display row format `"%-18s"` padded but didn't truncate a long
  name, which M5GFX would wrap rather than clip. Fixed to `"%-18.18s"`.
- **(LOW)** Re-parsed the UART service UUID on every single advertisement
  seen, not just candidates. Cached as a function-local `static const`
  (first attempt hit a classic C++ "most vexing parse" — parenthesized
  direct-init read as a function declaration — fixed with brace-init).
  Also fixed stale `platformio.ini` comments the review caught (naming old
  test-file paths, an outdated "stage 1 only" header line).

**On-device verification: done.** Flashing initially failed at the esptool
bootloader handshake itself ("No serial data received", confirmed
independently of the stage-2 builder's identical result) — a different
failure mode than stage 1's "verify flash chip connection" glitch, and one
retrying from this side couldn't fix. Resolved by power-cycling the
device; flashed clean afterward. With a serial monitor attached: button
presses (A and B) logged correctly after BLE init, confirming the scan
stack didn't hang or crash the firmware, and the user confirmed the
on-screen display read exactly "KARR scan (0 found)" / "Scanning..." --
the live header and empty-list fallback rendering as designed. No real
KARR unit was nearby to exercise an actual candidate match, so the
classify-and-list-a-real-device path remains unverified on hardware
(only via the native `ble_classify` unit tests); that's expected and not
a gap this stage can close without one.

## 11d. Stage 4 status

Built, independently Opus-reviewed, fixed, and reverified (49/49 native
tests, clean hardware build, live-on-hardware confirmation of the security
fix below). Connect + GATT discovery + notify subscription + the real auth
handshake are wired in (`src/ble_client.h/.cpp`, extended from stage 3),
driving the already-tested `lib/karr_protocol` auth session over real BLE
traffic. Minimal key provisioning (PLAN.md section 7, pulled forward by
explicit user decision, since stage 4 is the first point a real key is
needed to test anything) landed as `src/key_store_naming.*` (framework-free,
natively tested), `src/key_store.*` (Preferences/NVS-backed), and
`src/key_command.*` (non-blocking serial `KEY <serial> <CUSTOMER|DEALER>
<32-hex-chars>` command).

**This stage had two review rounds, not one** — worth recording plainly:
the builder ran its own internal review first (per this project's
model-routing habit) and fixed a HIGH finding it caught itself (a
misordered `KEY` command could echo key bytes back over serial). Good
practice, but not a substitute for an independent check: a second, separate
review of the actual landed code found that fix was incomplete. The
blocklist it added only rejected a single token that was >=16 chars of
pure hex -- which missed (confirmed by actually running the parser, not
hypothesized):
- A key disguised with separators inside one token: `0x`-prefixed,
  colon-grouped (MAC-style), or dash-grouped (UUID-style) -- each one
  failed `isxdigit()` on the separator character, so the blocklist's
  all-hex check never even fired.
- A key split across several short tokens (e.g. one 2-hex-char token per
  byte) -- every individual token was far under the 16-char threshold,
  even though together they were the whole key.
- The root cause behind that last case: the parser let the "serial" field
  absorb an *unbounded* number of tokens, so a line with an extra,
  misplaced purpose+key pair in the middle (the realistic shape of
  "two commands got concatenated onto one line") had its entire middle
  section -- a real key, broken into byte tokens -- accepted as "the
  serial" and then echoed verbatim in the success confirmation.

Fixed with two independent, jointly-applied changes (neither alone would
have been enough): the serial field is now capped to the 1-2 tokens a real
serial can ever occupy (closing the multi-token bypass structurally,
not via a blocklist), and the per-token hex-fragment check now strips
common disguise separators/prefixes before judging a token suspicious,
with its threshold tightened from 16 to 14 (the longest a real single-token
serial -- the dealer base32 format -- can ever be is 13, so 14 is the
tightest bound that still can't false-positive on a real serial). As a
third, independent layer: the success confirmation itself no longer prints
the parsed serial at all, even though it had just been validated -- it
prints the derived, 15-character-capped NVS entry name instead, so the
confirmation can't leak the full key even in a hypothetical future parser
bug. All of this is now covered by regression tests built directly from
the review's confirmed bypasses (not the parser's own idea of what
"malformed" looks like), including boundary tests at the new 13/14-char
threshold. **Verified live against the real fixed firmware, not just
natively**: all five bypass lines, sent over actual serial to the real
M5StickC Plus, were rejected with zero leakage in any response, while a
legitimate `KEY` command still stored correctly and confirmed with only
the bounded NVS entry name.

The same independent review found and this was also fixed: a disconnect
that happened to land during GATT service/characteristic discovery or
subscription was being reported as a generic "not found"/"subscribe
failed" instead of the real "Disconnected: ..." reason (PLAN.md section 6
item 5 asks to "show the reason" on any disconnect) -- `g_disconnectPending`
is now checked first at those failure points too. A `setConnectRetries(0)`
comment whose "~3x timeout" rationale was imprecise (the real trade-off is
giving up a retry on a *transient* connection-establishment failure, not
protecting against an absent peer, which was never affected by retries
either way) was corrected to describe the actual trade-off rather than
removed or changed in behavior.

Explicitly NOT changed, with reasons recorded rather than silently
deferred: the auth-wiring correctness, NimBLE client lifecycle (the
atomic `g_client` identity check, the documented-incomplete 5ms
use-after-free mitigation), and write-path/MTU concerns were all reviewed
and found sound or acceptably narrow for this firmware's actual usage
pattern (single connection attempt at a time, user-paced) -- see the
review's own findings 4/5/9/11/12 for the reasoning; revisit only if real
hardware testing (below) surfaces a problem that points back at one of
them.

**On-device verification: partial, by design.** No real KARR unit was in
BLE range during this stage (the user has one, but it wasn't reachable
from where the development machine is tethered via USB) -- the
connect-through-auth sequence against a real unit, and physical
button-press testing of the new Connecting/Discovering/Subscribing/
Authenticating/Ready screens and the long-B cancel gesture, remain
unverified until the device can be taken to one. What WAS verified live on
the real hardware: clean boot, the stage-3 scan/list behavior still
working, and -- the one piece that mattered most to verify before moving
on -- the `KEY` command's security fix, exercised with the actual
confirmed-bypass inputs over real serial, not just in the native test
suite.

## 11e. Stage 5 status

Built, independently Opus-reviewed, fixed, and reverified (52/52 native
tests, clean hardware build, confirmed clean boot on real hardware).
`Ready` becomes a scrollable six-row menu of PLAN.md section 8's read
commands (`src/ui.cpp`'s `CommandMenu`/`Response` states), backed by a new
`BleClient::sendCommand()` (`src/ble_client.h/.cpp`) that writes a command
over the already-authenticated connection and waits for its response.

**The one functional bug this review found mattered more than usual**: the
first draft's response-matching rule was independently invented rather
than checked against the real app, and would likely have rejected a real
unit's valid replies. It treated any recognized-but-different response
code as a hard error -- reasoning that was defensible in isolation but
wrong once compared against `BleCommandExchange.sendAndAwait()` (the
actual Kotlin client this firmware mirrors), which accepts three outcomes:
the expected code, `ACK_ERROR`, and `ACK_OK` (a generic acknowledgement).
Fixed to match exactly: `ACK_OK` is now also a success
(`CommandResult::wasGenericAck`), `ACK_ERROR` decodes its payload byte via
a newly-ported `QtErrorCode` (`lib/karr_protocol/protocol.h`, natively
tested) for a specific message instead of a bare "error", and any other
recognized code is skipped rather than failing the whole request --
matching the real client's own tolerance instead of a stricter
home-grown rule.

Also fixed from the same review: a documented (not silently papered over)
best-effort mitigation for a late reply to a timed-out previous command
being misread as the new command's answer (this protocol has no sequence
number, so this can reduce but never eliminate that ambiguity); a
`CommandResult::disconnected` flag so the UI's disconnect-vs-failure
routing checks the authoritative signal directly instead of a
race-prone `isConnected()` re-check; a response-screen header now
showing the byte count and a "+K more" indicator when a response is too
long to fit, rather than silently truncating with no sign anything was
cut; ASCII rendering for an all-printable response (VIN/serial/firmware
version) instead of always showing hex, which PLAN.md section 8's own
wording ("bytes that aren't obviously text are shown as hex") implies but
the first draft didn't do; and input on the command menu is now ignored
while a failure acknowledgment is showing (long-B "back" stays live, so
the user is never stuck) -- harmless today since every row is a read, but
exactly the gate stage 6's mutating commands will need, put in place now
rather than after.

**On-device verification: partial, same gap as stages 4-5.** No real KARR
unit was in range to exercise the six commands end-to-end, or to visually
confirm the CommandMenu/Response screens and button handling -- confirmed
instead: clean boot (full ROM-to-firmware cycle captured over serial after
a hardware reset), the native test suite, and a clean compiler build.

## 11g. Real-hardware correction: key storage was never keyed by serial

The first real end-to-end test against the user's actual KARR unit failed
authentication outright ("the local challenge response could not be
generated"). Root cause, found by reading the real app's own storage
implementation (`shared/persistence/.../EncryptedDeviceKeyStore.kt`)
rather than guessing from the interface signature it implements: the real
app provisions exactly one Customer key and one Dealer key, **globally**
-- `DeviceKeyProvider.keyForUnit(serial, purpose)`'s `serial` parameter is
only ever checked for non-blank, never used to select among multiple
stored keys. This firmware's stage-4 `KeyStore` had keyed storage by
`(normalized serial, purpose)` instead -- a faithful-looking port of the
interface's parameter list that was wrong about what the real
implementation behind it actually does with that parameter. No key the
user could have typed would ever have satisfied a lookup the real app
never performs, which is exactly what the failure was.

Fixed to match `EncryptedDeviceKeyStore.kt` exactly: `KeyStore::store()`/
`lookup()` now take only a `DeviceKeyPurpose`, no serial (`src/key_store.h/
.cpp`, `src/key_store_naming.h/.cpp`). The `KEY` serial command simplified
to `KEY <CUSTOMER|DEALER> <hex>` -- no serial argument exists any more,
which also means the entire "does this token look like smuggled key
material" heuristic stage 4's review had to add is now unnecessary and
was removed: with no serial field for a key to hide inside, that attack
surface is gone by construction, not patched over again. (The unit's
advertised serial is still used, correctly and unchanged, for
`legacyAnswerChallenge()`'s CUSTOMER-purpose response substitution --
that is a different mechanism from key storage and was never the bug.)

Also added, since the user's actual key material came as a JSON file in
the real app's own key-delivery format, not bare hex: a `KEYFILE <json>`
command accepting `{"Customer_Key": "...", "Dealer_Key": "..."}` (either
field optional, field names matched case/punctuation-insensitively,
ported from `ResearchKeyFile.kt`'s own matching rule) via a small,
deliberately narrow hand-written JSON-object scanner (`parseKeyFileCommand()`
in `key_store_naming.cpp`) -- not a general JSON library, since this
schema never needs one. Hex decoding (`parseLenientHex()`) mirrors the
real app's `ResearchKeyEncoding.parseLegacyHex()`: strips whitespace/`:`/
`-` separators, then requires exactly 32 hex characters, shared by both
the `KEY` and `KEYFILE` commands.

**`tools/provision_key.ps1`** (plus a double-click `tools/Provision
Key.bat` launcher) was added so provisioning never requires opening a
terminal or typing a command by hand: it auto-detects the device's COM
port (FTDI VID 0403:6001 -- note the PnP enumerator uses `+` between VID
and PID, not `&`, confirmed by reading the actual PNPDeviceID rather than
assuming USB's own convention), reads a local JSON key file, and sends it
over serial as a `KEYFILE` command. **Non-negotiable property, tested
explicitly**: the script never writes the key file's contents, or the
minified command built from it, to the screen, a log, or anywhere else --
only the firmware's own already-safe response is shown. Verified against
the real device with three real round trips: both keys, one key, and a
deliberately malformed key (confirmed rejected with no leakage in any
case) -- not just read for plausibility.

Two real implementation bugs were caught and fixed during that
verification, worth recording since they're exactly the kind of thing
that looks fine on paper: (1) a classic PowerShell gotcha -- a
single-element array returned from a function collapses back to a plain
scalar when the CALLER captures it into a variable, even though the
function itself wrapped its own return value in `@()`; the fix has to be
at the call site (`$found = @(Find-CandidatePorts)`), not just inside the
function -- without it, `$found[0]` silently indexed the first
*character* of the port name string instead of the port name itself. (2)
The response-reading loop's iteration budget was too tight against the
firmware's own continuous BLE-scan debug logging sharing the same serial
console, which could silently drop the second of two expected
confirmation lines; fixed by counting actual key-result lines seen
(stopping at 2, the most one `KEYFILE` line can ever produce) rather than
capping total lines read.

## 11f. Stage 6 status — build order complete

Built, independently Opus-reviewed, and reverified (52/52 native tests,
clean hardware build). **This is the last stage in the build order** —
the firmware now covers scan, classify, connect, authenticate, read, and
mutate, matching the Kotlin app's Customer/Installer workflows this
device was sized for (PLAN.md section 1).

Lock and arm / Unlock and disarm are added to the command menu as its 7th
and 8th rows (`src/ui.cpp`'s `kCommandMenu[]`, now with `mutating`/
`payload` fields), rendered with a distinct red color and `'!'` glyph that
survives both the selected and unselected states, so the risk is visible
in the list before a row is even pressed. `BleClient::sendCommand()`
(`src/ble_client.h/.cpp`) gained a payload parameter, threaded straight
through to `QtProtocolCodec::generateOriginal()` -- its response-matching
rules from stage 5 were deliberately left untouched, since they already
handle a mutating command's ack the same way the real app does.

**This was the highest-stakes stage in the project** -- these two
commands actually command a vehicle's doors -- so the review was told
explicitly to spend its effort on exactly one property, PLAN.md section
9's own guarantee: *"No mutating command fires on a single button
press."* Verdict: **holds, with multiple independent layers**, verified
by exhaustive trace rather than accepted on description:
- A mutating row's B-press only ever flips `g_state` to a new `Confirm`
  screen (`handleCommandMenuSelect()`'s own early `return`) -- it never
  calls `sendCommand()` itself.
- `handleConfirmSend()`, reachable only by a SEPARATE short-B press while
  already on the `Confirm` screen, is the only call site anywhere in the
  firmware that threads a mutating payload into `sendCommand()`.
- The state dispatch is a single `if`/`else-if` chain keyed on `g_state`,
  ticked once per `update()` call, so the same physical press that
  triggers the Confirm transition cannot also register as the Confirm
  screen's own first press within that same tick -- confirming requires a
  second, later button edge, not a re-read of the first one.
- Short-A (cancel) is checked before short-B (confirm) in the handler, so
  even a pathological single tick where both read as pressed resolves to
  "nothing sent," never the reverse.
- The menu index driving which row's payload gets sent is frozen between
  the Confirm transition and the confirm-send (short-A/long-B on Confirm
  cancel, neither moves the selection) -- confirming Lock cannot send
  Unlock.
- Byte-level trace confirmed the actual wire frames match PLAN.md's table
  exactly: `AA 00 02 0B 00 F3` (Lock and arm), `AA 00 02 0C 00 F2` (Unlock
  and disarm).

One documentation-only follow-up from the review, applied: a comment on
`handleSendCommand()` (the READ-only call path) flagging that it only
stays safe for mutating rows because `handleCommandMenuSelect()`'s guard
keeps them from ever reaching it -- a landmine note for whoever touches
that guard later, not a bug today.

**On-device verification: partial, same gap as stages 4-6.** No real KARR
unit was in range to exercise an actual two-press lock/unlock round trip,
or to visually confirm the Confirm screen and the mutating rows' color
marker on the physical display. Confirmed instead: a clean full boot
cycle captured over serial after a hardware reset, the native test suite,
and a clean compiler build with zero warnings in every touched file.
**Next real step for this project is on-hardware validation against the
user's actual KARR unit** -- everything buildable and reviewable without
one has now been built and reviewed.

## 11h. Real-hardware validated, then UX revised

**The first real end-to-end test against the user's actual KARR unit
succeeded** (after the key-storage fix in section 11g). With that
confirmed, three UX changes followed from using the real device
hands-on:

- **A/B button roles swapped**, end to end -- every `M5.BtnA`/`BtnB` call,
  every raw press/release log line, and every on-screen hint (`ui.h`/
  `ui.cpp`). An independent review caught a real bug in the first pass:
  three menu labels ("Read unit state"/"mode"/"serial") were truncated to
  an identical "Read unit " under an initial too-narrow column width,
  making them indistinguishable on screen -- fixed by widening that
  field. Verified both a correct swap and the width fix by reading the
  actual code, not by description.
- **Display rotated from landscape (1, 240x135) to portrait.** The first
  guess (rotation 2) turned out wrong by the user's own stated
  requirement ("the large button should be at the bottom") -- corrected
  to rotation 0 after reading `M5GFX.cpp`'s actual `Panel_M5StickCPlus`
  config directly: `panel_width=135`/`panel_height=240` is declared as
  the panel's NATIVE, unrotated configuration, meaning rotation 0 (not 2)
  is the orientation M5Stack itself designed this form factor to be held
  in, matching the user's request without needing to guess a second
  time. Every width-dependent layout constant (scan-list name field,
  command-menu label field, `kHexBytesPerLine`) was retuned for the
  narrower 135px width; height-dependent ones were already derived live
  from `M5.Display.height()`, not hardcoded.
- **Project logo added as a boot splash**, held for a deliberate 1500ms
  before scanning starts (previously, static boot text was visible for
  only a few milliseconds before the first live render overwrote it).
  Embedded as raw PNG bytes (`src/assets/logo.h`/`.cpp`/`.png`) drawn via
  `M5.Display.drawPng()` -- verified directly against the installed
  M5GFX/LovyanGFX source rather than assumed, since the bundled `pngle`
  decoder meant no hand-packed bitmap format was needed at all. The
  asset itself went through two revisions on the user's direction: an
  initial crop to just the skull (reasoning the full tall/narrow source
  art wouldn't read legibly at this size) was replaced with the full
  skull-and-key artwork once the user clarified they wanted "the full
  key, with some black around it" -- the source's own narrow aspect
  ratio (~0.38) naturally provides that black margin once scaled to fit
  a portrait frame, which is why the full image works here after all.

**On-device verification: partial.** Flashed and confirmed a clean full
boot cycle (through the new splash delay) over serial after a hardware
reset. The rotation direction, button feel, and logo rendering still
need the user's own eyes on the physical screen -- that confirmation,
and a possible rotation flip to 2 if 0 turns out wrong despite the panel
config reasoning above, is the pending next step.

## 11i. Splash caption, flicker fix, and a boot-time scan gate

Three more user-driven revisions, built and independently reviewed:

- Splash caption changed to **"Karr Key"**.
- **Flicker fix**: every screen (`drawIdle`/`drawScanList`/`drawCommandMenu`/
  `drawConfirm`/`drawResponse`/`drawAckScreen`) now renders into an
  off-screen `M5Canvas` double-buffer, pushed to the panel in one
  `pushSprite()` call per frame, instead of drawing straight to
  `M5.Display` and visibly flashing black-then-redrawing on every
  periodic/forced redraw. The review verified the conversion is complete
  (no leftover direct-to-panel draw in the periodic path; the one-time
  boot splash correctly stays direct, since it isn't part of that path)
  and that `drawStatus()`'s special case (it pushes itself, since it's
  invoked synchronously from inside the blocking `connectAndAuthenticate()`
  call, outside the normal dispatch) still works now that it draws into
  the canvas too.
  - The review's one real finding: the original `createSprite()` failure
    path only logged a warning and otherwise continued -- harmless in the
    sense that a canvas with no buffer just silently no-ops every draw
    (verified against the real LGFX_Sprite source), but that left button
    handling running against a frozen, unresponsive screen with zero
    visual feedback -- including the Confirm screen's two-press flow,
    whose entire safety purpose depends on the user actually seeing what
    they're confirming. Fixed: a failed allocation now shows an explicit
    error directly on the panel and sets a flag that stops `update()`
    from processing ANY further input at all, rather than leaving the
    device silently "working" behind a dead screen.
- **Boot-time scan gate**: a new `ScreenState::Idle` screen ("Press A to
  scan") is now the initial state; `main.cpp`'s `setup()` no longer calls
  `BleClient::startScan()` itself, only `BleClient::begin()` (init only).
  Scanning now starts only once the user presses the button. The review
  confirmed this is genuinely boot-only: the existing disconnect-driven
  return-to-scanning paths (`handleBackToScan()`, an unprompted
  disconnect) are unchanged and still auto-resume scanning themselves,
  exactly as before.

**On-device verification: partial**, same pattern as every UX change so
far -- clean boot confirmed over serial (including after the
canvas-failure fix, with no allocation warning), native tests and build
clean. The flicker actually being gone, the caption rendering correctly,
and the Idle screen's prompt/button behavior all still need the user's
own eyes and hands on the physical device.

## 11j. Third button (BtnPWR) wired as a dedicated back control

The user asked for the device's unused third (power) button to be "back"
-- stopping the scan and navigating back in the menu. Confirmed from the
installed M5Unified source that `M5.BtnPWR` is fully supported on this
board (`M5Stick C/CPlus: BtnA,BtnB,BtnPWR`), auto-enabled by the existing
bare `M5.begin()`, with the identical `Button_Class` API as `BtnA`/`BtnB`.
Added as a SECOND way to trigger the same actions the existing long-A
back gesture already has on CommandMenu/Response/Confirm (not a
replacement), plus one genuinely new action: Scan -> stop the scan,
return to Idle.

The independent review found two real bugs in the first pass, both
fixed:
- The new Scan-screen PWR branch and the existing A/B branches were two
  separate `if`/`else-if` chains, so a single tick could fire both --
  most plausibly a PWR click the AXP192 power chip had been HOLDING
  since partway through a blocking connect attempt, surfacing on the next
  tick and racing whatever the user pressed after it returned. Merged
  into one chain, PWR-back checked first.
- That same held-click behavior meant Scan's PWR-back (originally
  exempted from the `ackShowing` gate, copying the long-A gesture's own
  exemption on OTHER screens) could silently swallow a "Connect failed:"
  acknowledgment and exit to Idle, when the user most likely only meant
  to cancel the connect itself. Fixed by gating Scan's PWR-back on
  `!ackShowing` specifically -- correct for Scan (which never had a back
  gesture before, so there's no "stuck" precedent to match, and whose ack
  overlays self-clear in ~1.2s anyway) without touching the other
  screens' existing, correct exemption.

Also fixed from the same review: two hint-text strings that measurably
exceeded this screen's own documented ~21-column width budget (confirmed
by the file's own derivation, not just "maybe too long") -- the Response
screen's bottom-row hint (no room below it to wrap into, so an overflow
there gets visibly clipped, not just wrapped) and the Confirm screen's
hint (split onto two explicit lines instead of left to wrap
uncontrolled). And, since PWR can now return from Scan to Idle and back
again, added `BleClient::clearCandidates()` so re-entering Scan actually
starts fresh rather than still showing every device ever seen since
boot.

**On-device verification: partial**, same pattern as every UX change so
far -- clean boot confirmed over serial, native tests and build clean.
The button's actual feel (stopping a scan, backing out of each screen,
interrupting a stuck connect attempt) needs the user's own hands on the
physical device.

## 11k. Auto-connect & send sweep

Ported the real Android app's "Auto-connect & send" feature, confirmed
from the app's own source as ONE combined feature, not two: pick a single
operation once, from the same curated set the app's own
`RecoveredWorkflowCatalog.autoConnectOperations` uses (every read plus
the standard mutating commands -- this firmware's existing 8-row
`kCommandMenu[]` already IS that exact set), then it sweeps fully
automatically: scan, connect to each confirmed unit found, authenticate,
send the one picked operation, disconnect, resume scanning, repeat --
with a 20-second per-address cooldown (`kSweepCooldownMs`, matching the
real app's `AUTO_SWEEP_COOLDOWN_MILLIS`) so it rotates through units
instead of immediately re-hitting the one it just finished.

**Ported faithfully, including the part worth repeating plainly**: the
selectable operation list includes Lock/Unlock with NO extra
confirmation once the sweep is running, matching the real app exactly --
this was confirmed as wanted before building it, not decided
unilaterally. The only safety signal is the same red-text/`!`-glyph
mutating-row marker `CommandMenu` already uses, now shared via a factored
`drawCommandMenuRows()` helper so both screens render it identically (not
just similarly).

`ScreenState::Idle` is now a real 2-row menu ("Manual scan" / "Auto-connect
& send") instead of a single prompt; selecting the latter leads to
`ScreenState::AutoPick` (the operation picker, reusing `kCommandMenu[]`
verbatim) and then `ScreenState::AutoSweep` (the running sweep, reusing
`connectAndAuthenticate()`/`sendCommand()`/`disconnect()`/`startScan()`
exactly as `handleSelect()`/`handleSendCommand()` already do -- no BLE
logic duplicated, only orchestrated differently).

This went through two review passes given what it actually does
unattended to real hardware: the builder's own internal review caught a
real bug (the stop button wasn't reliably polled during a blocking
connect attempt, since nothing threaded a `cancelRequested` callback into
the sweep's connect call -- fixed). An independent second review,
specifically tasked with trying to break forward-progress, cooldown
correctness, and "does it actually stop when told to" (the properties
that matter most for an unattended tool that can send Lock/Unlock
repeatedly), found no bugs in any of those -- confirmed by tracing the
actual cooldown timestamp logic, the stop-flag's set/consume site, and
mid-sweep disconnect handling by hand, not by reading the builder's
description. Its one suggestion (reset the stop-flag and poll-timer
defensively at the start of every fresh sweep, converting a
correct-by-invariant guarantee into a correct-by-construction one, even
though the invariant holds today) was applied.

**On-device verification: partial**, same pattern as every UX change so
far -- clean boot confirmed over serial, native tests and build clean.
Navigating Idle -> AutoPick -> AutoSweep, and the actual sweep loop
against a real unit, both still need the user's own hands and a real
KARR unit in range respectively.

## 11l. Command set expanded; offline VIN decode; splash caption centered

A functional pass driven by user feedback after hands-on use:

- **Removed** three reads the user didn't want: firmware version, vehicle
  battery, unit serial.
- **Added** mutating commands, all behind the existing two-press confirm
  flow (unchanged): Release trunk (`VEHICLE_CONTROL` [10]), Trigger alarm
  (`ALARM_TRIGGER`, empty payload -- a genuine TEST command; it has no
  recovered payload in the catalog, flagged as unverified-by-design), and
  the full recovered mode-switch set (User/Valet/Installer/Dealer/No-sale/
  BCA via `CHANGE_MODE` + each `KarrDeviceMode` code).
- Required adding three `QtCommand` codes to `lib/karr_protocol`
  (`ChangeMode=5`, `VehicleControl=24`, `AlarmTrigger=75`) -- a narrow,
  explicitly-scoped exception to the "don't touch lib/karr_protocol" rule:
  only the enum entries + their `qtCommandFromCode()` cases, nothing in the
  framing/checksum/auth/hash. Independently reviewed as byte-narrow against
  the Kotlin ground truth, with the 54 existing tests + 3 new round-trip
  tests all passing.
- **Auto-sweep exclusions**: the sweep picker excludes `CHANGE_MODE` (as
  the real app's `autoConnectOperations` does) AND alarm. Trunk stays
  sweepable because it genuinely IS a non-experimental catalog operation
  in the app's sweep set; alarm is NOT a catalog operation at all, so the
  app never swept it -- excluding it is both app-faithful and the safer
  default for a command added purely to test (fire it deliberately at one
  unit via Confirm, not sound sirens on every unit unattended).
- **Offline VIN decode** (`src/vin_decode.*`, framework-free, natively
  tested): the app decodes make/model via the NHTSA vPIC WEB service
  (online), which this device can't reach -- so this does the bounded
  offline subset instead: exact model year (VIN position 10 + position-7
  cycle disambiguation) and manufacturer from the WMI prefix (curated,
  explicitly non-exhaustive common-makes table). Shows e.g. "2015 Toyota"
  under the raw VIN on the Response screen. No model/trim (online-only).
- **Splash caption centered** under the logo (`textdatum_t::top_center`).

An independent review found no correctness or safety defects (confirmed
the confirm guarantee holds for every new mutating row, each mode code
matches its label's wire bytes, and the sweep can never fire a mode
switch). 65/65 native tests pass; clean boot confirmed on hardware. On-
screen layout/behavior still needs the user's eyes. A separate visual
pass (larger font, more symbols/icons, fewer words -- a stated design
direction) is the next planned step.

## 11m. Visual redesign + UX changes (one flashed batch)

A batch of user-directed UX changes, all built/reviewed while the device
was off USB, then flashed together once reconnected (clean boot
confirmed; on-screen look/feel is the user's to judge):

- **Visual redesign** (presentation-only, independently reviewed as
  touching no logic/state/command fields): larger fonts (size 2 for
  titles/menu labels, size 1 for dense data), shortened labels (State/
  Mode/VIN/Lock/Unlock/Trunk/Alarm + short mode names), and a drawn icon
  set (magnifier, padlocks, car, bell, gear, info, tag, arrows, check/
  cross, warning triangle) rendered with canvas primitives. High contrast
  kept. Mutating rows keep the red + warning-triangle treatment, still
  keyed off the real `mutating` field. Layout math reviewed for the
  135x240 frame (nothing off-frame/overlapping; scroll window correct).
- **Two-press Confirm removed** (explicit user request): a single press
  now fires any command, mutating included. The critical correctness
  point -- mutating commands still send their real payload -- was verified
  directly at both send sites (`handleSendCommand()` and the sweep both
  call `sendCommand(cmd, timeout, item.payload)`). The Confirm screen/
  state/handlers were removed cleanly (zero leftover refs, zero warnings).
  NOTE: this deliberately removes the "no mutating command on a single
  press" safety gate that earlier stages built and reviewed -- an informed
  user choice (they picked it from an option explicitly labeled as
  removing that gate), recorded here as a deliberate decision, not an
  oversight. The red/warning VISUAL marker on mutating rows remains.
- **All commands sweepable** (explicit user request): the auto-sweep
  picker now offers every command, including the six mode switches and
  alarm -- reversing the earlier app-faithful exclusions of CHANGE_MODE
  and the safety-oriented exclusion of alarm. So auto mode can now sweep a
  mode change or the alarm across every unit it finds, unattended. Again
  an informed user choice.
- **Logo as home screen**: the device now boots INTO the logo and waits
  there for Button A (no timed splash -- this replaced the earlier
  "3-second splash" request). A enters the Idle menu; the menu's back
  (long-A or PWR) returns to the logo. New `ScreenState::Logo`, initial
  state; its redraw is gated to forced renders only (the logo never
  changes, so no periodic PNG re-decode).

65/65 native tests pass throughout; builds are warning-clean.

## 11n. Alarm fire fixed: ALARM_TRIGGER(75) -> VEHICLE_CONTROL + Output_Alarm

Re-examining the alarm against the sister RE repo (`neednotapply/
KARR-Key-research`): decompiling all three shipping Xamarin apps (customer
`QTAP`, dealer `FRMBLEDealerApp`+`WebhouseStandard`, installer
`FRMSWTBLEInstaller`) showed that `ALARM_TRIGGER = 75` is defined in the
command enum but is **never sent by any app** -- there is no recovered caller,
hence no recovered payload. The DR1-era **customer** client's own command enum
stops at 63 and has no command 75 at all, so a DR1 unit almost certainly
ignores the opcode entirely. That is why the earlier empty-payload
`ALARM_TRIGGER` row did nothing on a real unit.

The apps drive the siren the same way they drive every output: `VEHICLE_CONTROL`
(24) with a one-byte **`EnumQTOutputs` ordinal**. The installer app's named
test handlers prove the mapping directly -- `btnTestHorn` -> `[1]`,
`btnTestImobilizer` -> `[2]`, `btnTestParkLights` -> `[3]`,
`btnTestTriggerOEMOutput` -> `[4]`, `btnTestTrunkPop` -> `[10]` -- each byte
being the output's enum index. `Output_Alarm` sits at index **7**, so
`VEHICLE_CONTROL + [0x07]` sounds the siren by the same recovered output path
(the `VEHICLE_CONTROL` selector) as the already-working Trunk row
(`VEHICLE_CONTROL + [0x0A]` = `Output_Trunk_Pop`) -- with the caveat that
`[0x0A]` is itself a recovered caller while `[0x07]` is not.

- Firmware: the "Alarm" row now sends `VehicleControl` + `{0x07}` instead of
  `AlarmTrigger` + `{}`. `iconForCommand()` disambiguates the two
  `VehicleControl` rows by payload (0x07 -> bell, else trunk). The
  `AlarmTrigger` enum entry and its round-trip test stay -- it is still a valid
  recovered protocol code, just not what a DR1 unit acts on.
- App parity (phone + desktop): added an experimental `test-alarm-output`
  action (`VEHICLE_CONTROL` + `[7]`, `singleShot`, `experimental`) to the
  shared `RecoveredWorkflowCatalog` `installer.tests` group, beside the trunk
  test, so every catalog-driven front-end surfaces it as an EXPERIMENTAL
  CANDIDATE in the installer validation-tests workflow.

No recovered caller sends `[7]` specifically, so -- like the immobilizer-output
candidate -- it is marked experimental: a protocol ack does not prove the siren
physically sounded. On the app side it is confirm-gated and excluded from
auto-connect sweeps. The firmware row, by contrast, is `sweepable = true` like
every other row (a prior explicit user request made all rows sweepable), so
AutoSweep WILL sound the alarm at each unit it authenticates; that divergence is
called out here so it can be revisited if unattended sweeping of the siren is
not wanted.

## 12. What changes if the board turns out to be a different StickC variant

Nothing structural. `M5Unified` abstracts the screen/button pin differences,
so the only edit is the `board` field in `platformio.ini`. If it's an
M5StickV (§2), this whole plan doesn't apply — that board has no Bluetooth
radio, so the BLE central role would have to move to a companion chip, which
is a different project.
