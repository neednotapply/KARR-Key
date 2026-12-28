# KARR Key — field feature-test checklist (phone + desktop)

**Purpose:** verify, against a real unit, the features we've shipped to the **phone** and **desktop** apps — especially the ones that went out with a "not verified on hardware" disclosure. This is a *functional* test of our additions, **not** the dark-opcode research capture (that's a separate, optional activity — see `HARDWARE_CAPTURE_PLAN.md`).

**How to use:** work top-down, P1 first. Tick each box pass/fail. Where a row says so, **judge by the vehicle + a `READ_STATE`, not the on-screen message.** Android Auto and the M5Stick are out of scope here (Auto needs a head unit; the M5 is a separate device).

## Safety rules (read first)
- **Save the matching READ before any write.** Before the settings wizard, Disable-triggers, Clear violations, Clear remotes, or factory reset — run and save the corresponding read so you can compare bytes and restore.
- **Do NOT fire Tier-3 items** (settings-write wizard, immobilizer test, factory reset, snow-mode on DR1) without deciding, per item, that you want to — these can change alarm/arming behaviour, wipe settings, or erase fobs.
- **Record the starting MODE** before any mode change or mode-auto-switching op. Installer has no in-app path back to User — you may need to restore it manually.
- Keep the **fob + physical key** on you; be able to set **ignition ON and OFF** on demand.
- Two product disclosures to expect verbatim: *"This write has not been verified on hardware."* and *"Physical effect is not confirmed."*

---

## Pre-flight (before touching the unit)
- [ ] DEBUG build (v1.1.0+) installed on **both** phone and desktop **from the home PC**. Confirm the phone is debuggable with `adb shell dumpsys package com.karr.key | grep -i debuggable` (or live `KARR/*` logcat lines during a scan) — the Android command console is **not** debug-gated, so its presence proves nothing (on desktop the console *is* behind the debug flag). Do **not** reinstall from the laptop (different signing key → install fails; uninstall wipes keys + results).
- [ ] Desktop: BLE helper (Python + bleak) present and `KARR_BLE` is **not** `mock` (a mock gives a simulated unit and invalidates every result).
- [ ] Authenticate: Settings → Access keys, provision the roles you'll use (Customer; plus Dealer/Installer for remote-lifecycle and door-learn). Expect "Key encrypted locally."
- [ ] Turn **OFF** both "Auto-connect to my vehicle" and "Auto-connect & send" on both apps (so auto-connect doesn't fight the test — and the send-sweep can command a neighbour's unit).
- [ ] Power off any M5Stick in range so it doesn't grab the unit first.
- [ ] Identify the unit model up front: **DR1 CAN** vs **wired QT6** vs **QT6 RED** (remote lifecycle = RED only; door/trunk learn = wired QT6; snow-mode = QT only).
- [ ] Note the unit's **starting mode** so you can restore it.

---

## P1 — safety-critical / never hardware-verified (do these carefully)

- [ ] **Settings-write wizard** (`WRITE_ALL_SETTINGS`) — *both* — **HIGH RISK, Tier-3**
  - **Do:** In User/Valet mode, run a settings read and SAVE it. "Edit settings…" → change ONE field → "Review & write…" → read the byte-offset list → confirm.
  - **Expect:** Dialog says it overwrites ALL settings + *"This write has not been verified on hardware."*; Confirm disabled if nothing changed; writes a raw-baseline patch, re-reads, reports Verified/Differs/Unknown.
  - **Pass:** only if (a) the disclosure shows, (b) only the intended field's bytes change in the re-read (**DR1 bytes 8/9/15 preserved**), (c) physical behaviour is unchanged except the one field. Then restore the saved blob.
- [ ] **"Disable triggers" inhibit editor** (`WRITE_VIOLATION_INHIBIT`) — *both* — **HIGH RISK**
  - **Do:** Read + SAVE the mask. "Disable triggers…" → flip one switch → "Review & write…" → confirm. Restore the original mask after.
  - **Expect:** "replaces the ENTIRE inhibit mask" + "Physical effect is not confirmed."; warns if it will clear unrecognized bits.
  - **Pass:** re-read mask matches the intended toggle (only warned bits cleared) **and** the physical trigger is actually suppressed/restored.
