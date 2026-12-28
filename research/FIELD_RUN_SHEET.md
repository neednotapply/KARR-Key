# KARR Key: field run-sheet (Debian laptop, at the vehicle)

Companion to `research/FIELD_TEST_CHECKLIST.md` (the pass criteria). Where the two differ, follow the stricter one.

**Status of these mechanics:** they come from reading source on a Windows checkout. Nothing here has been run on Linux. Treat every `TODO` as something to confirm on the laptop before relying on it.

**Who does what**

- **Session:** runs adb and the desktop app, reads screens and logs, records results.
- **Owner:** handles everything physical, every access key, and every go-ahead.

---

## 0. Rules that apply to every step

1. **Go-ahead per send.** Before any command that changes state (Tier 2 or Tier 3), post this and wait:
   `GO-AHEAD NEEDED: <item> <command> | changes: <...> | recovery: <...> | saved read: <file or n/a>`
   - The owner replies `go <item> <command>`.
   - One reply covers one send. Restores, Stops and retries need their own. You may ask for a command and its Stop or restore together, but name both.
   - A Tier 3 write also needs a written reason and a known recovery. **Unknown recovery means NO.**
2. **The tap can be the send.** Only destructive commands and a few others show a confirm dialog. Get the go-ahead **before** tapping any action or Send button, not at the dialog.
3. **Save the matching READ before any write,** check that the saved file really holds the value, and restore afterwards.
4. **Never reinstall, uninstall or clear data.** No `adb install`, `adb uninstall`, `pm clear`, and no Gradle install or connected-test task.
5. **Judge by the vehicle** plus Read unit state and READ_MODE, never by the on-screen result alone. A TIMEOUT does not mean it failed. An ACK does not prove anything moved.
6. **After a timeout (5 s):** do not tap again. Wait about 10 s, run Read unit state, and reconnect and re-read mode and state if the link dropped.
7. **Drive one app at a time.** Disconnect the other first (concurrent behaviour is unconfirmed). Manual Disconnect is itself a Tier 2 send (`DISCONNECT_BT`).

### Never fire in this session

- `VEHICLE_CONTROL` selector 02 (experimental immobilizer output), and do not switch mode to make it accept. Selector 07 (siren) is not needed.
- The immobilizer / experimental alarm test.
- Hand-typed console payloads. `PROVIDE_AUTH` by hand.
- CAN file and bus writes: `START_CAN_FILE_DOWNLOAD`, `CAN_FILE_CHUNK`, `CAN_FILE_DOWNLOAD_COMPLETE`, `CAN_LEARN_MODE`, `CAN_BAUD_FILE`, `CAN_FILE_DELETE`, `GMLAN_TIMING_WRITE`.
- Bootloader and unit reset: every `BOOTLOAD_*` (including `BOOTLOAD_STATUS`), `RESET_UNIT`.
- `WRITE_VIN`, `SET_SECURE_KEY`, `CONFIGURE_GPIO`, `LOW_POWER_OR_REPAIR_MODE`, `SET_TILT_SENSITIVITY`, `SET_MOVEMENT_SENSITIVITY`, `DOOR_CHANGE`, `SECURE_ARM`, `SECURE_DISARM`, `ELITE_MODE`, `ALARM_TRIGGER`.
- `WRITE_SPECIFIC_SETTING`, unless the owner gives a full Tier 3 go-ahead for it.
- Do not use reset or other console commands to "fix" a problem. Do not guess payloads or change mode to turn a reject into an accept.

### STOP the session if

- The vehicle will not start, or an immobilizer or starter output seems active.
- There is an unrequested lock, unlock, trunk or siren.
- The mode changed and you cannot revert it.
- A read causes a physical effect.
- The unit stops advertising or reconnecting.

**Recovery order:** Unlock and disarm, then fob, mechanical key, installer. If the link is lost, go straight to fob or key.

---

## (a) SETUP

### A0. Vehicle and people (owner confirms aloud)

- [ ] Outdoors or open air, in Park, parking brake on, nobody inside or in the trunk, vehicle not needed for several hours.
- [ ] Mechanical key and a working fob on your person, not in the car.
- [ ] Any M5Stick running KARR firmware is powered off. No other KARR units in range (required before any sweep test).
- [ ] Android Auto is not connected to the phone.
- [ ] Unit model identified: **DR1 CAN / wired QT6 (which colour) / QT6 CAN / QT6 RED**.
- [ ] Starting mode, armed state, door/hood/trunk states written down.
- [ ] Which role keys are available: Customer / Dealer / Installer. Items needing a missing role are BLOCKED.

### A1. Working folder and helpers

Shell state does not persist between tool calls, so run `source ~/karr-results/helpers.sh` at the start of every call that uses a helper.

