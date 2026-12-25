#ifndef KARR_UI_H
#define KARR_UI_H

// Stage 1: static screen + button-to-serial logging, via M5Unified.
// Stage 3 (PLAN.md section 11, step 3 / section 9): the static screen is
// replaced by a live, scrollable BLE scan-candidate list. Ui owns polling
// BleClient::candidates() -- it's called from update(), below, rather than
// from main.cpp's loop() -- so all scan-list display state (selection
// index, scroll window, the brief "selected" acknowledgment) lives in one
// place (ui.cpp) instead of being split across two files.
//
// Stage 4 (PLAN.md section 11, step 4 / section 6 items 3-5 / section 9):
// Button A's short press on a scan-list candidate now actually connects
// (via karr::BleClient::connectAndAuthenticate(), a BLOCKING call -- see
// ble_client.h's doc comment for why that's an accepted design choice this
// stage) instead of just logging+acknowledging. Two new persistent/
// transient screens are added on top of stage 3's scan list and
// "acknowledgment" overlay:
//   - Connecting/Discovering/Subscribing/Authenticating: drawn directly,
//     synchronously, from inside the blocking connect call (via a status
//     callback) -- there's no separate update() tick during that call to
//     draw them from.
//   - Ready: persistent once authenticated, shows the unit's mode (and
//     model, if present) -- PLAN.md section 9's state list's furthest
//     point stage 4 reached.
// A failure (at any step) reuses stage 3's brief acknowledgment pattern
// (now generalized to a header+message pair, not just a "Selected ..."
// label) before returning to the live scan list.
//
// Stage 5 (PLAN.md section 11, step 5 / section 8's six read rows):
// replaces the old static Ready screen with a scrollable command menu of
// PLAN.md section 8's six READ-only rows (the two mutating rows,
// LOCK_DOORS/UNLOCK_DOORS, are explicitly out of scope -- stage 6's
// two-press confirm flow), and adds a new persistent Response screen for a
// successful command's hex-dumped payload. Screen state is now Scan ->
// Connecting/Discovering/Subscribing/Authenticating (unchanged, drawn
// synchronously as before) -> CommandMenu -> (on A short press, post-swap --
// see the "Post-stage-6 update" note below) Response
// or a brief failure acknowledgment -> back to CommandMenu, or -- on
// disconnect, prompted or not -- back to Scan, same destination an
// unprompted disconnect already sent the old Ready screen to.
//
// Post-stage-6 update (user request, after real-hardware testing): the
// physical A/B button roles below were swapped end to end -- every role
// that used to fire on Button A now fires on Button B and vice versa (see
// ui.cpp's begin()/update() for the actual swap, including
// setHoldThresh()'s move to the button that now serves the long-press
// "back" role). The bullets below already describe the CURRENT (post-swap)
// mapping, not the original one.
//
// Post-stage-6 update (user request, after real-hardware testing): a new
// Idle screen now sits between the boot splash and the scan list below --
// main.cpp's setup() no longer starts scanning on its own; the scan list
// (and the live "Scanning..." BLE radio activity it implies) only starts
// once the user presses Button A on this new screen. This is ONLY a gate
// on the very first scan after boot -- every later return to the scan
// list (an unprompted disconnect, or the long-A "back" gesture from
// CommandMenu/Response, both described below) is UNCHANGED: it
// still goes straight back to Scan and resumes scanning itself, exactly
// as it already did before this update, not back through Idle again.
//
// Button semantics (PLAN.md section 9), now split by screen:
//   Idle (new, sits before Scan list -- see the paragraph above):
//   - Button A short press: starts scanning and transitions to the scan
//     list below -- the same button that already means "select/connect"
//     on every other screen in this file.
//   - Button B, and Button A long press: no-op -- nothing to move a
//     selection over or back out of yet.
//   Scan list:
//   - Button B short press: move the scan-list selection down, wrapping.
//   - Button A short press: connect to and authenticate with the current
//     candidate (blocking; screen shows progress, then CommandMenu or a
//     brief failure acknowledgment).
//   - Button A long press (>= 700ms): no-op in the scan list (nothing to
//     back out of yet) -- unchanged from stage 1/3.
//   Connecting/Authenticating (i.e. during the blocking call above):
//   - Button A long press cancels the attempt and returns to the scan
//     list, EXCEPT during the single initial NimBLEClient::connect() call
//     itself, which cannot be interrupted mid-call -- see ble_client.h's
//     doc comment on connectAndAuthenticate()'s cancelRequested parameter.
//     A practical corollary, also worth a reviewer's attention: a press
//     that both starts and fully releases while M5.update() isn't being
//     called (i.e. entirely inside that same connect() call, or inside
//     any other single uninterrupted blocking library call this stage
//     makes) is a press M5Unified's edge-detection can miss entirely --
//     polling-based button libraries can only see what's true at the
//     moments they're actually polled.
//   CommandMenu (Part 3 refactor -- now a 2-level category -> operation
//   navigation over the full 49-row recovered catalog, src/command_menu.h's
//   kCommandMenu/kCategories, rather than stage 5's single flat menu):
//     Category list (CommandMenu's top level -- this is where a fresh
//     authentication always lands, and it's also what "back" from Response
//     and from a category's own operation list returns to -- see below):
//     - Button B short press: move the category selection down, wrapping
//       over the 10 fixed categories ("Status", "Settings", "Violations",
//       "Lock & doors", "Mode", "Remotes", "Output tests", "Door learn",
//       "CAN & diag", "Maintenance").
//     - Button A short press: enters the selected category's operation
//       list below (resets that list's own selection to its first row).
//     - Button A long press, or Button PWR: disconnect and return to the
//       scan list -- same meaning the old flat menu's own back always had.
//     - An unprompted disconnect (the unit drops the connection on its
//       own) is detected on the next update() tick and handled the same
//       way regardless of which CommandMenu level is showing: a brief
//       "Disconnected: ..." acknowledgment, then back to the scan list
//       with scanning resumed.
//     Operation list (a category entered -- shows that category's own
//     rows only, windowed/scrolled the same way the category list and
//     every other menu in this file are):
//     - Button B short press: move the selection down, wrapping over just
//       THIS category's own operations (not the full 49-row catalog).
//     - Button A short press: selects the highlighted operation. If that
//       row's `confirm` field is true (today, only the Output tests
//       "Immob" row -- an experimental immobilizer-output test candidate),
//       goes to the new Confirm screen below instead of sending. The two
//       value rows ("Setting #", "Snow mode") go to the ValuePick screen
//       below instead. Every other row (read or mutating) sends immediately -- blocking, up to
//       karr::kCommandTimeoutMs, via karr::BleClient::sendCommand(), with
//       the row's own payload. A read row's success shows the persistent
//       Response screen (below); a mutating row's success instead resolves
//       to a brief "Sent: <label>" acknowledgment and returns to this same
//       operation list. Either kind of failure follows the same handling:
//       a brief "Failed: ..." acknowledgment back to this operation list,
//       UNLESS the failure was actually a disconnect, which instead
//       follows the same "back to scan list" path every other disconnect
//       in this UI takes.
//     - Button A long press, or Button PWR: returns to the category list
//       -- this does NOT disconnect (the one place this screen's back
//       semantics differ from the category list's own, and from every
//       other screen's long-A/PWR meaning in this file).
//   Confirm (new -- reached only from CommandMenu's operation list, only
//   for the one row with confirm == true):
//   - Shows the pending operation's label and the two outcomes below.
//   - Button A short press: confirms and sends the operation, via the same
//     blocking karr::BleClient::sendCommand() path every other row uses --
//     same success/failure handling as above, landing back on CommandMenu's
//     operation list either way (a read's success still shows Response, a
//     disconnect still goes to the scan list, exactly as from the
//     operation list directly).
//   - Button B, Button PWR, or Button A long press: all three cancel,
//     returning to the operation list WITHOUT sending and WITHOUT
//     disconnecting. (B is repurposed as a cancel control here since this
//     screen has no selection for it to move.)
//   - An unprompted disconnect is detected and handled the same way as
//     from CommandMenu -- a unit can drop the connection while this
//     screen is showing just as easily as while any other
//     post-authentication screen is.
//   ValuePick (reached only from CommandMenu's operation list, only for
//   "Setting #" and "Snow mode" -- chooses the one payload byte,
//   src/value_picker.h):
//   - Shows the operation's label, the current value and its position
//     (selector n/22) or range (1-255 hours). Opens on selector 0x00 / 1
//     hour every time.
//   - Button B short press: next value, wrapping.
//   - Button B long press (>= 700ms, acts on release): hours +10, wrapping
//     within 1-255; for selectors, same as a short press.
//   - Button A short press: sends the operation with the chosen byte, via
//     the same blocking path and success/failure handling as every other
//     row (the setting read lands on Response; snow mode, being mutating,
//     on a "Sent" acknowledgment).
//   - Button PWR or Button A long press: cancel, back to the operation list
//     WITHOUT sending and WITHOUT disconnecting.
//   - An unprompted disconnect is detected and handled the same way as
//     from CommandMenu.
//   Response (a successful command's payload; Mode, State, Battery,
//   Firmware, Violations, Inhibits, and Settings are decoded to readable
//   lines at the primary font size via response_decode.h, Serial/VIN show
//   as text, and everything else -- including every new read this
//   refactor added that has no dedicated decoder -- is shown as hex):
//   - Button A short press: dismisses the response and returns to
//     CommandMenu's operation list (the level it was showing before the
//     read was sent -- unaffected by this refactor).
//   - Button B short press: scrolls the decoded view down one page
//     (wrapping to the top from the bottom); a no-op for undecoded
//     responses and when everything already fits on one screen.
//   - Button A long press: disconnect and return to the scan list, same
//     as from CommandMenu -- so a user isn't stuck unable to back all the
//     way out from this screen.
//   - An unprompted disconnect is detected and handled the same way as
//     from CommandMenu, above -- a unit can drop the connection while a
//     response is being read just as easily as while the menu is showing.
// The mutating rows' visual marker (red label/warning-triangle icon in the
// menu, keyed off CommandMenuItem::mutating) is unchanged by this refactor
// and still shown on both CommandMenu levels and on AutoPick.
//
// Post-stage-6 update (user request): a third physical button,
// M5.BtnPWR -- the side/top power button, a full Button_Class object
// with the identical wasPressed()/wasReleased()/wasClicked()/
// wasReleasedAfterHold() API as BtnA/BtnB, auto-enabled on this board by
// the existing bare M5.begin() call (confirmed against the installed
// M5Unified source: "M5Stick C/CPlus: BtnA,BtnB,BtnPWR" is explicitly
// listed as supported) -- is now wired as a dedicated "back" control,
// ADDED ALONGSIDE (not replacing) the long-A back gesture already
// described above on every screen. Its short press (wasClicked() --
// there's no long-vs-short distinction needed for a button that only
// ever does one thing) does, per screen:
//   - Idle: no-op, same as every other button here -- nothing to back
//     out of yet.
//   - Scan: NEW behavior -- stops the scan (karr::BleClient::stopScan())
//     and returns to Idle, the mirror image of Idle's own Button A
//     transition into Scan. There was no "back to Idle from Scan" path
//     before this (the Idle gate itself was only added in the previous
//     round of changes).
//   - CommandMenu / Response: identical to the existing long-A back --
//     disconnect and return to Scan (resuming scanning), via the exact
//     same handleBackToScan() both already call. No new function.
// `ackShowing` gating is NOT uniform across these -- deliberately, after
// an independent review caught that a single blanket rule was wrong for
// one of them:
//   - CommandMenu/Response: NOT gated, matching the existing
//     long-A back gesture's own exemption on these same screens -- a
//     dedicated back control should always work here, including over a
//     brief failure acknowledgment overlay, since these screens would
//     otherwise have nothing else to do until the overlay clears itself.
//   - Scan: IS gated by `!ackShowing`. Scan never had a back gesture
//     before this change, so there's no "stuck" precedent to match (its
//     own ack overlays -- "Connect failed: ...", "Disconnected: ..." --
//     already self-clear in ~1.2s), and NOT gating it let a PWR click
//     the AXP192 power chip had been holding since partway through a
//     blocking handleSelect() call surface right as a "Connect failed:"
//     ack appeared, silently discarding that ack and exiting to Idle when
//     the user most likely only meant to cancel the connect attempt
//     itself. See the Scan branch's own comment in ui.cpp for the full
//     account, including the related same-tick double-fire bug this fix
//     rides along with (PWR-back and the A/B branches used to be two
//     separate if/else-if chains).
// Also added as a second, additional way (alongside the existing long-A
// check) to interrupt a blocking connectAndAuthenticate() call via its
// cancelRequested callback -- see handleSelect()'s own comment below for
// why this was judged a clean addition there.
//
// Hardware caveat worth knowing, not a firmware behavior: HOLDING the
// power button (as opposed to the short click this file reacts to) is
// the AXP192 PMIC's own power-off gesture, handled entirely by the power
// chip itself -- this firmware has no say over it and doesn't need to
// (M5Unified's BtnPWR only ever reports the chip's short-click flag).
//
// Post-stage-6 feature (ground truth: the real Android app's "Auto-connect
// & send" feature, RecoveredWorkflowCatalog.autoConnectOperations /
// AUTO_SWEEP_COOLDOWN_MILLIS -- one combined feature, not two): Idle is now
// a real 2-row menu (same B=move/A=select convention every other menu in
// this file already uses), not a single "press A to scan" prompt:
//   - "Manual scan" (row 0): does exactly what Idle's A press always did --
//     clearCandidates() + startScan() -> Scan.
//   - "Auto-connect & send" (row 1): -> new ScreenState::AutoPick, below.
// Two new screens on top of everything above (unchanged):
//   AutoPick (operation picker): shows a FLAT (not category-nested, unlike
//   CommandMenu's own Part 3 refactor) list of command_menu.h's kCommandMenu
//   rows, filtered to `sweepable == true` (today, every row except the six
//   ChangeMode rows, every LearnDoors row, the Snow mode row, the Setting #
//   row, the Alarm output-test row, and the Immob output-test row -- see
//   command_menu.h's own field doc). Reused as-is, including the
//   mutating-row red/'!' visual marker drawCommandMenu() also uses --
//   deliberately kept here too, since the real app's picker list includes
//   Lock/Unlock with no extra confirmation once the sweep is running, see
//   AutoSweep below, so this is the only warning a user sees before picking
//   one). B moves the selection (skipping non-sweepable rows), A picks it
//   (stores which row was picked and transitions to AutoSweep, which starts
//   scanning immediately). Long-A or PWR cancels back to Idle, same "both
//   back controls work" convention as every other screen -- nothing started.
//   AutoSweep (the running sweep): on every update() tick, looks at
//   BleClient::candidates() (already filtered to nameMatched||serviceMatched
//   candidates by ble_classify.h's own classify(), so nothing further to
//   check there) for one NOT in a 20s-per-address cooldown (the real app's
//   AUTO_SWEEP_COOLDOWN_MILLIS), and if found runs the SAME blocking
//   connect-authenticate-send-disconnect sequence handleSelect()/
//   handleSendCommand() already use (reusing karr::BleClient::
//   connectAndAuthenticate()/sendCommand() the identical way), records a
//   one-line result, stamps that address's cooldown, resumes scanning, and
//   loops. Deliberately has NO mid-attempt cancellation hook (same accepted
//   limitation sendCommand() already has, see ble_client.h) -- long-A/PWR
//   "back" is checked BETWEEN attempts, not during one; see ui.cpp's
//   attemptSweepCandidate()/AutoSweep update() branch for the full
//   reasoning. Back (long-A or PWR) stops scanning, disconnects if a
//   connection happens to be open, and returns to Idle.
// Ground truth, deliberately ported as-is (already flagged to and confirmed
// by the user): picking "Lock and arm"/"Unlock and disarm" on AutoPick and
// starting the sweep means every confirmed candidate the sweep authenticates
// to gets that command sent with NO per-unit confirmation -- there is no
// confirmation step in this flow, same as CommandMenu's own mutating rows
// (per a later explicit user request, CommandMenu no longer has one
// either). This matches the real app's own autoConnectOperations list
// exactly; the red/'!' marker on AutoPick's own rows (inherited from
// drawCommandMenu(), see above) is the only warning surfaced, same as
// upstream.
//
// Later user request (safety guard, a new one-time ScreenState::
// SweepArmConfirm screen): the paragraph above still describes the sweep's
// own PER-UNIT behavior correctly (no per-candidate confirmation once
// running) -- what changed is the single moment the sweep ARMS. AutoPick's A
// press no longer always transitions straight into AutoSweep: it now checks
// command_menu.h's sweepArmNeedsConfirm() (== the picked row's `mutating`)
// on the row it just picked.
//   - false (a read): arms immediately, exactly as before this change --
//     straight into AutoSweep.
//   - true (any mutating row -- ResetToDefault/ClearRemotes/ClearViolations
//     included): instead goes to the new SweepArmConfirm screen, which makes
//     the blast radius explicit (this will send the picked operation to
//     EVERY unit in BLE range, unattended, until stopped) before the sweep
//     is allowed to arm. A arms the sweep (same transition into AutoSweep a
//     read takes directly); B/PWR/long-A cancel back to AutoPick WITHOUT
//     arming, disconnecting, or sending (no connection exists yet at this
//     point, so there is nothing to disconnect).
// This is a SEPARATE screen/state from the existing manual `Confirm` above
// (not a reuse of it): it has its own pending-row variable
// (g_pendingSweepIndex, distinct from Confirm's g_confirmMenuIndex), so the
// manual single-unit immobilizer-test flow is completely unaffected and
// cannot be corrupted by this addition. AutoPick's A-press is the ONLY place
// that arms the sweep (startAutoSweep()), so this is also the only place
// this guard needs to live -- there is no other transition into AutoSweep
// anywhere in this file.