- [ ] **Ignition-on arming gate** — *both*
  - **Do:** Engine/ignition **ON** (wait ~10s for the poll): open Lock and arm, Silent lock, Test arm/lock, immobilizer test. Then ignition **OFF** and re-open each.
  - **Expect:** ON → send button DISABLED, reason *"Switch the ignition off first."* OFF → enabled. **Unlock/disarm never gated.** Unknown ignition fails open.
  - **Pass:** every arming op blocked with that exact string while on, enabled when off, unlock always enabled.
- [ ] **Change mode with READ_MODE read-back** (valet/user) — *both*
  - **Do:** Note start mode → Enter valet (or Return to user) → confirm → send. Restore after.
  - **Expect:** sends CHANGE_MODE then a follow-up READ_MODE to verify (not just an ACK); status-card Mode reflects the verified mode.
  - **Pass:** status Mode matches a manual READ_MODE; a stale/wrong mode is corrected, not reported as success.
- [ ] **Automatic mode switch before a blocked op** ("Switching to … mode first") — *both*
  - **Do:** Pick an op blocked only by the current mode; run it; watch for an auto CHANGE_MODE. Restore mode after.
  - **Pass:** the auto-switch is announced *before* it happens and the op runs; FAIL if the unit is silently left in another mode.
- [ ] **Clear violations** (customer role too, confirm-gated) — *both*
  - **Do:** READ_VIOLATIONS + SAVE → Clear violations → confirm → send.
  - **Pass:** confirm gate appears; a later READ_VIOLATIONS shows the log empty. (Permanently erases the log.)
- [ ] **Remote lifecycle: learn / test / clear + listening panel stop-on-dismiss** — *both* — **QT6 RED + Dealer key**
  - **Do:** Start remote learning (then test) → press a fob near the unit → watch the panel → Dismiss. Separately Clear learned remotes (SAVE a READ_REMOTES first).
  - **Expect:** panel shows live REMOTE_LEARNT/REMOTE_TEST_RECEIVED; **dismiss sends the matching Stop** so the unit doesn't stay in listening mode; Clear confirms then sends CLEAR_REMOTES.
  - **Pass:** pushes decode live, dismiss verifiably exits listening mode, Clear (after confirm) empties remotes on re-read. **Clear erases all fobs.**
- [ ] **Guided wired door-learn / trunk-learn** (`LEARN_DOORS` 0/1) — *both* — **wired QT6 + Installer key**
  - **Do:** As Installer in Installer mode: Learn wired doors, Learn trunk; confirm the wire dialog; send. Check "Confirm dome-light fade" + "Learn arm/disarm" exist.
  - **Expect:** *"Learning Doors Requires the door wire to be connected. Continue?"* (trunk equivalent); offered **only** on wired QT6 (the inverted gate bug was fixed).
  - **Pass:** wire warning shows, op absent on DR1 CAN, learn completes.
- [ ] **Factory reset + snow-mode window** — *both* — **do-not-fire without explicit go-ahead**
  - **Do:** Only if you decide to: SAVE all settings → "Reset unit to factory defaults" (confirm). Snow-mode: on a QT unit, pick hours → confirm → send.
  - **Pass:** both confirm-gated; reset → re-read shows defaults; snow-mode accepted on QT. **Reset wipes all settings; snow-mode has no known cancel; DR1 rejects snow-mode.**
- [ ] **Vehicle output tests + Run/Stop bump test** — *both*
  - **Do:** For each output op (Release trunk, Test trunk/horn/park-lights/OEM-disarm/OEM-trigger): open, confirm if prompted, send, watch the physical output. Bump test: Run → Stop (payload 0). **Do not** fire the immobilizer test (console-only, never-fire).
  - **Pass:** each output physically actuates as named; Stop bump test leaves the unit out of test mode. (DR1 earlier rejected BUMP_TEST with code 03 = mode.)