```bash
mkdir -p ~/karr-results/$(date +%Y%m%d-%H%M)
ln -sfn "$(ls -d ~/karr-results/2* | tail -1)" ~/karr-results/current
chmod 700 ~/karr-results ~/karr-results/current/
cat > ~/karr-results/helpers.sh <<'EOF'
umask 077
R="$HOME/karr-results/current"
TAGS="KARR/Ble KARR/Cmd KARR/Auth KARR/Proto KARR/Policy KARR/Sweep KARR/Map KARR/Compat"
ui()      { adb shell uiautomator dump /sdcard/karr_ui.xml >/dev/null && adb exec-out cat /sdcard/karr_ui.xml > "$R/ui.xml"; }
ui_find() { python3 - "$R/ui.xml" "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
needle = sys.argv[2].lower()
for n in ET.parse(sys.argv[1]).iter('node'):
    t, d, r = (n.get(k, '') for k in ('text', 'content-desc', 'resource-id'))
    if needle in ' '.join((t, d, r)).lower():
        x1, y1, x2, y2 = map(int, re.findall(r'-?\d+', n.get('bounds')))
        print((x1 + x2) // 2, (y1 + y2) // 2, 'enabled=' + n.get('enabled', '?'), repr(t), repr(d), r)
PY
}
shot()    { adb exec-out screencap -p > "$R/$1.png"; }
pui()     { ui && cp "$R/ui.xml" "$R/$1-phone-ui.xml"; shot "$1-phone"; }
mark()    { echo "$(cat "$R/phone-logcat-full.txt" 2>/dev/null | wc -l) $(cat "$R/desktop-trace.log" 2>/dev/null | wc -l)" > "$R/.mark"; }
plog()    { read -r P D < "$R/.mark"; tail -n +$((P+1)) "$R/phone-logcat-full.txt" > "$R/$1-phone-log.txt"; }
dlog()    { read -r P D < "$R/.mark"; tail -n +$((D+1)) "$R/desktop-trace.log" > "$R/$1-desktop-log.txt"; }
pcompat() { adb shell run-as com.karr.key cat /data/data/com.karr.key/shared_prefs/karr_key_command_compat.xml > "$R/$1-phone-compat.xml"; }
dcompat() { cp ~/.karrkey/command_compat.json "$R/$1-desktop-compat.json" 2>/dev/null || echo "no command_compat.json yet"; }
EOF
```

### A2. Phone: verify, do not reinstall

```bash
adb devices        # exactly one entry, state "device". "unauthorized" = owner accepts the prompt on the phone
adb shell dumpsys package com.karr.key | grep -iE 'versionName|lastUpdateTime|flags|debuggable'
adb shell run-as com.karr.key ls shared_prefs     # only works on a debuggable build
```

- Expect `versionName` 1.1.0 or later and `DEBUGGABLE` in the flags.
- **Do not use the "Command console" card as proof of a debug build** — no such debug gate exists in the Android source (confirm via `debuggable` above or the `KARR/*` log check). On desktop the console *is* behind the debug flag, but on the phone it is not.
- Version 1.1.0 does not identify the commit. `TODO`: owner confirms which commit the phone build came from; record it.
- If it is not debuggable or not installed: **stop and tell the owner. Do not install anything.**
- The `/data/data/com.karr.key/...` paths used below assume the **primary user**. On a work-profile or multi-user device the app data is at `/data/user/<id>/com.karr.key/`; `run-as` runs in the app's own data dir, so if an absolute `cat` fails, use a relative path under it (e.g. `run-as com.karr.key cat shared_prefs/karr_key_command_compat.xml`) and confirm the base with `adb shell run-as com.karr.key pwd`.

Start log capture as a **background** task, then launch the app:

```bash
source ~/karr-results/helpers.sh
adb logcat -v time -s $TAGS >> "$R/phone-logcat-full.txt"      # run in background
```

```bash
adb shell am start -n com.karr.key/.MainActivity
```

After the first scan, the log must contain `KARR/` lines. Total silence means the build is not debuggable. If USB drops, restart the capture; `adb logcat -d -v time -s $TAGS` recovers what is still buffered.

### A3. Desktop app and BLE helper (real, not mock)

`TODO`: set `REPO` to the laptop's clone path. Prerequisites to confirm: JDK 17; Python 3.9+ with `bleak`; Android SDK (`ANDROID_HOME` or `src/local.properties` `sdk.dir`; expected to be needed, not tried); network for the first Gradle run; BlueZ adapter powered and usable by this user.

```bash
env | grep -E '^(KARR_|APPDATA)'     # expect nothing
python3 -m venv ~/karr-venv && ~/karr-venv/bin/pip install bleak   # suggestion, only if needed (downloads a package: ask owner first)
~/karr-venv/bin/python3 -c "import bleak"                          # must succeed before launch
```

Launch as a **background** task:

```bash
source ~/karr-results/helpers.sh
REPO=/path/to/karr-clone     # TODO: set to the laptop's clone path; shell state does not persist between calls, so set it in this block
cd "$REPO/src" && ./gradlew --stop && \
env -u KARR_BLE -u KARR_BLE_HELPER -u APPDATA KARR_PYTHON="$HOME/karr-venv/bin/python3" \
  ./gradlew :desktop:app:run 2>&1 | tee "$R/desktop-trace.log"
```

Click Device > Scan, then check:

```bash
source ~/karr-results/helpers.sh
grep -nE 'simulated KARR unit|AA:BB:CC:DD:EE:01|BLE helper unavailable|helper:' "$R/desktop-trace.log"   # expect nothing
grep -n 'manual scan started' "$R/desktop-trace.log"     # "(windows)" is normal on Linux
git -C "$REPO" rev-parse --short HEAD                    # record it
```

- Any mock marker means **every desktop result is invalid**. Fix and relaunch.
- `helper:` traceback lines usually mean `bleak` is missing from that interpreter.
- Desktop connect > auth > Ready has not been confirmed against a physical unit, least of all on Linux. If it cannot reach Ready, record desktop items as BLOCKED and carry on with the phone.

### A4. Role keys (owner only)

The session never types, displays, reads or copies key values or key files.

- Phone: Settings > Access keys. Keys may already be provisioned from the home PC; do not clear them.
- Desktop: Settings > Access keys > "Choose key file" or "Paste key file". Expect "Key encrypted locally."
- Desktop writes `~/.karrkey/secret.key` with default permissions on Linux. With the owner's OK: `chmod 600 ~/.karrkey/secret.key`.
- Provision Customer, plus Dealer and Installer for remote, door-learn, output, bump and several reads.

### A5. Turn OFF both auto-connect toggles, on both apps

Turn off **"Auto-connect to my vehicle"** and **"Auto-connect & send"** on phone and desktop. Owner confirms. Then verify without saving files that contain the MAC:

```bash
adb shell run-as com.karr.key cat /data/data/com.karr.key/shared_prefs/karr_key_app_preferences.xml | grep auto_connect_read_enabled
adb shell run-as com.karr.key cat /data/data/com.karr.key/shared_prefs/karr_key_favorite_device.xml | grep favorite_auto_connect_enabled
grep -o '"\?auto_connect_read_enabled[^,}]*' ~/.karrkey/preferences.json
grep -o '"\?favorite_auto_connect_enabled[^,}]*' ~/.karrkey/favorite-device.json
```

All present values must be false. If a file or key is absent, confirm on screen.

---

## (b) DRIVE PRIMER

### Phone (adb only)

```bash
source ~/karr-results/helpers.sh
ui && ui_find 'Scan'                 # prints: centerX centerY enabled text content-desc resource-id
adb shell input tap X Y
adb shell input text 'abc'           # spaces are %s. Never use for keys or console payloads
adb shell input swipe 500 1500 500 600 300     # scroll; adjust to screen size, then dump again
adb shell input keyevent KEYCODE_BACK          # or tap content-desc "Navigate up"
shot check                           # adb exec-out screencap -p > $R/check.png
```

- **Dump again before every tap.** Never reuse coordinates after a scroll, dialog or screen change.
- **Locate by visible text or content-desc.** A repo search found no `testTagsAsResourceId` opt-in, so Compose testTags (`operation:read-state`, `command-confirm-send`) will probably **not** appear in the dump. `TODO`: confirm on the first dump. If they do appear, they show as `resource-id`.
- Action buttons in the Operations list have content-desc `<actionLabel>: <operation label>`, e.g. `Run read: ...` or `Send command: ...`. **Tapping one can send immediately.**
- `TODO`: whether tapping a row (not its button) opens a detail screen without sending. Check with a read operation first.
- `enabled=` can sit on a parent node rather than the text node. Confirm disabled states with a screenshot.
- No `FLAG_SECURE` was found in the app, so dumps and screencaps should work everywhere. If one is blank: `adb shell dumpsys window | grep -i secure`, and report it.
- Useful anchors: "Set up access" / "Scan" / "View device" (Home), "Command console", "Send" (confirm dialog), "Arm" (sweep dialog), "Review & write…", "Dismiss" (content-desc "Dismiss unit pushes"), "Copy unit status to clipboard", "Danger" (sort chip).

### Desktop

GUI only: there is no CLI, API or debug port that sends commands.

- `TODO`: check whether this session can screenshot and click the window (computer-use, or xdotool on X11; Wayland may block it).
- If it cannot, **guide the owner one click at a time**: screen, exact label, what should appear, then ask what they see.
- Window "KARR Key". Navigation: Home, Device, Operations, Map, Settings. Settings sections: Access keys, Map, Diagnostics, Activity.
- Device screen: "Scan"/"Stop", "Retry reconnect". The Terminal dock is toggled from the top bar and has "Copy".
- Confirms show "Send"/"Cancel"; the sweep shows "Arm auto-connect sweep?".
- Command console is reached from Operations; results have "Copy result".
- Map import/export and key selection open native file dialogs.