// Logo home screen (user request): the firmware now boots into a persistent
// ScreenState::Logo -- the project logo, a "Karr Key" caption and a small
// "Press A" hint, drawn through the off-screen canvas like every other screen
// (begin() no longer draws a timed splash or delays; it just sets the state
// and update()'s first forced render draws it). It is the top level:
//   Logo: Button A short press enters the menu (Idle, below). Nothing else
//         does anything here (no back from the top level). Does not scan.
//   Idle: Button A long press OR Button PWR short press (the same two back
//         controls every other screen uses) returns to Logo. Idle's own
//         B=cycle / A=select behavior is unchanged.
// Unit events: while connected and idle on the command menu (either level),
// Ui polls for the unit's unsolicited pushes (VEHICLE_EVENT, REMOTE_LEARNT,
// REMOTE_TEST_RECEIVED) and shows each one briefly on the transient overlay.
// Receive-only: there is no menu row or command for them. Unlike the
// phone/desktop apps the M5 keeps NO persistent event feed, by design on a
// two-button device; a push arriving during a command is skipped, and one
// queued on another screen is shown on returning to the menu unless the next
// command's queue drain discards it first.
// Logo redraws only on forced renders (never on the periodic timer) since
// its content is static.

namespace Ui {

// Initializes M5Unified (display + buttons) and draws the initial screen.
// Call once from setup().
void begin();

// Polls buttons and screen state every loop() iteration. Note: THIS CAN
// BLOCK for up to several seconds when Button A is pressed on a scan-list
// candidate (see this header's stage-4 comment above), and -- stage 5 --
// for up to karr::kCommandTimeoutMs (currently 5s, see ble_client.h) when
// Button A is pressed on ANY CommandMenu row, read or mutating -- per a
// later explicit user request, every row now sends on this single press.
// main.cpp's ~10ms loop() cadence is, by design, not maintained during
// either call; KeyCommand::
// poll() (also called from loop()) is deferred for that same duration,
// which is fine since it's just draining an input buffer, not
// time-critical. Unlike the connect call, sendCommand() has no
// cancellation hook, so a command in flight can't be interrupted by a
// long-A press the way Connecting/Authenticating can -- not asked for by
// PLAN.md for this stage, and the much shorter timeout makes it less
// pressing in practice (see ble_client.h's doc comment on sendCommand()).
//
// AutoSweep addition: while ScreenState::AutoSweep is active, a single
// update() call can also run one full connect-authenticate-send-disconnect
// sequence against whichever candidate the sweep picked this tick (see this
// header's "Post-stage-6 feature" comment above) -- same blocking budget as
// handleSelect()+handleSendCommand() combined (connect/auth timeouts plus
// kCommandTimeoutMs), just triggered by the sweep loop itself finding a
// ready candidate instead of a button press.
void update();

} // namespace Ui

#endif // KARR_UI_H