- [ ] **Command lock + early-abort-on-disconnect + in-flight feedback** — *both*
  - **Do:** Send one mutating op, immediately try a second. Separately, start a send then power off / walk the unit out of range mid-command.
  - **Expect:** spinner + "Sending…/Reading…"; second send blocked ("Waiting for another operation…"); a mid-command drop **fails fast** (not a full timeout) and frees the lock.
  - **Pass:** second op blocked while one is in flight; a dropped link errors within ~2s and the next op works; no full-timeout hang. **Test phone and desktop separately.**
- [ ] **Lock-and-arm / Silent-lock reply handling** — *both*
  - **Do:** Ignition OFF, fob/key on you: Lock and arm, then Silent lock. Check the car + a READ_STATE.
  - **Expect:** car arms/locks physically. **On DR1 the unit may send NO reply** for LOCK/SILENT_LOCK (both unlocks acked), so the app may show a timeout even though it armed.
  - **Pass:** vehicle physically arms/locks and READ_STATE reflects it — **regardless of the on-screen result.**
- [ ] **Manual Disconnect (`DISCONNECT_BT` 0x2D) suppresses auto-reconnect** — *both*
  - **Do:** While Ready, Disconnect. Watch that auto-reconnect / auto-connect-to-favorite do NOT re-fire until you start a new scan.
  - **Pass:** link drops cleanly, no auto-reconnect, unit re-advertises, a fresh user connect works.
- [ ] **Auto-connect & send research sweep** — *both* — **MEDIUM-HIGH RISK, run in isolation**
  - **Do:** ONLY when this is the item under test and **no other KARR units are in range**: enable it, pick an op (default Read unit state), let it scan. Keep OFF otherwise.
  - **Pass:** targets only the intended unit, honours the cooldown, destructive sweep op is confirm-gated. **Can command a neighbour's unit — the sweep is NOT ignition-gated.**
- [ ] **Command console (debug raw sender)** — *both*
  - **Do:** Open the "Command console" card. Verify destructive presets are tagged + confirm-gated. Note a LOCK/SILENT_LOCK from the console is **not** ignition-gated.
  - **Pass:** present only in debug builds, destructive opcodes flagged/confirmed, results decode. **Record (not a fail): the console bypasses the ignition arming gate — a known difference from guided ops.**
- [ ] **Desktop BLE stack + automatic same-unit reconnect** — *desktop* — **HIGH RISK for reliability**
  - **Do:** Connect; force an unexpected disconnect (out of range). Use "Cancel reconnect" mid-attempt and "Retry reconnect" after exhaustion. Also close the window while connected and check the unit re-advertises.
  - **Expect:** "Reconnecting to <serial> (attempt N of M)…"; success → Ready; exhaustion → "stopped after N attempts" + Retry. (Window-close calls shutdown(), which appears NOT to send DISCONNECT_BT.)
  - **Pass:** reconnect recovers or fails cleanly with a working Retry; no stuck Idle-flash; unit advertises after window-close. *(Phone has its own reconnect — test it by walking out of range mid-command.)*
- [ ] **Clear operation history (confirm-gated)** — *both*
  - **Do:** Settings → Activity → clear icon; test Cancel first, then confirm Clear.
  - **Pass:** Cancel preserves the log; Clear empties it without corrupting an in-flight op's record.
- [ ] **Clear map history + map import/export** — *both*
  - **Do:** Settings → Map: Clear map history (confirm). Separately Export then Import and inspect the exported file.
  - **Pass:** Clear is confirm-gated and empties persisted map/read history; Export/Import round-trips. **Note (disclosed design, not a fail): the export embeds VIN/GPS/serials in plaintext — handle/redact.**

---

## P2 — normal functionality

- [ ] **Scan / connect / authenticate** — *both* — **(already hardware-verified; sanity check)**
  - Scan → Connect (or Probe connection). Expect Idle → Scanning → Connecting → Discovering UART → Authenticating → Ready, with model + mode + a Vulnerable/Patched chip.