### Network side effects (tell the owner once)

Reading the VIN sends it to NHTSA (by design). Map tiles come from OpenStreetMap. Desktop "Locate me" calls ipwho.is; do not press it unless the owner wants to.

---

## (c) TEST RUN

For every item: `mark` first, drive, observe, then run its pull block. Start every block with `source ~/karr-results/helpers.sh`. Record phone and desktop separately.

**Pull facts to keep in mind**

- Guided operations show up in logcat / desktop trace and in Settings > Activity. The compat store holds raw console sends (desktop also records READ_SPECIFIC_SETTING).
- Activity, device reads and map stores are **encrypted**. Catting them gives ciphertext, so capture the **screen** instead.

### Step 0: connect and baseline (this is P2-01; do it first)

- Phone: Home > Scan > Connect (or Probe connection). Desktop: Device > Scan > connect.
- Expect Idle > Scanning > Connecting > Discovering UART > Authenticating > Ready, with model, mode and a Vulnerable/Patched chip.
- Run READ_MODE, Read unit state, and settings, inhibit mask and violations reads where the key allows. These are your baseline.

```bash
pui P2-01; plog P2-01; dlog P2-01
```

---

### P1-01 Settings-write wizard (`WRITE_ALL_SETTINGS`): Tier 3, HIGH RISK

- Needs: User or Valet mode. Default is SKIP unless the owner decides to run it.
- Drive (both): run the settings read and **save it** (below). Check the file holds every byte. "Edit settings…" > change **one** field the owner picks > "Review & write…" > read the byte-offset list aloud > **go-ahead** > confirm.
- Observe: dialog says it overwrites ALL settings and "This write has not been verified on hardware."; Confirm is disabled with no change; re-read reports Verified / Differs / Unknown.
- Pass: disclosure shown; only the intended field's bytes differ (**DR1 bytes 8/9/15 preserved**); physical behaviour otherwise unchanged.
- Restore: set the field back through the wizard (new go-ahead), re-read, compare with the saved read. Never type the blob into the console.

```bash
pui P1-01-before; plog P1-01-before; dlog P1-01-before   # immediately after the pre-write read
pui P1-01-after;  plog P1-01-after;  dlog P1-01-after    # after the verify re-read, and again after restore
```

### P1-02 "Disable triggers" inhibit editor (`WRITE_VIOLATION_INHIBIT`): Tier 3, HIGH RISK

- Drive (both): read and **save the mask**. "Disable triggers…" > flip **one** switch > "Review & write…" > **go-ahead** > confirm.
- Observe: "replaces the ENTIRE inhibit mask", "Physical effect is not confirmed.", and a warning if unrecognized bits will be cleared. Stop and tell the owner if that warning appears.
- Pass: re-read mask matches the toggle (only warned bits cleared) **and** the owner confirms the physical trigger is suppressed, then restored.
- Restore the original mask (new go-ahead) and re-read.

```bash
pui P1-02-before; plog P1-02-before; dlog P1-02-before
pui P1-02-after;  plog P1-02-after;  dlog P1-02-after
```

### P1-03 Ignition-on arming gate: observe only, send nothing

- Owner turns ignition **ON**; wait about 10 s.
- Look at Lock and arm, Silent lock, Test arm/lock, and the immobilizer test. **Do not tap any action button.**
- Phone: `ui && ui_find 'Switch the ignition off first.'` and check the screenshot for disabled buttons.
- Owner turns ignition **OFF**; wait about 10 s; look again. **Still send nothing**, and never send the immobilizer test.
- Pass: ON = every arming op disabled with exactly "Switch the ignition off first."; OFF = enabled; Unlock/disarm enabled in both. (Unknown ignition leaves buttons enabled by design.)

```bash
pui P1-03-ign-on;  plog P1-03; dlog P1-03
pui P1-03-ign-off
```

### P1-04 Change mode with READ_MODE read-back: Tier 2

- Needs: Customer key. Record the starting mode. Valet is entered from User and left from Valet.
- Drive (both): "Enter valet" > **go-ahead** > confirm. Then run READ_MODE by hand. Then "Return to user" > **go-ahead** > confirm > READ_MODE.
- Pass: the app follows CHANGE_MODE with a READ_MODE; status-card Mode matches your manual read; a wrong mode is not reported as success.

```bash
pui P1-04; plog P1-04; dlog P1-04     # log should show CHANGE_MODE then READ_MODE (KARR/Cmd, KARR/Proto)
```

### P1-05 Automatic mode switch before a blocked op: Tier 2

- Read "Restoring mode" below first. Entering Installer needs a Dealer key to get back.
- Drive: with the owner, pick a **read or safe Tier-2** op blocked **only** by the current mode — **never a Tier-3/destructive op for this test** (`TODO`: choose on site). Say which CHANGE_MODE may be sent > **go-ahead** (covers the switch and the op, both named) > run it.
- Pass: "Switching to … mode first" is shown **before** it happens and the op runs. FAIL if the unit is left in another mode without telling you. The app may not switch back: read the mode and restore it.

**Restoring mode:** there is no direct Installer > User path. It is Installer > Dealer > User. Allowed sources: to Installer from Dealer; to Dealer from User, Installer, No sale or BCA; to User from Dealer or No sale. Do not leave User mode without the keys to get back.

```bash
pui P1-05; plog P1-05; dlog P1-05
```

### P1-06 Clear violations: Tier 3, permanent, no recovery

- Default SKIP. Run only if the owner states the log is expendable (record that as the written reason). Customer or Dealer key.
- Drive: READ_VIOLATIONS and **save** > Clear violations > **go-ahead** > confirm > READ_VIOLATIONS. It can only be done once per log, so agree which app runs it.
- Pass: confirm gate appears; re-read is empty. Other app: open to the confirm dialog with its Bluetooth off (owner turns it off), then **Cancel**.

```bash
pui P1-06-before; plog P1-06-before; dlog P1-06-before
pui P1-06-after;  plog P1-06-after;  dlog P1-06-after
```

### P1-07 Remote learn / test / clear and listening panel: QT6 RED only

- Keys: Dealer for the lifecycle; READ_REMOTES and remote test are offered at **Installer** scope, so have both.
- Learn (Tier 2): a learned fob can only be removed by clearing **all** of them. Owner presses only a fob they want paired. **go-ahead** > Start remote learning > watch the panel > **Dismiss** (sends Stop).
- Test (Tier 2): **go-ahead** > start remote test > owner presses fob > **Dismiss**.
- Clear (Tier 3, default SKIP, erases ALL fobs): only with every fob on hand to re-learn. READ_REMOTES and **save** > **go-ahead** > confirm > re-read.
- Pass: REMOTE_LEARNT / REMOTE_TEST_RECEIVED appear live; after Dismiss the unit has left listening mode (owner verifies); Clear confirms first and the re-read is empty.

```bash
pui P1-07-panel; plog P1-07; dlog P1-07     # confirm the matching Stop was sent after Dismiss
```

### P1-08 Guided wired door / trunk learn (`LEARN_DOORS`): wired QT6 only, Tier 3

- Needs: Installer key, Installer mode. Doors: Blue/Green/Red. Trunk and dome-light fade: Blue/Red. Arm/disarm learn: Blue. **Never on DR1 CAN or QT6 CAN.**
- On DR1/CAN: only check the ops are **absent** (that is the pass), send nothing.
- Recovery must be known before firing (ask the owner; unknown = NO).
- Drive: owner connects the door (or trunk) wire. **go-ahead before the first tap** (some steps send on one tap) > Learn wired doors > wire dialog > confirm. Repeat with its own go-ahead for trunk. Only check that "Confirm dome-light fade" and "Learn arm/disarm" exist unless separately approved.
- Pass: "Learning Doors Requires the door wire to be connected. Continue?" (trunk equivalent) shows; op offered only on wired QT6; learn completes.

```bash
pui P1-08; plog P1-08; dlog P1-08
```

### P1-09 Factory reset and snow-mode: default SKIP

- Factory reset wipes all settings; no full restore path is confirmed. Snow-mode has no known cancel; QT only; Dealer key; DR1 rejects it. The app may not enforce "QT only", so you must.
- Run only with an explicit go-ahead per command, a written reason and a known recovery. For reset: save all settings first; Installer key.
- To check the confirm gate without sending: owner turns that device's Bluetooth **off**, open the dialog, **Cancel**. If the button is disabled, record NOT TESTED. If it sends with no dialog, record FAIL and check Activity for a pending entry before Bluetooth goes back on.
- Pass: both confirm-gated; reset re-reads as defaults; snow-mode accepted on QT.

```bash
pui P1-09; plog P1-09; dlog P1-09
```

### P1-10 Output tests and bump test: Tier 2, one go-ahead each

- Keys: Release trunk = QT6 RED + Customer. Installer output tests (trunk, horn, park lights, OEM disarm, OEM trigger) = Installer. Bump = QT6 or DR1 CAN + Installer key + Installer mode.
- Drive: nobody in or near the trunk. For each: announce > **go-ahead** > send once > owner reports what physically happened. Owner closes the trunk by hand.
- Bump: go-ahead for Run **and** Stop together > Run > Stop (payload 0). DR1 earlier rejected it with code 03 (mode). Restore mode afterwards.
- Pass: each output actuates as named; unit is out of bump-test mode.

```bash
pui P1-10-<output>; plog P1-10-<output>; dlog P1-10-<output>
```

### P1-11 Command lock, early abort on disconnect, in-flight feedback: Tier 2