- [ ] **Reads** (READ_MODE, READ_STATE, READ_VIN +NHTSA, READ_SERIAL, READ_VIOLATIONS, READ_VIOLATION_INHIBIT, battery voltage, firmware version, CAN read-flag/errors, READ_SPECIFIC_SETTING, READ_REMOTES) — *both*
  - Open each read (for READ_SPECIFIC_SETTING pick the selector); expect a decoded value (or raw hex), persisted to history + (state/VIN) the map store. **READ_VIN auto-sends the VIN to NHTSA** (intentional). CAN read-flag meaning unknown — record raw only.
- [ ] **Commands** (Lock/arm, Unlock/disarm, Silent lock/unlock, Release trunk) — *both*
  - Confirm where shown, send, **verify the physical vehicle action** (not just the message). Unlock/disarm must work in any ignition state.
- [ ] **Live status card + ~10s poll + background pause (phone)** — *both*
  - Open each door/hood/trunk, toggle ignition; values refresh within ~10s untapped. Armed/Mode only from READ_MODE. Phone: background >10s → poll pauses → foreground re-reads. (Desktop keeps polling while minimised.)
- [ ] **Unsolicited unit-event feed** (VEHICLE_EVENT / REMOTE_LEARNT / REMOTE_TEST_RECEIVED) on Device tab + Copy/Clear — *both*
  - Trigger an event; it appears newest-first (desktop capped 20) with age + raw hex. Clear empties the in-memory list only (not history).
- [ ] **Operation history view + Copy report** — *both*
  - Settings → Activity: newest-first log of every op with state + time; Copy yields a text report.
- [ ] **Copy unit-status report** — *both* — Home card Copy → clipboard lists all status rows.
- [ ] **Favorite vehicle (star, persist, pin)** — *both* — star a row, restart, rescan; favorite survives + pins to top. *(Desktop verified; verify on phone.)*
- [ ] **Auto-connect to my vehicle** (favorite-only, connect-only) — *both* — connects to the favorite on sight, holds it, **sends nothing**, disables the send-sweep. *(Verify on phone.)*
- [ ] **Access-key management** — *both* — Save key → "Key encrypted locally."; Clear → confirm → "Stored key cleared."; role-scoped ops gate on the stored key. No key value ever shown in plaintext.
- [ ] **Where-I-parked / vehicle-reported GPS** — *both* — **PRIVACY-FLAGGED**
  - READ_STATE on a unit reporting extended GPS → Map tab shows a pin + "Position:" line (stale last-known, ~1km off). **Record, do not change** — this display is a pending user privacy decision. Redact coordinates in any report.

---

## P3 — UX / accessibility

- [ ] **Accessibility** — *both* — TalkBack (phone)/Narrator (desktop): headings announce; status-row changes announce via a polite live region (no double-speak); 48dp touch targets; desktop paste dialog doesn't trap focus; dark-theme map cluster contrast legible. *(Confirm current main has the round-2 a11y commit.)*
- [ ] **Scan empty-state, connection banner, "Not connected" labelling** — *both* — empty scan shows guidance; desktop Operations shows a connection banner; status reads "Not connected" (not "Idle"); pre-auth op labels reflect the real blocked reason.

---

## Can't be tested here (coverage gaps)
- **Android Auto** (whole surface) — needs a head unit or the DHU emulator.
- **Remote lifecycle** — QT6 RED only.
- **Door/trunk learn** — wired QT6 + Installer key only.
- **Snow-mode** — QT only (DR1 rejects it). **Immobilizer / experimental alarm tests** — console-only, do-not-fire.
- **Factory reset** — stays a gap unless explicitly fired with a saved backup.
- **CAN read-flag / CHECK_CAN_ERRORS meaning** — unknown ("open"); read raw only. **Advertisement battery byte** — unimplemented/hardware-gated.
- **Dealer-server CAN/firmware internals** — server-side, not app-testable.

## Expect these DR1 quirks (not bugs)
- LOCK_DOORS / SILENT_LOCK may return **no reply** (both unlocks did ack) → app shows a timeout though the car armed. Judge by the vehicle + READ_STATE.
- Desktop map stays empty unless filled by import / manual / IP / stored reads / vehicle GPS (it has no live GPS).
- BUMP_TEST was rejected with code 03 (needs Installer mode).