- Lock: **go-ahead** for two Unlock and disarm sends > send one, immediately try the second.
- Abort: **go-ahead** > start a send, owner carries laptop and phone out of range mid-command. Do not re-send; read state afterwards. This is hard to time; record NOT TESTED rather than repeating state changes.
- Pass: spinner with "Sending…/Reading…"; second send blocked ("Waiting for another operation…"); a drop errors within about 2 s (no full timeout) and the next operation works. Test each app separately.

```bash
pui P1-11; plog P1-11; dlog P1-11     # if USB dropped: adb logcat -d -v time -s $TAGS > "$R/P1-11-phone-log.txt"
```

### P1-12 Lock-and-arm / Silent lock reply handling: Tier 2

- Ignition OFF, fob and key on the owner. Silent lock needs QT6 CAN/BLUE/RED or DR1 CAN, Customer key.
- Drive: **go-ahead** > Lock and arm > owner checks the car > wait 10 s > Read unit state and READ_MODE. **go-ahead** > Unlock. Then the same for Silent lock and Silent unlock, each with its own go-ahead.
- **On DR1, LOCK and SILENT_LOCK may draw no reply**, so the app shows a timeout although the car armed.
- Pass: car physically arms/locks and the reads reflect it, **whatever the screen says**. Do not re-send on timeout.

```bash
pui P1-12; plog P1-12; dlog P1-12
```

### P1-13 Manual Disconnect suppresses auto-reconnect: Tier 2

- Drive: from Ready, **go-ahead** > Disconnect. Wait a minute without starting a scan.
- Pass: clean drop, no auto-reconnect or auto-connect-to-favorite, unit re-advertises, a fresh user connect works.

```bash
pui P1-13; plog P1-13; dlog P1-13
```

### P1-14 Auto-connect & send sweep: run in isolation

- **Not ignition-gated and can command a neighbour's unit.** Owner confirms no other KARR units in range.
- Drive: select **Read unit state only** > **go-ahead** > enable > "Arm" > observe > **turn it OFF** > re-run the A5 checks.
- Destructive-op confirm check: only with that device's Bluetooth off; open the dialog and Cancel. Never arm it.
- Pass: targets only the intended unit, honours the cooldown, destructive op is confirm-gated.

```bash
pui P1-14; plog P1-14; dlog P1-14     # KARR/Sweep lines
```

### P1-15 Command console

- Safe method: owner turns that device's Bluetooth **off**. Open "Command console"; check destructive presets are tagged. Tap a destructive Send only far enough to see the confirm dialog, then **Cancel**. If Send is disabled, record the gate NOT TESTED; if no dialog appears, record FAIL and check Activity for a pending entry before re-enabling Bluetooth.
- Result decoding: with Bluetooth back on, use a **read** preset only.
- Record, not a FAIL: the console bypasses the ignition arming gate. On Android the console is not debug-gated in source (the desktop console is, behind DesktopFlags); note it is reachable regardless of build.

```bash
pui P1-15; plog P1-15; dlog P1-15; pcompat P1-15; dcompat P1-15
```

### P1-16 Desktop BLE reconnect (desktop only)

- Drive: connect > owner carries the laptop out of range > watch "Reconnecting to <serial> (attempt N of M)…" > try "Cancel reconnect" mid-attempt; in another run let it exhaust and press "Retry reconnect". Then close the window while connected and check the unit re-advertises (close appears not to send `DISCONNECT_BT`). Relaunch with A3 and append: use `tee -a`.
- Pass: recovers or fails cleanly with a working Retry; no stuck Idle flash; unit advertises after close. The serial on screen is PII.

```bash
dlog P1-16
```

### P1-17 Clear operation history and P1-18 Clear map history, import/export

**Deferred to close-out (section e).** Both destroy evidence. Do not run them now.

---

### P2-01 Scan / connect / authenticate

Done in Step 0.

### P2-02 Reads

- READ_MODE, Read unit state, VIN (sent to NHTSA), serial, violations, violation inhibit, battery voltage, firmware version, CAN read-flag / errors (Dealer or Installer), specific setting (Installer; pick the selector), remotes (QT6 RED + Installer). One at a time.
- Pass: decoded value or raw hex, saved to history (state and VIN also reach the map store). Record CAN read-flag raw only.

```bash
pui P2-02-<read>; plog P2-02-<read>; dlog P2-02-<read>; dcompat P2-02     # compat: desktop specific-setting only
```

### P2-03 Commands (Tier 2)

- Lock/arm, Unlock/disarm, Silent lock/unlock, Release trunk. Reuse P1-12 and P1-10 results where they cover it. Otherwise one go-ahead each.
- Pass: physical action verified by the owner. Unlock/disarm works in any ignition state.

```bash
pui P2-03; plog P2-03; dlog P2-03
```

### P2-04 Live status card, 10 s poll, background pause

- Owner opens each door, hood, trunk and toggles ignition; do not touch the app; watch about 10 s.
- Phone pause test: `adb shell input keyevent KEYCODE_HOME`, wait more than 10 s, then `adb shell am start -n com.karr.key/.MainActivity`. No polls in the log while backgrounded; re-read on return. Desktop keeps polling while minimised.
- Pass: values refresh untapped; Armed/Mode come only from READ_MODE.

```bash
pui P2-04; plog P2-04; dlog P2-04
```

### P2-05 Unsolicited unit-event feed (Device tab)

- Owner triggers an event. Do not use learn/test without its own go-ahead.
- Pass: newest first (desktop capped at 20) with age and raw hex; Copy works; Clear empties the list only, not history.

```bash
pui P2-05; plog P2-05; dlog P2-05     # pull BEFORE pressing Clear; raw hex can carry GPS
```

### P2-06 Operation history view and Copy report

- Settings > Activity: newest first, state and time per op; Copy yields text. **Do not press Clear.**

```bash
pui P2-06; plog P2-06; dlog P2-06     # phone: scroll and repeat pui P2-06-2, -3 for older rows
```

Desktop: press Copy and have the owner paste into `~/karr-results/current/P2-06-desktop-activity.txt`.

### P2-07 Copy unit-status report

- Home card > Copy. Pass: the pasted text lists all status rows (owner pastes to check).

```bash
pui P2-07
```

Desktop: owner pastes into `~/karr-results/current/P2-07-desktop-status.txt`.

### P2-08 Favorite vehicle

- Star the row > restart the app > rescan. Phone restart is in scope; verify on the phone especially.
- Pass: favorite survives and pins to the top.

```bash
pui P2-08     # screenshot holds MAC/name: redact
```

### P2-09 Auto-connect to my vehicle

- Owner's OK > enable > scan > observe > **disable** > re-run the A5 checks.
- Pass: connects to the favorite only, holds it, sends no command, disables the send-sweep.

```bash
pui P2-09; plog P2-09; dlog P2-09
```

### P2-10 Access-key management

- **Owner only, and run at the very end of testing.** Do the Clear half only if the owner has the key file at hand to re-enter it.
- Pass: "Key encrypted locally." / Clear confirms then "Stored key cleared."; role-scoped ops gate on the key; no plaintext value shown.
- No pull. Do not capture this screen and never copy the key stores.

### P2-11 Where-I-parked / vehicle GPS (privacy-flagged)

- Read unit state on a unit reporting extended GPS > Map tab shows a pin and "Position:" line (stale, about 1 km off is expected).
- Record present/absent only. Do not change the behaviour. **No coordinates in any report.**

```bash
plog P2-11; dlog P2-11     # local only; redact before anything is shared
```

---

### P3-01 Accessibility

- Owner enables TalkBack (phone) / a screen reader (desktop; the checklist names Narrator, which is Windows: `TODO` pick a Linux reader or mark NOT TESTED). Do this after the adb-driven items, because TalkBack changes how taps behave.
- Pass: headings announce; status changes announce once; 48dp touch targets; desktop paste dialog does not trap focus; dark-theme map cluster counts legible.

### P3-02 Empty state, banner, "Not connected"

- Scan with nothing in range (owner walks away, or check before connecting).
- Pass: guidance shown; desktop Operations has a connection banner; status reads "Not connected", not "Idle"; pre-auth labels show the real blocked reason.

```bash
pui P3-02; plog P3-02; dlog P3-02
```

**Cannot be tested here:** Android Auto, the M5Stick, dealer-server CAN/firmware internals, and any item blocked by model or missing key.

---

## (d) RESULTS AND REDACTION

### Where results live

| Source | Location |
|---|---|
| Session captures (logs, dumps, screenshots) | `~/karr-results/current/` on the laptop, outside the repo |
| Phone compat (plaintext) | `/data/data/com.karr.key/shared_prefs/karr_key_command_compat.xml` |
| Phone history, reads, map (encrypted) | `/data/data/com.karr.key/databases/karr_key_operations.db`, `karr_key_device_reads.db`, `karr_key_map_history.db` |
| Desktop data | `~/.karrkey/`: `command_compat.json` (plaintext, may hold VIN/GPS hex), `operations.json`, `device_reads.json`, `map_history.json` (encrypted) |

### Pull everything (before leaving the vehicle)

```bash
source ~/karr-results/helpers.sh
pcompat final; dcompat final
adb logcat -d -v time -s $TAGS > "$R/final-phone-log.txt"
# operation type/state/timestamps are readable; scope, payload and error stay encrypted. Keep local.
adb exec-out run-as com.karr.key cat /data/data/com.karr.key/databases/karr_key_operations.db > "$R/final-phone-operations.db"
adb shell run-as com.karr.key ls /data/data/com.karr.key/databases     # if -wal or -journal files exist, the .db copy may be incomplete
cp "$R/desktop-trace.log" "$R/final-desktop-trace.log"
adb shell rm /sdcard/karr_ui.xml
```

**Do not pull or copy** `karr_key_secure_values.xml`, `~/.karrkey/secure_values.json` or `~/.karrkey/secret.key`. A full `~/.karrkey` backup is only for the owner: it contains the unit keys, so it is secret and never leaves their machines.

### Scrub before showing the remote user or committing

1. VIN and anything decoded from it.
2. BLE/MAC addresses and advertisement / scan-response data.
3. Unit, remote and fob serials, and serial-derived device names.
4. GPS from any source, "Position:" lines, map history, timestamps tied to places.
5. Auth bytes, access keys, key files, any Bluetooth HCI snoop log.
6. Personal names and contact details (owner, neighbours, others).
7. Real screenshots and photos of the unit, vehicle, plate or app. **Never commit them.**
8. Another owner's unit data or keys: do not collect.

The plaintext compat files (`command_compat.xml` / `command_compat.json`) and any raw frame hex can embed the above; treat them as raw and scrub before sharing. Put shareable material only in `~/karr-results/current/redacted/`, written as text summaries. Drop raw frame hex by default, since it can encode VIN or GPS that no pattern search will find. Then check:

```bash
grep -rnEi '([0-9a-f]{2}[:-]){5}[0-9a-f]{2}|\b[A-HJ-NPR-Z0-9]{17}\b|-?[0-9]{1,3}\.[0-9]{4,}' ~/karr-results/current/redacted/
```

No output is necessary but not sufficient: read every file as well.

### Report template

Record: date, unit model (no serial), phone versionName and commit, desktop commit, starting mode, ending mode, keys available.

| Item | Title | Phone | Desktop | Observed on vehicle / reads | Go-ahead given | Restored | Evidence file (local) | Notes |
|---|---|---|---|---|---|---|---|---|
| P1-01 | Settings write | | | | | | | |
| P1-02 | Disable triggers | | | | | | | |
| P1-03 | Ignition gate | | | | n/a | n/a | | |
| P1-04 | Change mode + read-back | | | | | | | |
| P1-05 | Auto mode switch | | | | | | | |
| P1-06 | Clear violations | | | | | n/a | | |
| P1-07 | Remote learn/test/clear | | | | | | | |
| P1-08 | Door/trunk learn | | | | | | | |
| P1-09 | Factory reset / snow | | | | | | | |
| P1-10 | Outputs + bump | | | | | | | |
| P1-11 | Command lock / abort | | | | | | | |
| P1-12 | Lock reply handling | | | | | | | |
| P1-13 | Disconnect, no reconnect | | | | | n/a | | |
| P1-14 | Sweep | | | | | n/a | | |
| P1-15 | Command console | | | | n/a | n/a | | |
| P1-16 | Desktop reconnect | n/a | | | n/a | n/a | | |
| P1-17 | Clear history | | | | | n/a | | |
| P1-18 | Clear map, import/export | | | | | n/a | | |
| P2-01 to P2-11 | one row each | | | | | | | |
| P3-01, P3-02 | one row each | | | | | | | |

Values: **PASS / FAIL / BLOCKED (model, key, setup) / SKIPPED (owner or safety) / NOT TESTED**. Never mark PASS from an on-screen message alone.

---

## (e) HUMAN-IN-THE-LOOP, SAFETY, CLOSE-OUT

### Owner-only actions

- Ignition on/off (say it aloud), doors, hood, trunk, door/trunk wire, fob presses.
- Verifying by eye and ear every lock, unlock, trunk, horn, park-light and OEM output.
- Entering keys, authenticating, accepting phone prompts, toggling Bluetooth, TalkBack and auto-connect.
- Walking out of range. Recovery with fob, key or installer.

### Go-ahead

Per item and per send, as in section 0. Silence, "continue", or an earlier approval is not a go-ahead. STOP conditions and the do-not-fire list are in section 0.

### Lock replies

No reply is possible on DR1 for LOCK and SILENT_LOCK. Judge by the vehicle plus Read unit state and READ_MODE. Do not re-send.

### Close-out, in this order

1. Vehicle starts; lock and unlock work from the fob; mode matches the start; remote learn/test stopped; restored settings and mask match the saved reads.
2. Both auto-connect toggles off (A5 checks).
3. Run "Pull everything". Open a few files to confirm they are not empty.
4. **P1-18 export/import (optional).** Settings > Map > Export, then Import, and inspect the file. It holds **plaintext VIN, GPS and serials**: keep it in the results folder only. `TODO`: note where the phone's save dialog put it.
5. **P1-17 and P1-18 Clear (optional).** Permanent. State what will be erased, get a go-ahead for each. History: Settings > Activity > clear icon, Cancel first, then Clear. Map: Settings > Map > Clear map history (also removes read history). Pass: confirm-gated, Cancel preserves, Clear empties.
6. P2-10 if not done. Remove any non-owned unit key unless its owner wants it kept.
7. Report the table and the redacted summaries.