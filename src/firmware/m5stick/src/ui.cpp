#include "ui.h"

#include <M5Unified.h>

#include <algorithm>
#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "ble_client.h"
#include "assets/logo.h"
#include "command_menu.h"
#include "marquee.h"
#include "mode_change.h"
#include "response_decode.h"
#include "value_picker.h"
#include "vin_decode.h"
#include "log_redact.h"

namespace {

// Part 3 refactor: the menu model (CommandMenuItem, kCommandMenu/
// kCommandMenuCount, kCategories/kCategoryCount, and the sweepable-nav +
// 2-level nav helpers) now lives in the framework-free src/command_menu.*
// (so it's natively unit-tested), not here. Brought into this anonymous
// namespace's unqualified scope so every existing call site below
// (iconForCommand(), drawCommandMenuRows(), attemptSweepCandidate(), etc.)
// keeps working unchanged.
using karr::CommandMenuItem;
using karr::kCommandMenu;
using karr::kCommandMenuCount;
using karr::firstSweepableIndex;
using karr::nextSweepableIndex;
using karr::sanitizeSweepIndex;
using karr::sweepArmNeedsConfirm;
using karr::categoryCount;
using karr::categoryLabel;
using karr::operationCountInCategory;
using karr::masterIndexForCategoryOp;
using karr::ValuePickerMode;
using karr::ValuePickerState;
using karr::pickerCoarse;
using karr::pickerFine;
using karr::pickerPayload;
using karr::pickerPositionLabel;
using karr::pickerValueLabel;
using karr::valuePickerForCommand;

// PLAN.md section 9: Button A long-press threshold (~700ms) for "back".
// Post-stage-6 update (user request, after real-hardware testing): this
// used to be Button B's threshold -- it moved here along with the
// long-press "back" role itself when A/B were swapped end to end (see
// begin()'s own comment on setHoldThresh(), and ui.h's "Post-stage-6
// update" note for the full swap).
constexpr uint32_t kLongPressMs = 700;

// Layout of the scan-list/status/ready screens (StickC Plus). Not specified
// by PLAN.md; chosen to fit the default M5GFX font (setTextSize(1), ~6x8px
// glyphs) with a one-line header above the body. kListTop/kRowHeight are
// both purely vertical and don't depend on screen WIDTH, so the
// post-stage-6 rotation change below (begin()'s doc comment on
// setRotation()) left them unaffected -- see kHexBytesPerLine and the
// scan-list/command-menu row format strings further down for the
// width-dependent constants that change DID force a retune of.
// (kListTop/kRowH and the rest of the layout constants live in the redesign
// block above drawIdle(); the old 14px-row / 20px-top values were retired.)

// How long a brief acknowledgment (a connect failure's reason, or a
// disconnect's reason, PLAN.md section 9/11: "similar to stage 3's
// 'Selected ...' acknowledgment pattern") stays on screen before the
// scan list redraws underneath it. Same mechanism and duration stage 3
// used for "Selected ...", just generalized to a header+message pair and
// reused for more than one kind of outcome -- see showAck() below.
constexpr uint32_t kAckMs = 1200;
// An unsolicited unit event stays up longer than an ack: nobody asked for it,
// its text is a full sentence, and there is no event feed to re-read it from.
constexpr uint32_t kUnitEventMs = 3000;

// The scan list redraws on this cadence rather than every update() call
// (which runs every ~10ms per main.cpp's loop()) -- a full-screen redraw
// that often would be wasted work and visible flicker for a list that only
// changes as new BLE advertisements arrive. A button press, an ack
// expiring, or a Ready-state disconnect still force an immediate redraw
// (see update()).
constexpr uint32_t kRenderIntervalMs = 200;

// Stage 4 (PLAN.md section 11 step 4 / section 9): which persistent
// screen update() is driving. "Connecting"/"Discovering"/"Subscribing"/
// "Authenticating" are NOT separate members here -- they're drawn
// directly and synchronously from inside the blocking
// karr::BleClient::connectAndAuthenticate() call (see drawStatus(), used
// as that call's statusCallback), since there's no update() tick during
// that call to drive a persistent-state draw from.
//
// Stage 5 (PLAN.md section 11 step 5): stage 4's single static `Ready`
// member is replaced by `CommandMenu` (the scrollable six-row read-command
// menu) and a new `Response` member (a successful command's persistent
// hex-dump screen) -- see ui.h's stage-5 header comment for the full
// state/transition picture and button mapping.
//
// Stage 6 (PLAN.md section 11 step 6 / section 9) originally added
// `Confirm`, a two-press confirm screen a mutating CommandMenu row
// (LockDoors/UnlockDoors) went to instead of sending immediately. Per a
// later explicit user request, that detour has been removed: every
// CommandMenu row (read or mutating) now sends on a single short-A press --
// see handleSendCommand()/handleCommandMenuSelect() below. The `Confirm`
// state and its machinery (drawConfirm(), handleConfirmSend()) no longer
// exist in this file.
//
// Post-stage-6 update (user request, after real-hardware testing): adds
// `Idle`, a new persistent screen sitting between the boot splash
// (begin()) and `Scan` -- main.cpp no longer calls
// karr::BleClient::startScan() unconditionally from setup(); update()'s
// Idle branch below calls it itself on the first Button A press after
// boot, see that branch's own comment. This is ONLY a gate on the very
// first scan after boot: handleBackToScan()/handleUnpromptedDisconnect()
// still transition straight back to `Scan` (and resume scanning
// themselves, as before) on every later disconnect -- that existing,
// already-reviewed flow is unchanged.
//
// Auto-connect-&-send feature (ui.h's "Post-stage-6 feature" comment has
// the full picture; ground truth is the real Android app's single combined
// "Auto-connect & send" feature): `Idle` itself is now a real 2-row menu
// (see g_idleIndex/drawIdle()/update()'s Idle branch below), not a single
// "press A to scan" prompt, and its second row leads to these two new
// states: `AutoPick` (operation picker, reuses kCommandMenu's 8 rows) and
// `AutoSweep` (the running sweep).
enum class ScreenState {
  Logo,  // boot home screen: logo + "Karr Key"; A enters Idle (the menu).
  Idle,
  Scan,
  CommandMenu,
  // Part 3 refactor: CommandMenu is itself 2-level (category list, then a
  // category's operation list -- see g_commandMenuLevel below). Confirm is
  // a NEW screen reached only from CommandMenu's operation level, only for
  // the one row whose `confirm` field is true (the immobilizer-output
  // test): A on that row goes here instead of sending immediately; A here
  // confirms and sends (the same handleSendCommand() path every other row
  // uses); B/PWR/long-A cancel back to the operation list WITHOUT
  // disconnecting.
  Confirm,
  // Value picker, reached only from CommandMenu's operation level, only for
  // a row valuePickerForCommand() (value_picker.h) accepts: the user chooses
  // the row's one payload byte before it is sent. B steps, hold-B takes the
  // big step, A sends (same handleSendCommand() path as every other row, with
  // the chosen byte overriding the row's fixed one); PWR/long-A cancel back to
  // the operation list WITHOUT disconnecting.
  ValuePick,
  Response,
  AutoPick,
  // One-time pre-arm confirmation for the auto-sweep (user request, safety
  // guard): reached only from AutoPick's own A-press, and only when the
  // picked row's sweepArmNeedsConfirm() (command_menu.h) is true -- i.e. a
  // mutating operation, which the sweep would otherwise fire at EVERY unit
  // in BLE range, unattended, with no further per-unit confirmation. A read
  // skips this screen entirely and arms AutoSweep immediately, exactly as
  // before this change. Deliberately a SEPARATE screen/state from `Confirm`
  // above (not a reuse/parameterization of it): `Confirm`'s own mutable
  // state (g_confirmMenuIndex) and its manual single-unit immobilizer-test
  // semantics are left completely untouched, so nothing this screen does can
  // corrupt that existing flow -- see g_pendingSweepIndex's own doc comment
  // for this screen's own, independent pending-operation storage. A on this
  // screen arms the sweep (proceeds into AutoSweep exactly as a read would
  // have gone directly); B/PWR/long-A cancel back to AutoPick WITHOUT
  // arming, disconnecting, or sending (no connection exists yet at this
  // point in the flow, so there is nothing to disconnect and no unprompted-
  // disconnect check is needed here, unlike `Confirm`).
  SweepArmConfirm,
  AutoSweep,
};

ScreenState g_state = ScreenState::Logo;

// Latest candidates, as last polled from BleClient::candidates() (already
// RSSI-descending). Owned here, not in ble_client.h, since the scan-list
// selection below is only meaningful relative to this snapshot.
std::vector<karr::BleCandidate> g_candidates;

// Review correction carried over from stage 3 (MEDIUM, stage 3 review):
// the selection used to be a plain index into g_candidates, but that list
// is a fresh RSSI-sorted copy taken on every poll (see update()) -- as
// RSSI changes, candidates can reorder between polls, so a fixed index
// silently points at a different device over time. Tracking the selected
// candidate by its stable MAC address instead, and resolving it back to
// whatever index it's at in the current snapshot, fixes both the display
// glitch AND (now that A actually connects, stage 4; post-stage-6 A/B
// swap -- see ui.h's "Post-stage-6 update" note) the much worse
// "connected to the wrong unit" risk a stale index would create.
std::string g_selectedAddress; // empty = no selection yet; defaults to row 0.

// Generalized from stage 3's single g_ackLabel: a brief two-line
// acknowledgment, shown for kAckMs. Used for a connect failure's reason
// and for a Ready-state disconnect's reason (PLAN.md section 9's "similar
// to stage 3's acknowledgment pattern" instruction) -- NOT for a
// successful connect, which transitions straight to the persistent Ready
// screen instead (see handleSelect()).
std::string g_ackHeader;
std::string g_ackMessage;
uint32_t g_ackUntilMs = 0;

// Set by handleSelect() on a successful karr::ConnectStatus::Authenticated
// result; g_readyMode is displayed by drawCommandMenu()'s header line.
// g_readyHasModel/g_readyModel (the unit's model byte, if present) are not
// shown; the violation-inhibit and settings decodes need them (the door bit
// and the settings layout differ by model).
karr::KarrDeviceMode g_readyMode = karr::KarrDeviceMode::Unconfigured;
bool g_readyHasModel = false;
uint8_t g_readyModel = 0;

// Part 3 refactor: CommandMenu is now a 2-level category -> operation
// navigation over command_menu.h's kCommandMenu/kCategories (moved out of
// this file, see the `using` block above).
//
// Which sub-level CommandMenu is currently showing.
enum class CommandMenuLevel {
  Category,  // top: the 10 category rows (kCategories).
  Operation, // a category entered: that category's own operation rows.
};
CommandMenuLevel g_commandMenuLevel = CommandMenuLevel::Category;

// Selected row in the category list (an index into kCategories, 0-based).
size_t g_categoryIndex = 0;

// Selected row WITHIN the currently entered category's operation list
// (0-based, relative to that category -- NOT a raw kCommandMenu index;
// masterIndexForCategoryOp(g_categoryIndex, g_opIndexInCategory) maps it to
// one when needed, e.g. in handleCommandMenuSelect()).
size_t g_opIndexInCategory = 0;

// The kCommandMenu row awaiting a Confirm-screen decision (set by
// handleCommandMenuSelect() when the selected row's `confirm` is true, read
// by drawConfirm()/handleConfirmSend() below). Not used for any row with
// confirm == false -- those send immediately, never visiting Confirm.
size_t g_confirmMenuIndex = 0;

// The ValuePick screen's current choice, and the kCommandMenu row it is
// choosing for (its label/command/mutating drive the send). Both set by
// handleCommandMenuSelect() on every entry, so the picker always reopens on
// the row's default.
ValuePickerState g_valuePicker;
size_t g_valuePickMenuIndex = 0;

// Idle's own 2-row menu (ui.h's "Post-stage-6 feature" comment). A plain
// fixed array + index -- this menu never changes size or order at runtime
// either.
const char* const kIdleMenu[] = {"Scan", "Auto"};
constexpr size_t kIdleMenuCount = sizeof(kIdleMenu) / sizeof(kIdleMenu[0]);
size_t g_idleIndex = 0;

// AutoPick's own selection into kCommandMenu (ui.h's "Post-stage-6 feature"
// comment) -- kept separate from CommandMenu's own g_categoryIndex/
// g_opIndexInCategory (Part 3 refactor) even though both ultimately index
// the same kCommandMenu array, since the two screens' selections are
// logically independent (e.g. re-opening AutoPick shouldn't jump to
// wherever a previous, unrelated CommandMenu session happened to leave its
// own selection, and vice versa). Unlike CommandMenu, AutoPick stays a
// FLAT list (no category nav) over just the sweepable subset -- see ui.h's
// "Post-stage-6 feature" comment.
size_t g_autoPickIndex = 0;

// Which kCommandMenu row AutoPick picked -- the operation AutoSweep repeats
// against every candidate it authenticates to. Set once, by
// handleAutoPickSelect() below, when AutoPick transitions to AutoSweep; read
// (never written) by attemptSweepCandidate()/drawAutoSweep() for as long as
// the sweep runs. An index into the same fixed kCommandMenu array, same
// reasoning as g_autoPickIndex above -- simplest option that doesn't need
// its own copy of a CommandMenuItem.
size_t g_sweepCommandIndex = 0;

// The kCommandMenu row awaiting a decision on the NEW SweepArmConfirm
// screen (set by update()'s AutoPick A-press branch when
// sweepArmNeedsConfirm() is true for the picked row; read by
// drawSweepArmConfirm() and the SweepArmConfirm button branch below).
// Deliberately a SEPARATE variable from g_confirmMenuIndex (the manual
// immobilizer Confirm screen's own pending-row storage) and from
// g_sweepCommandIndex (only written once a sweep is actually armed) -- this
// screen's "what am I about to arm" and CommandMenu's Confirm's "what am I
// about to send" must never be able to read or clobber each other's state.
size_t g_pendingSweepIndex = 0;

// How long an address stays exempt from a fresh sweep attempt after one
// just finished with it, PLAN.md ground-truth section's "20-second-per-
// address cooldown (the real app's AUTO_SWEEP_COOLDOWN_MILLIS)" -- keeps
// the sweep rotating through different units in range instead of
// immediately reconnecting to the one it just finished.
constexpr uint32_t kSweepCooldownMs = 20000;

// address -> millis() timestamp of the last attempt against it (NOT a
// precomputed expiry) -- same "elapsed, not deadline" wraparound-safety
// idiom ble_client.cpp's own auth/command wait loops use (comparing
// `millis() - stamp` rather than `millis() > stamp + budget`), for the
// same reason (millis() wraps every ~49.7 days). Simple map, not pruned --
// same "no staleness pruning required yet" reasoning g_candidates itself
// was given (ble_client.cpp), and this firmware's expected candidate-list
// sizes make that a non-concern. Cleared at the start of every fresh sweep
// (startAutoSweep() below) -- a cooldown timestamp from a previous sweep,
// possibly many minutes ago, has no bearing on a brand new one, same "start
// fresh" reasoning BleClient::clearCandidates() itself was added for.
std::map<std::string, uint32_t> g_sweepCooldowns;

// Live sweep status, shown by drawAutoSweep() -- PLAN.md's own brief leaves
// the exact wording to this stage's judgment ("keep it simple, this is a
// tiny screen"); a running count plus the single most recent one-line
// result (success-with-summary, or the failure reason) was judged enough,
// not a scrollable history -- there's no real estate on this display for
// one anyway, and the serial log (every attempt is also Serial.printf'd,
// see attemptSweepCandidate()) is the place to go look at the full history
// if that's ever needed.
size_t g_sweepCount = 0;
std::string g_sweepLastResult;

// Set by attemptSweepCandidate()'s own cancelRequested lambda when a
// long-A/PWR press lands WHILE a connect attempt is blocking (see that
// function's doc comment for the independent-review correction this
// exists for) -- checked and cleared right after runSweepTick() returns,
// in update()'s AutoSweep branch, since the plain BtnA/BtnPWR edge check
// used everywhere else in this file only sees state as of THIS tick's own
// M5.update() call, before runSweepTick() (and the blocking attempt inside
// it) ever ran.
bool g_sweepStopRequested = false;

// Independent-review correction: runSweepTick() used to call
// BleClient::candidates() (a mutex take + a full vector copy + a
// std::stable_sort) on EVERY update() tick while AutoSweep is active --
// unlike drawScanList()'s own candidate poll (update()'s main render
// dispatch, which only copies on a frame that's actually about to render),
// this function was being called on every ~10ms loop() tick regardless,
// so that cost ran roughly 100x/sec for no benefit: a candidate becoming
// eligible a few hundred ms later makes no practical difference against
// this sweep's multi-second connect/auth/send budgets. Rate-limited to the
// same kRenderIntervalMs cadence the rest of this file already uses for
// "don't do this on every single tick" throttling.
uint32_t g_sweepLastCandidatePollMs = 0;

// Set by handleSendCommand() on a successful karr::CommandResult; displayed
// by drawResponse(). g_responseLabel is the menu row's label (not the raw
// QtCommand), so the Response screen reads the same way the menu row that
// produced it did.
std::string g_responseLabel;
std::vector<uint8_t> g_responsePayload;
// True when the current response came from QtCommand::ReadVin -- lets
// drawResponse() show the offline VIN decode (vin_decode.h) as an extra line.
bool g_responseIsVin = false;
// Which read produced the current response, so drawResponse() can show a
// decoded view (response_decode.h) instead of raw hex. Generic falls back to
// the text/VIN/hex rendering.
enum class ResponseKind : uint8_t {
  Generic,
  Mode,
  State,
  Battery,
  Firmware,
  Violations,
  ViolationInhibit,
  Settings,
  CanReadFlag,
  CanErrors,
  Remotes,
  SpecificSetting,
};
ResponseKind g_responseKind = ResponseKind::Generic;
// First visible display row of the decoded Response view (see
// responseDecodedRows()); reset to 0 whenever a new Response is shown.
int g_responseScroll = 0;

// How many hex byte-pairs ("FF ") drawResponse() puts on one line. Originally
// chosen conservatively, not computed from exact font metrics: the display
// was 240px wide and M5GFX's default font at setTextSize(1) is roughly 6px/
// glyph (~40 columns), and "FF " is 3 columns -- 8 bytes/line (24 columns)
// left a healthy margin below that ~40-column estimate rather than trying
// to land exactly on it.
//
// Post-stage-6 update (user request, after real-hardware testing): the
// display rotated from 240x135 landscape to 135x240 portrait (see begin()'s
// doc comment on setRotation()), roughly HALVING the usable width (135/240
// ~= 0.56, so ~22-23 columns at the same 6px/glyph estimate instead of ~40).
// Halved 8 -> 4 bytes/line (12 columns) along with it, to keep the same
// kind of healthy margin below the new, narrower column estimate instead of
// leaving the old value to immediately start wrapping mid-byte on the
// narrower screen. Flagged for a reviewer to retune against the real screen
// the same way the original value was, if 4 looks too conservative (or not
// conservative enough) once this is on hardware with a real response (and
// the new rotation) to look at.
constexpr size_t kHexBytesPerLine = 6;  // size-1 hex lines: 6 bytes = 108px (see drawResponse()).

uint32_t g_lastRenderMs = 0;
bool g_forceRender = true; // forces the very first frame to draw.

// Off-screen double-buffer (user request, after real-hardware testing: the
// user saw a visible black-flash-then-redraw on every periodic/forced
// redraw). Every one of this file's screen-drawing functions (everything
// below except the one-shot boot splash in begin(), which isn't part of
// this periodic-redraw problem and is left drawing straight to
// M5.Display, unchanged) used to call M5.Display.fillScreen() directly on
// the LIVE panel and then draw new content on top of it, every single
// time it redrew -- visible on real hardware as a flash, regardless of
// whether the content actually changed. Drawing into this sprite instead,
// then pushing the completed frame to the real panel in one
// pushSprite() call (see update()'s single centralized push, and
// drawStatus()'s own self-contained push -- both below), means the user
// only ever sees a complete, already-composed frame, never a
// blank-then-redrawing one, however often this redraws.
//
// Bound to M5.Display as its push target via the constructor (verified
// against the installed M5GFX source,
// .pio/libdeps/m5stick-c-plus/M5GFX/src/M5GFX.h / lgfx/v1/LGFX_Sprite.hpp
// -- M5Canvas is just `m5gfx::M5Canvas : public lgfx::LGFX_Sprite`, and
// LGFX_Sprite's pushSprite(x, y) overload pushes to the parent passed
// here, not to a separately-named target). Sized to the full post-rotation
// panel (135x240 portrait, see begin()'s doc comment on setRotation()) --
// a single full-screen buffer, not a smaller content-only one, since
// EVERY screen in this file (including each one's own header line) was
// hit by the same flash, not just the scrollable body below the header.
//
// RAM cost: 135*240 pixels * 2 bytes/pixel (RGB565, set explicitly via
// setColorDepth(16) in begin() below -- M5GFX's typical default, but set
// explicitly here rather than assumed) = 64,800 bytes, allocated once at
// boot (createSprite() in begin()) and held for the firmware's whole
// lifetime, never freed/recreated. See begin()'s createSprite() call for
// the actual allocation and this stage's real measured RAM%.
M5Canvas canvas(&M5.Display);

// Review correction (MEDIUM, independent review of the canvas/flicker
// fix): set false if createSprite() ever fails in begin(). Checked at the
// very top of update() -- see its own comment -- to stop the firmware
// dead rather than silently continue with a canvas that has no backing
// buffer. Without this, every canvas.* draw call below would quietly
// no-op (confirmed against the real LGFX_Sprite source: a 0x0 sprite
// clips away every draw and pushSprite() pushes nothing), leaving the
// screen frozen on whatever was last actually shown on the real panel
// (the boot splash) while button handling kept running underneath with
// zero visual feedback -- including firing a mutating command blind, with
// no visible confirmation of what was about to happen or what did.
bool g_canvasReady = true;

std::string displayLabel(const karr::BleCandidate& candidate) {
  return candidate.name.empty() ? candidate.address : candidate.name;
}

// Resolves g_selectedAddress back to an index in the CURRENT g_candidates
// snapshot. Falls back to row 0 if there's no selection yet, or if the
// previously selected address isn't in this snapshot -- which now legitimately
// happens when staleness pruning (BleClient::candidates()) drops a unit that
// has left range, so the selection resets to row 0.
size_t resolveSelectedIndex() {
  if (g_candidates.empty()) {
    return 0;
  }
  if (!g_selectedAddress.empty()) {
    for (size_t i = 0; i < g_candidates.size(); ++i) {
      if (g_candidates[i].address == g_selectedAddress) {
        return i;
      }
    }
  }
  return 0;
}

void moveSelectionDown() {
  if (g_candidates.empty()) {
    g_selectedAddress.clear();
    return;
  }
  const size_t current = resolveSelectedIndex();
  const size_t next = (current + 1) % g_candidates.size();
  g_selectedAddress = g_candidates[next].address;
}

// moveCommandMenuSelectionDown()/firstSweepableIndex()/nextSweepableIndex()/
// sanitizeSweepIndex() moved to src/command_menu.* (Part 3 refactor) -- see
// the `using` block near the top of this namespace. CommandMenu's own B
// handler is now inline in update() (it has to branch on
// g_commandMenuLevel to cycle either the category list or the current
// category's operation list), so there's no longer a single
// moveCommandMenuSelectionDown() to call.

// The command menu's header line (drawCommandMenu()) needs to show *which*
// mode the unit reported -- short display labels only, no
// `KarrUnitModel`-style validation (that's stage 3/4's auth.h note,
// unrelated to this). Exhaustive over karr::KarrDeviceMode's 8 values
// (lib/karr_protocol/auth.h) with a trailing fallback so -Wall/-Wextra
// doesn't warn about a (here, unreachable) missing return.
const char* modeLabel(karr::KarrDeviceMode mode) {
  switch (mode) {
    case karr::KarrDeviceMode::Installer:
      return "INSTALLER";
    case karr::KarrDeviceMode::Dealer:
      return "DEALER";
    case karr::KarrDeviceMode::User:
      return "USER";
    case karr::KarrDeviceMode::NoSale:
      return "NO_SALE";
    case karr::KarrDeviceMode::Bca:
      return "BCA";
    case karr::KarrDeviceMode::Valet:
      return "VALET";
    case karr::KarrDeviceMode::Bootload:
      return "BOOTLOAD";
    case karr::KarrDeviceMode::Unconfigured:
      return "UNCONFIGURED";
  }
  return "UNKNOWN";
}

void showAck(const std::string& header, const std::string& message,
             uint32_t durationMs = kAckMs) {
  g_ackHeader = header;
  g_ackMessage = message;
  g_ackUntilMs = millis() + durationMs;
}

// Checks for one unsolicited unit push (see BleClient::pollUnsolicited()) and,
// if there is one, shows its decoded line on the transient overlay. Returns
// true if the screen needs a redraw.
bool showPendingUnitEvent() {
  karr::QtCommand command;
  std::vector<uint8_t> payload;
  if (!karr::BleClient::pollUnsolicited(command, payload)) {
    return false;
  }
  // Type and length only -- never payload bytes (REMOTE_LEARNT carries fob
  // bytes; same redaction rule as the response log).
  Serial.printf("[ui] unit event: code=%u, %u byte(s)\n", static_cast<unsigned>(command),
                static_cast<unsigned>(payload.size()));
  std::vector<std::string> lines;
  if (command == karr::QtCommand::VehicleEvent) {
    lines = karr::decodeVehicleEventResponse(payload);
  } else if (command == karr::QtCommand::RemoteLearnt) {
    lines = karr::decodeRemoteLearntResponse(payload);
  } else {
    lines = karr::decodeRemoteTestReceivedResponse(payload);
  }
  // "Unit event" rather than the app's per-type headings: "Remote learned" and
  // "Vehicle event" do not fit the title width.
  showAck("Unit event", lines.front(), kUnitEventMs);
  return true;
}

// ===========================================================================
// VISUAL REDESIGN (presentation only) -- design system + rendering helpers.
//
// Direction (user): bigger text, fewer words, real icons, keep the existing
// high contrast (white on black; red for danger). Everything from here down to
// drawAutoSweep() is rendering only; no state, input, or protocol logic lives
// in this region.
//
// FONT SIZES (M5GFX default Font0: 6x8 px/glyph at size 1; size N = 6N x 8N):
//   size 2 = 12x16 px  -> screen titles, menu row labels, button labels, the
//                         big hero text on Ack/Status/Sweep screens. This is
//                         the "primary" size; it holds (135-4-4)/12 = 10
//                         columns at x=4 (11 glyph cells wide counting the
//                         unused right margin).
//   size 1 = 6x8 px    -> only DENSE/SECONDARY content that cannot be size 2:
//                         hex dump + VIN string + VIN decode (Response),
//                         RSSI dBm number (Scan row), long free-text reasons
//                         (Ack/Status/Sweep detail), footer key hints.
//   size 4 = 24x32 px  -> the single big "tried" counter on AutoSweep.
// All text goes through drawTextAt()/drawWrapped(), which use drawString():
// that call CLIPS at the sprite edge and never auto-wraps, so an over-long
// string can at worst be cut off -- it can never wrap onto and overprint the
// next element. Every string is additionally pre-truncated with fitText() to
// the column budget computed from the live canvas width.
//
// COLORS: white-on-black (unchanged); selected row = black-on-white bar;
// danger (mutating) = red text/icon on black, and black-on-red bar when
// selected (unchanged scheme, now also paired with a warning triangle);
// status icons: green check, red cross, yellow warning.
//
// ICON BOX: every icon is designed on an 18x18 grid and scaled by an exact
// integer factor (18 -> 1x, 36 -> 2x, 54 -> 3x) via iconU(); the warning
// triangle is parametric (any size, 14 in rows). Icons never draw outside
// their (x, y, s, s) box, so they cannot bleed into adjacent text.
// ===========================================================================

constexpr int kGlyphW = 6;  // Font0 glyph advance at size 1.

// Text sizes (see above).
constexpr int kTextTitle = 2;
constexpr int kTextBody = 2;
constexpr int kTextSmall = 1;
constexpr int kTextHuge = 4;

constexpr int32_t kMargin = 4;
constexpr int32_t kTextH2 = 8 * kTextBody;  // 16 px tall at size 2.
constexpr int32_t kLineH1 = 12;             // size-1 line pitch (8px glyph + 4px leading).

// Header bar: icon (18) at y=3..20, title (16 tall) at y=4..19, separator
// line at y=22; list content starts at kListTop=26.
//   header budget: 0..23 bar, 26 top margin of content.
constexpr int32_t kHeaderH = 24;
constexpr int32_t kListTop = 26;
constexpr int32_t kHeaderIconY = 3;
constexpr int32_t kHeaderTextY = 4;
constexpr int32_t kHeaderTextXWithIcon = 28;  // 4 + 18 icon + 6 gap.
constexpr int32_t kHeaderRightEdge = 114;     // titles must end here; chevrons live at x>=118.

// Menu / scan rows: 26 px tall. 16 px text centered (dy=5), 18 px icon (dy=4).
// Rows that fit = (240 - kListTop) / kRowH = 214 / 26 = 8 (ends at y=234).
constexpr int32_t kRowH = 26;
constexpr int32_t kRowTextDy = (kRowH - kTextH2) / 2;  // 5
constexpr int32_t kIconBox = 18;
constexpr int32_t kRowIconDy = (kRowH - kIconBox) / 2;  // 4
constexpr int32_t kIconX = 5;                           // icon column x=5..22
constexpr int32_t kLabelX = 28;                         // label column starts here
constexpr int32_t kWarnSize = 14;
constexpr int32_t kWarnX = 135 - kMargin - kWarnSize;  // 117; warn triangle x=117..130
constexpr int32_t kWarnDy = (kRowH - kWarnSize) / 2;   // 6
// Label column x=28..(kWarnX-2=115): (115-28)/12 = 7 chars max (7*12=84 -> ends x=112).
constexpr size_t kRowLabelMaxChars =
    static_cast<size_t>((kWarnX - 2 - kLabelX) / (kGlyphW * kTextBody));

// Scan row: left column = RSSI bars + dBm number (x=4..27), name at x=30:
// (135-30-3)/12 = 8 chars max (ends x=126).
constexpr int32_t kScanNameX = 30;
constexpr size_t kScanNameMaxChars = static_cast<size_t>((135 - kScanNameX - 3) / (kGlyphW * kTextBody));

using Color = int;  // M5GFX TFT_* constants are plain ints (RGB565).

enum class Icon {
  None,
  Scan,    // magnifier
  Auto,    // lightning bolt
  Lock,    // closed padlock
  Unlock,  // open padlock
  Trunk,   // car (side view)
  Alarm,   // bell
  Gear,    // gear
  Info,    // circled "i"
  Tag,     // tag with lines (VIN)
  Arrow,   // right arrow
  Back,    // left arrow
  Check,   // check mark
  Cross,   // x mark
  Warn,    // warning triangle with "!"
};

// Scales a coordinate/length designed on the 18-grid to icon size `s`;
// non-zero values never collapse to 0.
int32_t iconU(int32_t v, int32_t s) {
  return v == 0 ? 0 : std::max<int32_t>(1, v * s / kIconBox);
}

// Filled warning triangle with a punched-out "!" (bg color), in a box of
// s x s at (x, y). Parametric (not tied to the 18-grid) so it can be 14px in
// rows and 54px on the ack screen.
void drawIconWarn(int32_t x, int32_t y, int32_t s, Color fg, Color bg) {
  const int32_t cx = x + s / 2;
  canvas.fillTriangle(cx, y, x, y + s - 1, x + s - 1, y + s - 1, fg);
  // 1px black border around the triangle (user request): invisible against
  // an unselected row's black background, but crisply defines the yellow
  // triangle's edge against the white bar of a SELECTED row -- fixing the
  // soft yellow-on-white edge that comes from the icon deliberately not
  // inverting with the row.
  canvas.drawTriangle(cx, y, x, y + s - 1, x + s - 1, y + s - 1, TFT_BLACK);
  const int32_t bw = std::max<int32_t>(2, s / 7);
  canvas.fillRect(cx - bw / 2, y + s * 4 / 14, bw, std::max<int32_t>(2, s * 5 / 14), bg);
  canvas.fillRect(cx - bw / 2, y + s * 10 / 14, bw, bw, bg);
}

// A thick line as two triangles (vertical thickness `th`), 18-grid coords.
void iconStroke(int32_t X, int32_t Y, int32_t s, int x0, int y0, int x1, int y1, int th, Color c) {
  const int32_t ax = X + iconU(x0, s), ay = Y + iconU(y0, s);
  const int32_t bx = X + iconU(x1, s), by = Y + iconU(y1, s);
  const int32_t t = iconU(th, s);
  canvas.fillTriangle(ax, ay, bx, by, bx, by + t, c);
  canvas.fillTriangle(ax, ay, bx, by + t, ax, ay + t, c);
}

// Draws `icon` inside the (X, Y, s, s) box. `bg` is only used to punch holes
// (keyhole, gear hub, ...) and must match what is behind the icon.
void drawIcon(Icon icon, int32_t X, int32_t Y, int32_t s, Color fg, Color bg) {
  auto U = [s](int32_t v) { return iconU(v, s); };
  auto R = [&](int x, int y, int w, int h, Color c) {
    canvas.fillRect(X + U(x), Y + U(y), U(w), U(h), c);
  };
  auto Tri = [&](int x0, int y0, int x1, int y1, int x2, int y2, Color c) {
    canvas.fillTriangle(X + U(x0), Y + U(y0), X + U(x1), Y + U(y1), X + U(x2), Y + U(y2), c);
  };
  auto Circ = [&](int cx, int cy, int r, Color c) {
    canvas.fillCircle(X + U(cx), Y + U(cy), U(r), c);
  };

  switch (icon) {
    case Icon::None:
      break;
    case Icon::Scan:  // magnifier: ring (c=7,7 r=6) + diagonal handle to (17,17)
      Circ(7, 7, 6, fg);
      Circ(7, 7, 4, bg);
      Tri(10, 12, 12, 10, 17, 15, fg);
      Tri(10, 12, 17, 15, 15, 17, fg);
      break;
    case Icon::Auto:  // bold lightning bolt (hands-free), 5 filled triangles
      Tri(8, 0, 14, 0, 11, 7, fg);
      Tri(8, 0, 11, 7, 8, 10, fg);
      Tri(8, 0, 3, 10, 8, 10, fg);
      Tri(11, 7, 15, 7, 8, 10, fg);
      Tri(15, 7, 6, 17, 8, 10, fg);
      break;
    case Icon::Lock:  // closed padlock
      R(5, 1, 8, 9, fg);   // shackle outer
      R(7, 3, 4, 7, bg);   // shackle hole
      R(3, 8, 12, 9, fg);  // body
      R(8, 11, 2, 3, bg);  // keyhole
      break;
    case Icon::Unlock:  // open padlock: shackle raised, right leg gone
      R(5, 0, 8, 7, fg);
      R(7, 2, 6, 5, bg);
      R(3, 8, 12, 9, fg);
      R(8, 11, 2, 3, bg);
      break;
    case Icon::Trunk:  // car side view
      R(1, 9, 16, 5, fg);                      // lower body
      Tri(3, 9, 6, 3, 13, 3, fg);              // cabin (two triangles = trapezoid)
      Tri(3, 9, 13, 3, 16, 9, fg);
      R(6, 4, 3, 4, bg);                       // windows
      R(10, 4, 3, 4, bg);
      Circ(5, 13, 4, bg);                      // wheel arches
      Circ(13, 13, 4, bg);
      Circ(5, 13, 3, fg);                      // wheels
      Circ(13, 13, 3, fg);
      Circ(5, 13, 1, bg);                      // hubs
      Circ(13, 13, 1, bg);
      break;
    case Icon::Alarm:  // bell
      R(8, 0, 2, 3, fg);                       // nub
      Circ(9, 7, 5, fg);                       // dome
      Tri(4, 8, 14, 8, 17, 14, fg);            // flare
      Tri(4, 8, 17, 14, 1, 14, fg);
      R(1, 14, 16, 2, fg);                     // rim
      Circ(9, 16, 1, fg);                      // clapper
      break;
    case Icon::Gear:
      Circ(9, 9, 6, fg);
      R(7, 0, 4, 3, fg);                       // N, S, W, E teeth
      R(7, 15, 4, 3, fg);
      R(0, 7, 3, 4, fg);
      R(15, 7, 3, 4, fg);
      R(2, 2, 3, 3, fg);                       // diagonal teeth
      R(13, 2, 3, 3, fg);
      R(2, 13, 3, 3, fg);
      R(13, 13, 3, 3, fg);
      Circ(9, 9, 2, bg);                       // hub
      break;
    case Icon::Info:
      Circ(9, 9, 8, fg);
      R(8, 4, 2, 2, bg);                       // dot
      R(7, 7, 3, 1, bg);                       // top serif
      R(8, 7, 2, 7, bg);                       // stem
      R(7, 13, 4, 1, bg);                      // foot serif
      break;
    case Icon::Tag:
      Tri(0, 9, 6, 3, 6, 15, fg);              // pointed end
      R(6, 3, 11, 13, fg);
      Circ(5, 9, 1, bg);                       // string hole
      R(9, 7, 6, 2, bg);                       // text lines
      R(9, 11, 4, 2, bg);
      break;
    case Icon::Arrow:
      R(1, 7, 10, 4, fg);
      Tri(9, 3, 9, 15, 17, 9, fg);
      break;
    case Icon::Back:
      R(7, 7, 10, 4, fg);
      Tri(9, 3, 9, 15, 1, 9, fg);
      break;
    case Icon::Check:
      iconStroke(X, Y, s, 2, 9, 7, 14, 3, fg);
      iconStroke(X, Y, s, 7, 14, 16, 4, 3, fg);
      break;
    case Icon::Cross:
      iconStroke(X, Y, s, 2, 1, 15, 14, 3, fg);
      iconStroke(X, Y, s, 2, 14, 15, 1, 3, fg);
      break;
    case Icon::Warn:
      drawIconWarn(X, Y, s, fg, bg);
      break;
  }
}

// ----- text helpers --------------------------------------------------------

void drawTextAt(int32_t x, int32_t y, const std::string& s, int size, Color fg, Color bg,
                textdatum_t datum = textdatum_t::top_left) {
  canvas.setTextSize(size);
  canvas.setTextColor(fg, bg);
  canvas.setTextDatum(datum);
  canvas.drawString(s.c_str(), x, y);
  canvas.setTextDatum(textdatum_t::top_left);
}

void drawCentered(int32_t y, const std::string& s, int size, Color fg, Color bg) {
  drawTextAt(canvas.width() / 2, y, s, size, fg, bg, textdatum_t::top_center);
}

std::string fitText(const std::string& s, size_t maxChars) {
  return s.size() > maxChars ? s.substr(0, maxChars) : s;
}

// ----- Highlighted-row marquee ---------------------------------------------
// Long list labels are truncated on every row except the highlighted one,
// which scrolls horizontally so the whole label can be read. marqueeSlice()
// itself is pure and host-tested; the scroll clock is owned here. We remember
// WHICH label is currently scrolling so moving the highlight to a different
// long row restarts it from the beginning; update() also clears g_marqueeLabel
// on any screen change, so returning to a menu restarts the highlighted row's
// scroll rather than resuming mid-word. Two rows with identical labels don't
// restart between each other, which is harmless (the text scrolls the same).
constexpr uint32_t kMarqueeHoldMs = 900;  // hold at the start before scrolling
constexpr uint32_t kMarqueeStepMs = 400;  // advance one glyph this often -- a
                                          // multiple of the 200ms render tick,
                                          // so every glyph dwells evenly and a
                                          // late frame can't skip a step
constexpr size_t kMarqueeGap = 3;         // spaces between loop end and restart
std::string g_marqueeLabel;               // label now scrolling ("" = none)
uint32_t g_marqueeStartMs = 0;            // millis() when it began scrolling

// Visible text for a list row's label. Only the selected row scrolls, and
// only when its label overflows the column; every other case is a plain
// truncation, identical to the previous behavior.
std::string rowLabel(const std::string& label, size_t maxChars, bool selected) {
  if (!selected) return fitText(label, maxChars);
  if (label.size() <= maxChars) {
    g_marqueeLabel.clear();  // the highlighted row fits -- nothing scrolls
    return label;
  }
  const uint32_t now = millis();
  if (label != g_marqueeLabel) {  // highlight moved to a different long label
    g_marqueeLabel = label;
    g_marqueeStartMs = now;
  }
  return karr::marqueeSlice(label, maxChars, now - g_marqueeStartMs,
                            kMarqueeHoldMs, kMarqueeStepMs, kMarqueeGap);
}

// Columns available at size `size` for text starting at x (right margin kMargin).
size_t maxColsAt(int32_t x, int size) {
  return static_cast<size_t>(
      std::max<int32_t>(1, (canvas.width() - x - kMargin) / (kGlyphW * size)));
}

// ----- Response decoded view helpers --------------------------------------
// Decoded lines (Mode/State/Battery/Firmware/Violations) are drawn at the
// primary size (kTextBody = 2), which is only ~10 columns wide on this 135px
// display, so each decoded line is word-wrapped into display rows; scrolling
// moves over those rows.
constexpr int32_t kResponseBodyTop = 44;
constexpr int32_t kResponseRowPitch = kTextH2 + 6;

std::vector<std::string> wrapToCols(const std::string& line, size_t cols) {
  std::vector<std::string> rows;
  std::string cur;
  size_t i = 0;
  while (i < line.size()) {
    size_t j = line.find(' ', i);
    if (j == std::string::npos) j = line.size();
    std::string word = line.substr(i, j - i);
    i = j + 1;
    if (word.empty()) continue;
    while (word.size() > cols) {  // hard-split an over-long word
      if (!cur.empty()) {
        rows.push_back(cur);
        cur.clear();
      }
      rows.push_back(word.substr(0, cols));
      word = word.substr(cols);
    }
    if (cur.empty()) {
      cur = word;
    } else if (cur.size() + 1 + word.size() <= cols) {
      cur += ' ' + word;
    } else {
      rows.push_back(cur);
      cur = word;
    }
  }
  if (!cur.empty() || rows.empty()) rows.push_back(cur);
  return rows;
}

std::vector<std::string> decodeForKind() {
  switch (g_responseKind) {
    case ResponseKind::Mode: return karr::decodeModeResponse(g_responsePayload);
    case ResponseKind::State: return karr::decodeStateResponse(g_responsePayload);
    case ResponseKind::Battery: return karr::decodeBatteryResponse(g_responsePayload);
    case ResponseKind::Firmware: return karr::decodeFirmwareResponse(g_responsePayload);
    case ResponseKind::Violations: return karr::decodeViolationsResponse(g_responsePayload);
    case ResponseKind::ViolationInhibit:
      return karr::decodeViolationInhibitResponse(g_responsePayload, g_readyHasModel,
                                                  g_readyModel);
    case ResponseKind::Settings:
      return karr::decodeSettingsResponse(g_responsePayload, g_readyHasModel, g_readyModel);
    case ResponseKind::CanReadFlag: return karr::decodeCanReadFlagResponse(g_responsePayload);
    case ResponseKind::CanErrors: return karr::decodeCanErrorsResponse(g_responsePayload);
    case ResponseKind::Remotes: return karr::decodeRemotesResponse(g_responsePayload);
    case ResponseKind::SpecificSetting:
      return karr::decodeSpecificSettingResponse(g_responsePayload, g_readyHasModel,
                                                 g_readyModel);
    case ResponseKind::Generic: break;
  }
  return {};
}

std::vector<std::string> responseDecodedRows() {
  const std::vector<std::string> lines = decodeForKind();
  const size_t cols = maxColsAt(kMargin, kTextBody);
  std::vector<std::string> rows;
  for (const std::string& l : lines) {
    const std::vector<std::string> w = wrapToCols(l, cols);
    rows.insert(rows.end(), w.begin(), w.end());
  }
  return rows;
}

int responseRowCapacity() {
  return std::max<int32_t>(1, (canvas.height() - 28 - kResponseBodyTop) / kResponseRowPitch);
}

int responseMaxScroll(size_t rowCount) {
  return std::max<int>(0, static_cast<int>(rowCount) - responseRowCapacity());
}

bool startsWith(const std::string& s, const char* prefix) {
  return s.rfind(prefix, 0) == 0;
}

// Hard-wraps `text` into at most `maxLines` lines of `maxCols` columns and
// draws them one drawString() per line (no reliance on auto-wrap). Returns the
// y just below the last line drawn.
int32_t drawWrapped(int32_t x, int32_t y, const std::string& text, int size, Color fg, Color bg,
                    size_t maxCols, size_t maxLines, int32_t lineH) {
  size_t pos = 0;
  size_t line = 0;
  while (pos < text.size() && line < maxLines) {
    drawTextAt(x, y, text.substr(pos, maxCols), size, fg, bg);
    pos += maxCols;
    y += lineH;
    ++line;
  }
  return y;
}

// Per user request: ALL rows use one uniform scheme regardless of danger --
// white text on black, inverting to black-on-white when selected. Danger
// (a mutating row) is signalled SOLELY by the yellow warning icon in
// drawMenuRow(), which is deliberately NOT inverted with the row (it stays
// yellow in both states). This replaced an earlier orange-text / black-on-
// orange-bar danger scheme that the user found hard to read in daylight.
struct RowColors {
  Color fg;
  Color bg;
};

RowColors rowColors(bool selected) {
  if (selected) return {TFT_BLACK, TFT_WHITE};
  return {TFT_WHITE, TFT_BLACK};
}

// Rows that fit below the header, from the LIVE canvas height and the CURRENT
// row height (never a stale constant): (240 - 26) / 26 = 8.
size_t rowsThatFit() {
  return static_cast<size_t>(std::max<int32_t>(1, (canvas.height() - kListTop) / kRowH));
}

// Stateless scroll window (same math as before the redesign): keeps
// `selectedPos` inside [start, start+maxRows) and never leaves empty rows at
// the bottom.
size_t scrollWindowStart(size_t selectedPos, size_t count, size_t maxRows) {
  size_t start = 0;
  if (count > maxRows) {
    if (selectedPos >= maxRows) {
      start = selectedPos - maxRows + 1;
    }
    if (start + maxRows > count) {
      start = count - maxRows;
    }
  }
  return start;
}

// Header: [icon] title, separator line. Titles are clipped to end by x=114 so
// they cannot touch the scroll chevrons (x>=118).
void drawHeaderBar(Icon icon, const std::string& title) {
  int32_t x = kMargin;
  if (icon != Icon::None) {
    drawIcon(icon, kMargin, kHeaderIconY, kIconBox, TFT_WHITE, TFT_BLACK);
    x = kHeaderTextXWithIcon;
  }
  const size_t maxChars = static_cast<size_t>((kHeaderRightEdge - x) / (kGlyphW * kTextTitle));
  drawTextAt(x, kHeaderTextY, fitText(title, maxChars), kTextTitle, TFT_WHITE, TFT_BLACK);
  canvas.drawFastHLine(0, kHeaderH - 2, canvas.width(), TFT_WHITE);
}

// Scroll indicators in the header's right corner (x=118..130, y=3..20).
void drawScrollChevrons(bool canUp, bool canDown) {
  if (canUp) {
    canvas.fillTriangle(124, 3, 118, 10, 130, 10, TFT_WHITE);
  }
  if (canDown) {
    canvas.fillTriangle(124, 20, 118, 13, 130, 13, TFT_WHITE);
  }
}

Icon iconForCommand(const CommandMenuItem& item) {
  switch (item.command) {
    case karr::QtCommand::ReadState:
      return Icon::Info;
    case karr::QtCommand::ReadMode:
      return Icon::Gear;
    case karr::QtCommand::ReadVin:
    case karr::QtCommand::ReadSerial:
      return Icon::Tag;
    case karr::QtCommand::ReadFirmwareVersion:
    case karr::QtCommand::ReadAllSettings:
      return Icon::Gear;
    case karr::QtCommand::ReadViolations:
    case karr::QtCommand::ReadViolationInhibit:
      return Icon::Alarm;
    case karr::QtCommand::LockDoors:
      return Icon::Lock;
    case karr::QtCommand::UnlockDoors:
      return Icon::Unlock;
    case karr::QtCommand::VehicleControl:
      // Output selector 0x07 (EnumQTOutputs Output_Alarm) sounds the siren;
      // every other VehicleControl row here is the trunk-pop output.
      if (!item.payload.empty() && item.payload.front() == 0x07) {
        return Icon::Alarm;
      }
      return Icon::Trunk;
    case karr::QtCommand::AlarmTrigger:
      return Icon::Alarm;
    case karr::QtCommand::ChangeMode:
      return Icon::Arrow;
    default:
      return Icon::Info;
  }
}

// One icon + short-label row. Row box: x=0..134, y..y+25.
//   icon col  x=5..22   (18px box, y+4..y+21)
//   label     x=28..112 (<=7 chars @ size 2, y+5..y+20)
//   warn tri  x=117..130 (14px, y+6..y+19) -- only for mutating rows.
void drawMenuRow(int32_t y, Icon icon, const char* label, bool selected, bool danger) {
  const RowColors c = rowColors(selected);
  canvas.fillRect(0, y, canvas.width(), kRowH, c.bg);
  drawIcon(icon, kIconX, y + kRowIconDy, kIconBox, c.fg, c.bg);
  drawTextAt(kLabelX, y + kRowTextDy, rowLabel(label, kRowLabelMaxChars, selected), kTextBody, c.fg, c.bg);
  if (danger) {
    // Danger icon is ALWAYS yellow triangle + black "!", in BOTH selected
    // and unselected states -- it deliberately does NOT invert with the row
    // (user request). With all row text now uniform white, this yellow icon
    // is the ONLY danger signal, so it stays a fixed, high-visibility
    // yellow/black regardless of the row's selection colors.
    drawIconWarn(kWarnX, y + kWarnDy, kWarnSize, TFT_YELLOW, TFT_BLACK);
  }
}

// Short unit-mode label for the CommandMenu header (<= 9 chars at x=4).
const char* modeShortLabel(karr::KarrDeviceMode mode) {
  switch (mode) {
    case karr::KarrDeviceMode::Installer:
      return "INSTALL";
    case karr::KarrDeviceMode::Dealer:
      return "DEALER";
    case karr::KarrDeviceMode::User:
      return "USER";
    case karr::KarrDeviceMode::NoSale:
      return "NO SALE";
    case karr::KarrDeviceMode::Bca:
      return "BCA";
    case karr::KarrDeviceMode::Valet:
      return "VALET";
    case karr::KarrDeviceMode::Bootload:
      return "BOOT";
    case karr::KarrDeviceMode::Unconfigured:
      return "UNSET";
  }
  return "?";
}

// ----- Logo (boot home screen) ---------------------------------------------
// Logo (scaled 0.9x from karr::kLogoWidth/kLogoHeight, never hardcoded) centered
// horizontally at a 12px top margin, "Karr Key" caption (size 2) 10px below it,
// with the current 80x210 asset the
// logo ends y=201, caption y=211..226 (< 240). Drawn through
// the canvas, and only on forced renders (see update()'s render gate).
void drawLogo() {
  canvas.fillScreen(TFT_BLACK);
  constexpr float kLogoScale = 0.9f;
  constexpr int32_t kLogoTopMargin = 12;
  const int32_t logoW = static_cast<int32_t>(karr::kLogoWidth * kLogoScale);
  const int32_t logoH = static_cast<int32_t>(karr::kLogoHeight * kLogoScale);
  canvas.drawPng(karr::kLogoPng, karr::kLogoPngLength, (canvas.width() - logoW) / 2,
                 kLogoTopMargin, 0, 0, 0, 0, kLogoScale, kLogoScale);
  const int32_t captionY = kLogoTopMargin + logoH + 10;
  drawCentered(captionY, "Karr Key", kTextTitle, TFT_WHITE, TFT_BLACK);
}

// ----- Idle ----------------------------------------------------------------
// Two big cards, each: 54px icon over a size-2 label.
//   vertical: header 0..23 | card0 y=30..127 | gap 6 | card1 y=134..231 (h=98
//   each, from the live height: (240-30-8-6)/2) | 8px bottom margin.
//   horizontal: card x=4..130 (w=127); icon x=40..93 centered; label centered.
//   inside a card: icon y+10..y+63, label y+70..y+85 (<= card height 98).
// Selected card = solid white (black content); unselected = 2px white frame.
void drawIdle() {
  canvas.fillScreen(TFT_BLACK);
  drawHeaderBar(Icon::None, "KARR");

  const int32_t cardX = kMargin;
  const int32_t cardW = canvas.width() - 2 * kMargin;
  const int32_t firstY = kListTop + 4;
  const int32_t gap = 6;
  const int32_t cardH = (canvas.height() - firstY - 8 - gap) / 2;
  constexpr int32_t kBigIcon = 54;

  const Icon icons[kIdleMenuCount] = {Icon::Scan, Icon::Auto};
  for (size_t i = 0; i < kIdleMenuCount; ++i) {
    const int32_t y = firstY + static_cast<int32_t>(i) * (cardH + gap);
    const bool selected = (i == g_idleIndex);
    const Color fg = selected ? TFT_BLACK : TFT_WHITE;
    const Color bg = selected ? TFT_WHITE : TFT_BLACK;
    canvas.fillRect(cardX, y, cardW, cardH, bg);
    if (!selected) {
      canvas.drawRect(cardX, y, cardW, cardH, TFT_WHITE);
      canvas.drawRect(cardX + 1, y + 1, cardW - 2, cardH - 2, TFT_WHITE);
    }
    drawIcon(icons[i], cardX + (cardW - kBigIcon) / 2, y + 10, kBigIcon, fg, bg);
    drawTextAt(cardX + cardW / 2, y + 10 + kBigIcon + 6, kIdleMenu[i], kTextBody, fg, bg,
               textdatum_t::top_center);
  }
}

// ----- Scan list -----------------------------------------------------------
// RSSI -> 0..4 bars.
int rssiBars(int rssi) {
  if (rssi >= -55) return 4;
  if (rssi >= -67) return 3;
  if (rssi >= -80) return 2;
  if (rssi >= -90) return 1;
  return 0;
}

// Row: left column x=4..27 = 4 signal bars (x=4..25, y+2..y+13) over the dBm
// number (size 1, y+16..y+23, up to "-100" = 24px -> x=4..27); name at x=30
// (<= 8 chars @ size 2 -> ends x=126).
void drawScanRow(int32_t y, const karr::BleCandidate& cand, bool selected) {
  const RowColors c = rowColors(selected);
  canvas.fillRect(0, y, canvas.width(), kRowH, c.bg);

  const int bars = rssiBars(cand.rssi);
  const int32_t base = y + 13;
  for (int i = 0; i < 4; ++i) {
    const int32_t h = 2 + i * 3;  // 2,5,8,11 -> tallest top at y+3
    const int32_t bx = kMargin + i * 6;
    if (i < bars) {
      canvas.fillRect(bx, base - h + 1, 4, h, c.fg);
    } else {
      canvas.fillRect(bx, base, 4, 1, c.fg);  // empty bar = baseline tick
    }
  }
  drawTextAt(kMargin, y + 16, std::to_string(cand.rssi), kTextSmall, c.fg, c.bg);
  drawTextAt(kScanNameX, y + kRowTextDy, rowLabel(displayLabel(cand), kScanNameMaxChars, selected),
             kTextBody, c.fg, c.bg);
}

void drawScanList() {
  canvas.fillScreen(TFT_BLACK);
  const size_t shown = std::min<size_t>(g_candidates.size(), 99);
  drawHeaderBar(Icon::Scan, "Scan " + std::to_string(shown));

  if (g_candidates.empty()) {
    // Big magnifier + "Scanning": icon y=50..103, text y=116..131.
    drawIcon(Icon::Scan, (canvas.width() - 54) / 2, 50, 54, TFT_WHITE, TFT_BLACK);
    drawCentered(116, "Scanning", kTextBody, TFT_WHITE, TFT_BLACK);
    return;
  }

  const size_t selectedIndex = resolveSelectedIndex();
  const size_t maxRows = rowsThatFit();
  const size_t windowStart = scrollWindowStart(selectedIndex, g_candidates.size(), maxRows);
  const size_t windowEnd = std::min(g_candidates.size(), windowStart + maxRows);

  for (size_t i = windowStart; i < windowEnd; ++i) {
    const int32_t y = kListTop + static_cast<int32_t>(i - windowStart) * kRowH;
    drawScanRow(y, g_candidates[i], i == selectedIndex);
  }
  drawScrollChevrons(windowStart > 0, windowEnd < g_candidates.size());
}

// ----- Status (connecting) -------------------------------------------------
// Steps come from ble_client's fixed status strings ("Connecting...",
// "Discovering service...", "Subscribing...", "Authenticating...").
int statusStep(const std::string& status) {
  if (startsWith(status, "Connect")) return 1;
  if (startsWith(status, "Discover")) return 2;
  if (startsWith(status, "Subscri")) return 3;
  if (startsWith(status, "Authent")) return 4;
  return 0;
}

// Transient status screen, drawn SYNCHRONOUSLY from inside the blocking
// connect call (see original rationale in git history): it pushes the canvas
// itself because it is not reached through update()'s render dispatch.
//   vertical: header 0..23 | icon y=34..87 | step name y=98..113 (size 2) |
//   4 step dots y=125..135 | detail (size 1, <=4 lines of 12px) y=150..197.
//   horizontal: everything centered or at x=4 with <=21 cols.
void drawStatus(const std::string& header, const std::string& detail) {
  canvas.fillScreen(TFT_BLACK);
  drawHeaderBar(Icon::Auto, "Link");
  drawIcon(Icon::Scan, (canvas.width() - 54) / 2, 34, 54, TFT_WHITE, TFT_BLACK);

  const int step = statusStep(header);
  const char* shortNames[] = {"", "Connect", "Discover", "Subscribe", "Auth"};
  std::string name;
  if (step > 0) {
    name = shortNames[step];
  } else {
    name = header;
    while (!name.empty() && name.back() == '.') name.pop_back();
    name = fitText(name, maxColsAt(kMargin, kTextBody));
  }
  drawCentered(98, name, kTextBody, TFT_WHITE, TFT_BLACK);

  const int32_t dotGap = 22;
  const int32_t dotsX = (canvas.width() - 3 * dotGap) / 2;
  for (int i = 1; i <= 4; ++i) {
    const int32_t cx = dotsX + (i - 1) * dotGap;
    if (i <= step) {
      canvas.fillCircle(cx, 130, 5, TFT_WHITE);
    } else {
      canvas.drawCircle(cx, 130, 5, TFT_WHITE);
    }
  }

  drawWrapped(kMargin, 150, detail, kTextSmall, TFT_WHITE, TFT_BLACK,
              maxColsAt(kMargin, kTextSmall), 4, kLineH1);
  canvas.pushSprite(0, 0);
}

// Transient "working" screen drawn SYNCHRONOUSLY right before a blocking
// sendCommand(), for the same reason drawStatus() exists for the blocking
// connect: sendCommand() blocks the loop task for up to kCommandTimeoutMs with
// no update() tick in between, so without this the previous screen would just
// sit frozen for the whole send (and, for a CHANGE_MODE, through two
// back-to-back reads). Pushes the canvas itself since it is not reached through
// update()'s render dispatch. `header` is the top-bar title, `action` the big
// verb ("Sending"/"Verifying"), `detail` the small line under it (the command
// label / what is being checked).
void drawWorking(const std::string& header, const std::string& action,
                 const std::string& detail) {
  canvas.fillScreen(TFT_BLACK);
  drawHeaderBar(Icon::Arrow, header);
  drawIcon(Icon::Arrow, (canvas.width() - 54) / 2, 34, 54, TFT_WHITE, TFT_BLACK);
  drawCentered(98, action, kTextBody, TFT_WHITE, TFT_BLACK);
  drawWrapped(kMargin, 150, detail, kTextSmall, TFT_WHITE, TFT_BLACK,
              maxColsAt(kMargin, kTextSmall), 4, kLineH1);
  canvas.pushSprite(0, 0);
}

// Consume any button event latched during a blocking BLE call so it can't fire
// an unintended action on the next update() tick. Matters specifically for
// BtnPWR: the AXP192 latches its own short-click flag independently of
// M5.update()'s polling cadence (see attemptSweepCandidate()'s note), so a PWR
// click that happens during the block otherwise survives to the next tick --
// and update()'s PWR "back" handling is not even gated by the post-send ack
// overlay, so it would act immediately. (A BtnA/BtnB press fully within the
// block is instead silently lost, since M5.update() never ran during the block
// to see it -- harmless either way.) One M5.update() here reads and clears the
// AXP192 latch; its result is deliberately discarded. A press the user is still
// holding when this runs is left alone -- it registers normally on release.
void drainLatchedButtonsAfterBlockingSend() { M5.update(); }

// ----- Ack overlay ---------------------------------------------------------
// Headers are the short strings passed to showAck(): "Sent", "Failed",
// "Offline". Icon is chosen from that header (presentation only).
//   vertical: icon y=24..77 | headline y=90..105 (size 2) |
//   message y=118.. (size 2 if it fits one line, else size 1 x <=8 lines -> <=214).
void drawAckScreen() {
  canvas.fillScreen(TFT_BLACK);
  const int32_t iconX = (canvas.width() - 54) / 2;
  if (startsWith(g_ackHeader, "Sent")) {
    drawIcon(Icon::Check, iconX, 24, 54, TFT_GREEN, TFT_BLACK);
  } else if (startsWith(g_ackHeader, "Failed")) {
    drawIcon(Icon::Cross, iconX, 24, 54, TFT_ORANGE, TFT_BLACK);
  } else if (startsWith(g_ackHeader, "Offline")) {
    drawIcon(Icon::Warn, iconX, 24, 54, TFT_YELLOW, TFT_BLACK);
  } else {
    drawIcon(Icon::Info, iconX, 24, 54, TFT_WHITE, TFT_BLACK);
  }
  drawCentered(90, fitText(g_ackHeader, maxColsAt(kMargin, kTextTitle)), kTextTitle, TFT_WHITE,
               TFT_BLACK);
  if (g_ackMessage.size() <= maxColsAt(kMargin, kTextBody)) {
    drawCentered(118, g_ackMessage, kTextBody, TFT_WHITE, TFT_BLACK);
  } else {
    drawWrapped(kMargin, 118, g_ackMessage, kTextSmall, TFT_WHITE, TFT_BLACK,
                maxColsAt(kMargin, kTextSmall), 8, kLineH1);
  }
}

// ----- Command menu (2-level category -> operation) / AutoPick -----------
// Shared windowed-row renderer for kCommandMenu (AutoPick, unchanged below;
// CommandMenu's own two levels below reuse the same underlying primitives
// -- drawMenuRow()/scrollWindowStart()/drawScrollChevrons() -- rather than
// this specific function, since each level iterates a different subset).
// `sweepOnly` (AutoPick): skip non-sweepable rows; windowing is over the
// FILTERED list, `selectedIndex` stays a raw kCommandMenu index.
//
// Mutating-row warning (safety property, unchanged in intent, stronger now):
// red icon+label (red bar with black content when selected) PLUS a filled
// warning triangle at the right edge of the row.
//
// Scroll check: maxRows = rowsThatFit() = (canvas.height() - 26) / 26 = 8 at
// the live 240px height; a 49-row category's operation list can therefore
// scroll, and scrollWindowStart() keeps the selected position inside the
// window.
//
// `visible` is a std::vector, not a stack array sized by kCommandMenuCount:
// kCommandMenuCount now lives in command_menu.cpp (Part 3 refactor) as an
// ordinary `extern const size_t`, not a compile-time constant from this
// translation unit's point of view, so it can no longer size a fixed-size
// local array here.
void drawCommandMenuRows(size_t selectedIndex, bool sweepOnly = false) {
  const size_t maxRows = rowsThatFit();

  std::vector<size_t> visible;
  visible.reserve(kCommandMenuCount);
  size_t selectedPos = 0;
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    if (sweepOnly && !kCommandMenu[i].sweepable) {
      continue;
    }
    if (i == selectedIndex) {
      selectedPos = visible.size();
    }
    visible.push_back(i);
  }

  const size_t windowStart = scrollWindowStart(selectedPos, visible.size(), maxRows);
  const size_t windowEnd = std::min(visible.size(), windowStart + maxRows);

  for (size_t pos = windowStart; pos < windowEnd; ++pos) {
    const size_t i = visible[pos];
    const int32_t y = kListTop + static_cast<int32_t>(pos - windowStart) * kRowH;
    drawMenuRow(y, iconForCommand(kCommandMenu[i]), kCommandMenu[i].label, i == selectedIndex,
                kCommandMenu[i].mutating);
  }
  drawScrollChevrons(windowStart > 0, windowEnd < visible.size());
}

// Category-row icon (presentation only -- categories aren't mutating
// themselves, so there's no danger marker here, unlike operation rows).
Icon iconForCategory(size_t categoryIndex) {
  switch (categoryIndex) {
    case 0: return Icon::Info;    // Status
    case 1: return Icon::Gear;    // Settings
    case 2: return Icon::Alarm;   // Violations
    case 3: return Icon::Lock;    // Lock & doors
    case 4: return Icon::Arrow;   // Mode
    case 5: return Icon::Tag;     // Remotes
    case 6: return Icon::Trunk;   // Output tests
    case 7: return Icon::Unlock;  // Door learn
    case 8: return Icon::Gear;    // CAN & diag
    case 9: return Icon::Gear;    // Maintenance
    default: return Icon::Info;
  }
}

// CommandMenu's top level: the 10 category rows (kCategories), reusing the
// same windowed-row primitives drawCommandMenuRows() above and
// drawOperationListRows() below both build on.
void drawCategoryListRows(size_t selectedIndex) {
  const size_t maxRows = rowsThatFit();
  const size_t count = categoryCount();
  const size_t windowStart = scrollWindowStart(selectedIndex, count, maxRows);
  const size_t windowEnd = std::min(count, windowStart + maxRows);

  for (size_t pos = windowStart; pos < windowEnd; ++pos) {
    const int32_t y = kListTop + static_cast<int32_t>(pos - windowStart) * kRowH;
    drawMenuRow(y, iconForCategory(pos), categoryLabel(pos), pos == selectedIndex, false);
  }
  drawScrollChevrons(windowStart > 0, windowEnd < count);
}

// CommandMenu's second level: the operations within ONE entered category
// (categoryIndex), windowed exactly like every other menu here.
// `selectedOpIndex` is relative to this category (0-based), same indexing
// g_opIndexInCategory itself uses.
void drawOperationListRows(size_t categoryIndex, size_t selectedOpIndex) {
  const size_t maxRows = rowsThatFit();
  const size_t count = operationCountInCategory(categoryIndex);
  const size_t windowStart = scrollWindowStart(selectedOpIndex, count, maxRows);
  const size_t windowEnd = std::min(count, windowStart + maxRows);

  for (size_t pos = windowStart; pos < windowEnd; ++pos) {
    const size_t masterIndex = masterIndexForCategoryOp(categoryIndex, pos);
    const int32_t y = kListTop + static_cast<int32_t>(pos - windowStart) * kRowH;
    drawMenuRow(y, iconForCommand(kCommandMenu[masterIndex]), kCommandMenu[masterIndex].label,
                pos == selectedOpIndex, kCommandMenu[masterIndex].mutating);
  }
  drawScrollChevrons(windowStart > 0, windowEnd < count);
}

void drawCommandMenu() {
  canvas.fillScreen(TFT_BLACK);
  if (g_commandMenuLevel == CommandMenuLevel::Category) {
    drawHeaderBar(Icon::None, modeShortLabel(g_readyMode));
    drawCategoryListRows(g_categoryIndex);
  } else {
    drawHeaderBar(Icon::None, categoryLabel(g_categoryIndex));
    drawOperationListRows(g_categoryIndex, g_opIndexInCategory);
  }
}

// Confirm: the one-row detour for an operation whose `confirm` field is
// true (today, only the Output tests "Immob" row -- VehicleControl,
// payload {0x02}). Shows the pending operation's label and the two
// possible next presses; A sends it via the same handleSendCommand() path
// every other row uses, anything else cancels back to the operation list
// (handled in update(), not here -- this function only draws).
void drawConfirm() {
  canvas.fillScreen(TFT_BLACK);
  const CommandMenuItem& item = kCommandMenu[g_confirmMenuIndex];
  drawHeaderBar(Icon::Warn, "Confirm");
  const int32_t iconX = (canvas.width() - 54) / 2;
  drawIcon(Icon::Warn, iconX, 30, 54, TFT_YELLOW, TFT_BLACK);
  drawCentered(94, fitText(item.label, maxColsAt(kMargin, kTextTitle)), kTextTitle, TFT_WHITE,
               TFT_BLACK);
  drawCentered(130, "A = confirm", kTextBody, TFT_WHITE, TFT_BLACK);
  drawCentered(160, "B / PWR /", kTextSmall, TFT_WHITE, TFT_BLACK);
  drawCentered(174, "hold A = cancel", kTextSmall, TFT_WHITE, TFT_BLACK);
}

// ValuePick: the row's label, where the choice sits (position or range), the
// chosen value word-wrapped at the primary size, and the button hints.
void drawValuePick() {
  canvas.fillScreen(TFT_BLACK);
  drawHeaderBar(Icon::None, kCommandMenu[g_valuePickMenuIndex].label);
  drawCentered(32, pickerPositionLabel(g_valuePicker), kTextSmall, TFT_WHITE, TFT_BLACK);
  // Cap the wrapped value so it can never reach the button-hint band at
  // y=194 (the sibling confirm screens bound their variable text the same
  // way). From y=52 at kResponseRowPitch, six rows stay clear (the sixth ends
  // ~y178); a seventh would land at y=184 and overprint the hints. All 22
  // current selector labels wrap to <= 5 rows (see specific_setting_options.cpp's
  // length note), so this only guards a future long/renamed label -- which it
  // truncates on screen rather than letting it corrupt the hints.
  int32_t y = 52;
  const std::vector<std::string> valueRows =
      wrapToCols(pickerValueLabel(g_valuePicker), maxColsAt(kMargin, kTextBody));
  constexpr size_t kMaxValueRows = 6;
  const size_t rowsToDraw =
      valueRows.size() < kMaxValueRows ? valueRows.size() : kMaxValueRows;
  for (size_t i = 0; i < rowsToDraw; ++i) {
    drawCentered(y, valueRows[i], kTextBody, TFT_YELLOW, TFT_BLACK);
    y += kResponseRowPitch;
  }
  const bool numeric = g_valuePicker.mode == ValuePickerMode::Numeric;
  drawCentered(194, numeric ? "B:+1  holdB:+10" : "B:next", kTextSmall, TFT_WHITE, TFT_BLACK);
  drawCentered(208, "A:send  PWR:back", kTextSmall, TFT_WHITE, TFT_BLACK);
  drawCentered(222, "hold A:back", kTextSmall, TFT_WHITE, TFT_BLACK);
}

void drawAutoPick() {
  canvas.fillScreen(TFT_BLACK);
  drawHeaderBar(Icon::Auto, "Auto");
  drawCommandMenuRows(g_autoPickIndex, true);
}

// One-time pre-arm confirmation before AutoSweep starts with a MUTATING
// picked operation (see ScreenState::SweepArmConfirm's own doc comment).
// Deliberately its own draw function, reading g_pendingSweepIndex, NOT a
// parameterized call into drawConfirm() (which reads the unrelated
// g_confirmMenuIndex) -- same "two independent screens, two independent
// pending-row variables" separation the state enum's own comment describes.
// Makes the blast radius explicit, stronger wording than drawConfirm()'s own
// single-unit "A = confirm": this is about to fire at EVERY unit in range,
// unattended, until the sweep is stopped.
void drawSweepArmConfirm() {
  canvas.fillScreen(TFT_BLACK);
  const CommandMenuItem& item = kCommandMenu[g_pendingSweepIndex];
  drawHeaderBar(Icon::Warn, "Arm sweep");
  const int32_t iconX = (canvas.width() - 54) / 2;
  drawIcon(Icon::Warn, iconX, 28, 54, TFT_YELLOW, TFT_BLACK);
  drawCentered(86, fitText(item.label, maxColsAt(kMargin, kTextBody)), kTextBody, TFT_YELLOW,
               TFT_BLACK);
  drawWrapped(kMargin, 108, "Sends to EVERY unit in BT range, unattended, until stopped.",
              kTextSmall, TFT_WHITE, TFT_BLACK, maxColsAt(kMargin, kTextSmall), 5, kLineH1);
  drawCentered(182, "A = arm sweep", kTextBody, TFT_WHITE, TFT_BLACK);
  drawCentered(208, "B / PWR /", kTextSmall, TFT_WHITE, TFT_BLACK);
  drawCentered(222, "hold A = cancel", kTextSmall, TFT_WHITE, TFT_BLACK);
}

// ----- Response ------------------------------------------------------------
// Review correction carried over (PLAN.md section 8): "obviously text" =
// every byte printable ASCII; anything else falls back to hex.
bool isObviouslyText(const std::vector<uint8_t>& payload) {
  if (payload.empty()) {
    return false;
  }
  return std::all_of(payload.begin(), payload.end(),
                      [](uint8_t b) { return b >= 0x20 && b <= 0x7E; });
}

// How many hex byte-pairs ("FF ") go on one size-1 line: 6 bytes = 18 cols =
// 108px (x=4..111) leaving margin; a separate "+N more" line replaces the old
// append-to-last-line scheme so it can never overflow the width.
//
//   vertical: header 0..23 | byte count (size 1) y=28..35 | body from y=44 |
//   footer separator y=212, icons y=216..233.
//   body: hex rows = (212-44)/12 = 14 lines (last one reserved for "+N more"
//   when truncating); text/VIN: quoted string (size 2 if <=10 cols, else size
//   1 wrapped at 21 cols, <=6 lines) then VIN decode (size 1, <=4 lines).
//   Worst case ends at 44+6*12+6+4*12 = 170 < 212.
void drawResponse() {
  canvas.fillScreen(TFT_BLACK);
  drawHeaderBar(Icon::Check, g_responseLabel);
  // The check icon is green for "success" (header helper draws it white;
  // repaint in green over the same box).
  drawIcon(Icon::Check, kMargin, kHeaderIconY, kIconBox, TFT_GREEN, TFT_BLACK);

  drawTextAt(kMargin, 28, std::to_string(g_responsePayload.size()) + " bytes", kTextSmall,
             TFT_WHITE, TFT_BLACK);

  constexpr int32_t kBodyTop = 44;
  const int32_t footerTop = canvas.height() - 28;

  bool scrollable = false;
  if (g_responseKind != ResponseKind::Generic) {
    const std::vector<std::string> rows = responseDecodedRows();
    const int capacity = responseRowCapacity();
    const int maxScroll = responseMaxScroll(rows.size());
    g_responseScroll = std::min(std::max(g_responseScroll, 0), maxScroll);
    scrollable = maxScroll > 0;
    const size_t first = static_cast<size_t>(g_responseScroll);
    for (int r = 0; r < capacity && first + static_cast<size_t>(r) < rows.size(); ++r) {
      drawTextAt(kMargin, kBodyTop + r * kResponseRowPitch,
                 fitText(rows[first + static_cast<size_t>(r)], maxColsAt(kMargin, kTextBody)),
                 kTextBody, TFT_WHITE, TFT_BLACK);
    }
    if (scrollable) {
      // Compact position indicator, right-aligned on the byte-count row.
      const int last = std::min<int>(static_cast<int>(rows.size()), g_responseScroll + capacity);
      const std::string pos = std::to_string(last) + "/" + std::to_string(rows.size());
      drawTextAt(canvas.width() - kMargin - static_cast<int32_t>(pos.size()) * kGlyphW, 28, pos,
                 kTextSmall, TFT_WHITE, TFT_BLACK);
    }
  } else if (g_responsePayload.empty()) {
    drawTextAt(kMargin, kBodyTop, "(empty)", kTextBody, TFT_WHITE, TFT_BLACK);
  } else if (isObviouslyText(g_responsePayload)) {
    const std::string text(g_responsePayload.begin(), g_responsePayload.end());
    const std::string quoted = "\"" + text + "\"";
    int32_t y = kBodyTop;
    if (quoted.size() <= maxColsAt(kMargin, kTextBody)) {
      drawTextAt(kMargin, y, quoted, kTextBody, TFT_WHITE, TFT_BLACK);
      y += kTextH2 + 6;
    } else {
      y = drawWrapped(kMargin, y, quoted, kTextSmall, TFT_WHITE, TFT_BLACK,
                      maxColsAt(kMargin, kTextSmall), 6, kLineH1) + 6;
    }
    // Offline VIN decode (vin_decode.h): only for a ReadVin response whose
    // payload is a 17-char printable VIN; skipped when nothing decodes.
    if (g_responseIsVin && text.size() == 17) {
      const std::string summary = karr::decodeVinSummary(text);
      if (!summary.empty()) {
        drawWrapped(kMargin, y, summary, kTextSmall, TFT_WHITE, TFT_BLACK,
                    maxColsAt(kMargin, kTextSmall), 4, kLineH1);
      }
    }
  } else {
    const size_t hexRows =
        static_cast<size_t>(std::max<int32_t>(1, (footerTop - kBodyTop) / kLineH1));
    const bool willTruncate = g_responsePayload.size() > hexRows * kHexBytesPerLine;
    const size_t dataRows = willTruncate ? hexRows - 1 : hexRows;
    const size_t maxBytesShown = dataRows * kHexBytesPerLine;
    size_t row = 0;
    for (size_t offset = 0; offset < g_responsePayload.size() && row < dataRows;
         offset += kHexBytesPerLine, ++row) {
      std::string line;
      const size_t end = std::min(g_responsePayload.size(), offset + kHexBytesPerLine);
      char byteStr[4];
      for (size_t i = offset; i < end; ++i) {
        snprintf(byteStr, sizeof(byteStr), "%02X ", g_responsePayload[i]);
        line += byteStr;
      }
      drawTextAt(kMargin, kBodyTop + static_cast<int32_t>(row) * kLineH1, line, kTextSmall,
                 TFT_WHITE, TFT_BLACK);
    }
    if (willTruncate) {
      drawTextAt(kMargin, kBodyTop + static_cast<int32_t>(dataRows) * kLineH1,
                 "+" + std::to_string(g_responsePayload.size() - maxBytesShown) + " more",
                 kTextSmall, TFT_WHITE, TFT_BLACK);
    }
  }

  // Footer: [check] A (dismiss to menu)   [back] PWR (disconnect)   and, when
  // the decoded view scrolls, "B:v" (B scrolls down, wrapping to the top).
  //   check x=4..21, "A" x=24..29, back x=56..73, "PWR" x=76..93,
  //   "B:v" x=100..117; y=216.
  canvas.drawFastHLine(0, footerTop, canvas.width(), TFT_WHITE);
  const int32_t fy = footerTop + 4;
  drawIcon(Icon::Check, kMargin, fy, kIconBox, TFT_GREEN, TFT_BLACK);
  drawTextAt(24, fy + 5, "A", kTextSmall, TFT_WHITE, TFT_BLACK);
  drawIcon(Icon::Back, 56, fy, kIconBox, TFT_WHITE, TFT_BLACK);
  drawTextAt(76, fy + 5, "PWR", kTextSmall, TFT_WHITE, TFT_BLACK);
  if (scrollable) drawTextAt(100, fy + 5, "B:v", kTextSmall, TFT_WHITE, TFT_BLACK);
}

// ----- AutoSweep -----------------------------------------------------------
//   vertical: header 0..23 | operation icon (36) y=30..65 + label (size 2)
//   y=40..55 | big counter (size 4, 32 tall) y=74..105, "tried" y=108..115 |
//   separator y=124 | result block y=130..: status/search icon (18) +
//   text (size 2 "Scanning", or size 1 <=5 lines -> ends <=190) |
//   footer: back icon + "Stop" y=204..221, key hint (size 1) y=226..233.
//   horizontal: op label x=46 -> <=7 chars (84px) ends x=130; counter x=4,
//   <=5 digits (120px) ends x=124; result text x=26 -> (135-26-4)/6 = 17 cols.
void drawAutoSweep() {
  canvas.fillScreen(TFT_BLACK);
  drawHeaderBar(Icon::Auto, "Auto");

  const CommandMenuItem& op = kCommandMenu[g_sweepCommandIndex];
  // Uniform scheme: the operation label is always white; a mutating
  // operation's icon carries the danger in yellow (this screen has no
  // separate warning-triangle slot like the menu rows do).
  const Color opIconColor = op.mutating ? TFT_YELLOW : TFT_WHITE;
  drawIcon(iconForCommand(op), kMargin, 30, 36, opIconColor, TFT_BLACK);
  drawTextAt(46, 40, fitText(op.label, static_cast<size_t>((135 - 46 - 4) / (kGlyphW * kTextBody))),
             kTextBody, TFT_WHITE, TFT_BLACK);

  // "Tried" counts every attempt (successes and failures alike).
  drawTextAt(kMargin, 74, fitText(std::to_string(g_sweepCount), 5), kTextHuge, TFT_WHITE,
             TFT_BLACK);
  drawTextAt(kMargin, 108, "tried", kTextSmall, TFT_WHITE, TFT_BLACK);
  canvas.drawFastHLine(0, 124, canvas.width(), TFT_WHITE);

  if (g_sweepLastResult.empty()) {
    drawIcon(Icon::Scan, kMargin, 132, kIconBox, TFT_WHITE, TFT_BLACK);
    drawTextAt(26, 134, "Scanning", kTextBody, TFT_WHITE, TFT_BLACK);
  } else {
    const std::string& r = g_sweepLastResult;
    const bool ok = (r.size() >= 3 && r.compare(r.size() - 3, 3, " OK") == 0) ||
                    (r.size() >= 9 && r.compare(r.size() - 9, 9, " OK (ack)") == 0);
    drawIcon(ok ? Icon::Check : Icon::Cross, kMargin, 132, kIconBox, ok ? TFT_GREEN : TFT_ORANGE,
             TFT_BLACK);
    drawWrapped(26, 132, r, kTextSmall, TFT_WHITE, TFT_BLACK, maxColsAt(26, kTextSmall), 5,
                kLineH1);
  }

  const int32_t footerY = canvas.height() - 36;  // 204
  drawIcon(Icon::Back, kMargin, footerY, kIconBox, TFT_WHITE, TFT_BLACK);
  drawTextAt(kHeaderTextXWithIcon, footerY + 1, "Stop", kTextBody, TFT_WHITE, TFT_BLACK);
  drawTextAt(kMargin, footerY + 22, "PWR / hold A", kTextSmall, TFT_WHITE, TFT_BLACK);
}

// Button A short-press on a scan-list candidate (PLAN.md section 6 items
// 3-5 / section 11 step 4; post-stage-6 A/B swap -- this was Button B's
// short press before that, see ui.h's "Post-stage-6 update" note). BLOCKS
// for the whole connect+discover+subscribe+auth sequence -- see ui.h's
// header comment and ble_client.h's doc comment on
// connectAndAuthenticate() for why that's this stage's accepted design.
void handleSelect() {
  if (g_candidates.empty()) {
    return;
  }
  // Copied (not a reference) -- g_candidates itself isn't touched again
  // until this call returns (scanning is stopped for its duration), but
  // copying is cheap at this stage's candidate-list sizes and avoids any
  // doubt about the snapshot outliving the call.
  const karr::BleCandidate candidate = g_candidates[resolveSelectedIndex()];
  const std::string label = displayLabel(candidate);

  Serial.printf("[ui] connecting to %s\n", karr::redactMacForLog(label).c_str());

  const karr::ConnectResult result = karr::BleClient::connectAndAuthenticate(
      candidate,
      // statusCallback: shows the candidate's label alongside each step
      // label, so the screen still reads "connecting to WHICH unit".
      [&label](const std::string& status) { drawStatus(status, label); },
      // cancelRequested: the ONLY chance for a long-A "back" press to
      // interrupt this blocking call (see ui.h's header comment on the
      // one gap -- the initial NimBLEClient::connect() call itself can't
      // be interrupted mid-call). M5.update() must be called here (not
      // just BtnA's edge-check alone) since this is the only place that
      // advances M5Unified's button state machine while this function's
      // own caller (Ui::update(), below) is blocked on this very call.
      // Post-stage-6 A/B swap: this checked BtnB before the swap -- see
      // ui.h's "Post-stage-6 update" note.
      // Post-stage-6 update (user request): BtnPWR's dedicated "back" (see
      // ui.h's "Post-stage-6 update" note on BtnPWR) is added here as a
      // second, additional way to request cancellation, alongside the
      // existing long-A check -- a stuck Connecting/Authenticating
      // sequence is exactly the kind of place a dedicated back control is
      // useful, and OR-ing it in here is a clean addition that doesn't
      // complicate this lambda.
      []() {
        M5.update();
        return M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked();
      });

  switch (result.status) {
    case karr::ConnectStatus::Authenticated:
      g_readyMode = result.unitMode;
      g_readyHasModel = result.hasUnitModel;
      g_readyModel = result.unitModel;
      g_state = ScreenState::CommandMenu;
      // Start every fresh session at the top of the menu, rather than
      // carrying over whatever index a PREVIOUS session happened to leave
      // selected (there's nothing stale to preserve across a disconnect/
      // reconnect -- a new unit, or even a re-selected same unit, starts
      // the same way stage 4's Ready screen always showed the same first
      // thing).
      g_commandMenuLevel = CommandMenuLevel::Category;
      g_categoryIndex = 0;
      g_opIndexInCategory = 0;
      Serial.printf("[ui] authenticated, mode=%s\n", modeLabel(result.unitMode));
      break;
    case karr::ConnectStatus::Cancelled:
      // User-initiated back -- scanning is already resumed (see
      // ble_client.cpp's cleanupAndFail()); no lingering message needed,
      // the scan list simply reappears on the next render.
      Serial.println("[ui] connect attempt cancelled");
      break;
    default:
      Serial.printf("[ui] connect attempt failed: %s\n", result.detail.c_str());
      showAck("Failed", result.detail);
      break;
  }
}

// Button A long press from CommandMenu/Response (PLAN.md section 6 item 5
// / section 9: "long A = back" -- disconnect and return to the scan
// list; post-stage-6 A/B swap, this was "long B = back" before -- see
// ui.h's "Post-stage-6 update" note). Stage 4's handleReadyBack(), renamed
// and reused unchanged for both of this stage's post-authentication
// screens -- the disconnect action itself doesn't depend on which one was
// showing.
//
// The now-removed Confirm screen used to give long-A a second, different
// meaning (cancel back to CommandMenu, not disconnect) when pressed on that
// screen specifically -- handled inline in update()'s own Confirm branch,
// not here. That screen is gone (per a later explicit user request), so
// this function's long-A meaning (disconnect) is now the only one anywhere
// in this UI.
void handleBackToScan() {
  Serial.println("[ui] back: disconnecting");
  karr::BleClient::disconnect();
  // ble_client.h's disconnect() deliberately does NOT resume scanning
  // itself (division of responsibility: BleClient does the BLE-level
  // action, ui.cpp decides the state transition) -- resume it here.
  karr::BleClient::startScan();
  showAck("Offline", "Back to scan");
  g_state = ScreenState::Scan;
}

// Shared by CommandMenu's and Response's unprompted-disconnect polling
// (PLAN.md section 6 item 5: "on disconnect at any point...") -- factored
// out of stage 4's inline Ready-state block so both new screens can use
// the identical handling without duplicating it. Unlike handleBackToScan()
// above (a user-initiated long-A press), this is the unit dropping the
// connection on its own -- takeDisconnectReason() supplies the real reason
// text instead of the fixed "Back to scan list." message.
void handleUnpromptedDisconnect() {
  std::string reason;
  if (!karr::BleClient::takeDisconnectReason(reason)) {
    reason = "Connection lost.";
  }
  Serial.printf("[ui] %s\n", reason.c_str());
  karr::BleClient::disconnect();
  karr::BleClient::startScan();
  showAck("Offline", reason);
  g_state = ScreenState::Scan;
}

// AutoPick's Button-A short-press handler (ui.h's "Post-stage-6 feature"
// comment) -- picks the row currently selected on AutoPick (g_autoPickIndex)
// as the sweep's operation, resets everything a FRESH sweep should start
// clean with, and transitions straight into AutoSweep (which starts
// scanning itself as part of this same call, matching how Idle's own
// manual-scan transition clears candidates and starts scanning in one
// step).
//
// g_sweepCooldowns.clear(): a cooldown timestamp left over from a PREVIOUS
// sweep (possibly many minutes/sweeps ago, against units that may not even
// be in range anymore) has no bearing on a brand new one -- same "start
// fresh" reasoning BleClient::clearCandidates()'s own doc comment gives for
// the Idle-\>Scan transition, applied here to this screen's own cooldown
// state instead.
void startAutoSweep() {
  Serial.printf("[ui] auto-sweep: starting, operation=\"%s\"\n",
                kCommandMenu[g_sweepCommandIndex].label);
  g_sweepCooldowns.clear();
  g_sweepCount = 0;
  g_sweepLastResult.clear();
  // Review correction (LOW, independent review): g_sweepStopRequested is
  // only ever set and consumed within the same tick today (verified by
  // the review), so this reset is not needed to be CORRECT right now --
  // but that correctness currently depends on the consume-check in
  // update()'s AutoSweep branch always running immediately after
  // runSweepTick() with nothing in between, an invariant a later edit
  // could silently break. Resetting here makes a stale `true` from a
  // previous stopped sweep structurally impossible to carry into a new
  // one, rather than merely unobserved by the current code shape.
  g_sweepStopRequested = false;
  // Same reasoning, lower stakes: without this, a sweep restarted within
  // 200ms of a previous one's last candidate poll would just wait out
  // the remainder of that window before its own first poll -- never
  // wrong, just a harmless up-to-200ms delay this reset avoids entirely.
  g_sweepLastCandidatePollMs = 0;
  karr::BleClient::clearCandidates();
  karr::BleClient::startScan();
  g_state = ScreenState::AutoSweep;
}

// One sweep attempt against `candidate` -- the auto-connect-&-send
// feature's own "fully automatically: connect -\> authenticate -\> send the
// one pre-selected operation -\> record the result -\> disconnect -\> resume
// scanning" sequence (ui.h's "Post-stage-6 feature" comment), called from
// runSweepTick() below once it's found a candidate that isn't in cooldown.
//
// Deliberately reuses karr::BleClient::connectAndAuthenticate()/
// sendCommand() the exact same way handleSelect()/handleSendCommand() do --
// not a third, independently-written call convention for the same two
// functions. `sendCommand()` below is still called with no cancellation
// hook, the same already-accepted limitation it already has everywhere
// else in this file (ble_client.h's doc comment on sendCommand() -- "not
// asked for by PLAN.md for this stage, and the much shorter timeout makes
// it less pressing in practice") -- bounded by kCommandTimeoutMs regardless.
//
// connectAndAuthenticate()'s own `cancelRequested`, below, is NOT left
// nullptr, though (independent-review correction): an earlier draft did
// leave it nullptr, reasoning that the sweep's "back" (update()'s
// AutoSweep branch) is checked BETWEEN attempts so a press mid-attempt
// would just take effect once that attempt's own timeout resolved it --
// true, but that review caught a sharper problem than "slightly delayed":
// with `cancelRequested` nullptr, THIS call never invokes M5.update(), so
// M5Unified's own button state machine doesn't advance at all while this
// call blocks. A long-A press that starts and fully releases entirely
// within that window reads back, once the NEXT tick's M5.update() finally
// runs, as a plain short click (whether a press was "long" is decided by
// whether M5Unified's last poll still saw it held ~kLongPressMs after the
// press began) -- which AutoSweep's button handling ignores, so the press
// is silently lost, not just delayed. BtnPWR alone was unaffected (the
// AXP192 latches its own short-click flag independently of M5.update()'s
// polling cadence), which is why PWR alone stayed a reliable stop even
// with the bug. Fixed by threading through the same OR'd long-A/PWR check
// handleSelect() already uses for its own connect call -- except, unlike
// handleSelect(), a press here sets g_sweepStopRequested (checked right
// after this function returns, in update()'s AutoSweep branch) rather than
// just returning Cancelled and silently moving on to the next candidate:
// a user pressing either back control mid-sweep almost certainly means
// "stop the whole sweep", not "skip just this one unit and keep going".
void attemptSweepCandidate(const karr::BleCandidate& candidate) {
  const std::string label = displayLabel(candidate);
  const CommandMenuItem& item = kCommandMenu[g_sweepCommandIndex];
  Serial.printf("[ui] auto-sweep: attempting %s -> %s\n", karr::redactMacForLog(label).c_str(), item.label);

  const karr::ConnectResult connectResult = karr::BleClient::connectAndAuthenticate(
      candidate,
      [&label](const std::string& status) { drawStatus(status, "Sweep -> " + label); },
      []() {
        M5.update();
        if (M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked()) {
          g_sweepStopRequested = true;
          return true;
        }
        return false;
      });

  // Stamp the cooldown and count the attempt regardless of outcome -- a
  // unit that just failed to authenticate is no more likely to succeed on
  // an immediate retry than one that just succeeded is to need re-trying
  // right away; either way, per PLAN.md ground-truth section, the cooldown
  // exists to keep the sweep ROTATING through whatever units are in range,
  // not to retry one unit until it works.
  g_sweepCooldowns[candidate.address] = millis();
  ++g_sweepCount;

  if (connectResult.status != karr::ConnectStatus::Authenticated) {
    g_sweepLastResult = label + ": " + connectResult.detail;
    Serial.printf("[ui] auto-sweep result: %s\n", karr::redactMacForLog(g_sweepLastResult).c_str());
    // connectAndAuthenticate() already resumes scanning itself on any
    // failure (ble_client.h's own doc comment) -- nothing left to do here.
    return;
  }

  const karr::CommandResult sendResult =
      karr::BleClient::sendCommand(item.command, karr::kCommandTimeoutMs, item.payload);

  // connectAndAuthenticate() leaves scanning STOPPED and the connection
  // OPEN on success (ble_client.h's own doc comment) -- same as
  // handleSelect() leaves things for CommandMenu to sit in until a
  // disconnect. The sweep has to undo both itself before moving on to the
  // next candidate, exactly like handleBackToScan() does for a user-driven
  // "back" -- there is no human here to press that button, so this
  // function is this flow's own equivalent of it.
  karr::BleClient::disconnect();
  karr::BleClient::startScan();

  if (sendResult.ok) {
    g_sweepLastResult =
        label + ": " + std::string(item.label) + " OK" + (sendResult.wasGenericAck ? " (ack)" : "");
  } else {
    g_sweepLastResult = label + ": " + std::string(item.label) + " failed - " + sendResult.error;
  }
  Serial.printf("[ui] auto-sweep result: %s\n", karr::redactMacForLog(g_sweepLastResult).c_str());
}

// Called once per update() tick while AutoSweep is active (see this
// function's own call site below). Looks for a candidate that both (a) is
// a confirmed candidate -- already guaranteed for EVERY entry
// BleClient::candidates() returns, since ScanCallbacks::onResult()
// (ble_client.cpp) only ever adds one that passed
// BleClassification::isCandidate() == nameMatched||serviceMatched in the
// first place, so there's nothing further to re-check here -- and (b)
// isn't within kSweepCooldownMs of its last attempt. Returns true iff it
// actually ran an attempt (so the caller knows to force an immediate
// redraw of the just-changed sweep count/result), false if nothing was
// ready this tick (the common case while no candidate is in range, or
// everything currently in range is still cooling down).
//
// "Isn't already mid-attempt" (PLAN.md ground-truth section's own phrasing)
// doesn't need a separate check here: this whole call graph is
// synchronous/blocking (same as every other blocking call in this file),
// so by construction there is never more than one attempt in flight at
// once -- the loop that calls this function (update()) cannot re-enter it
// while a previous call is still running.
//
// Freshness: BleClient's own g_candidates map (ble_client.cpp) IS pruned for
// staleness by BleClient::candidates() itself -- an entry not seen advertising
// within kCandidateMaxAgeMs is dropped (candidate_freshness.h), ported from the
// apps' shared DiscoveryFreshness (MAX_AGE_MILLIS). So the `candidates` vector
// below is already freshness-filtered: a unit that has left range stops being
// returned within ~10s, instead of staying eligible every kSweepCooldownMs for
// the rest of the sweep and costing a full connect-timeout's blocking retry
// against a unit that is no longer there.
bool runSweepTick() {
  // Independent-review correction: see g_sweepLastCandidatePollMs's own
  // declaration comment -- this used to call BleClient::candidates() (a
  // mutex take + full copy + sort) unconditionally on every single tick.
  const uint32_t now = millis();
  if (now - g_sweepLastCandidatePollMs < kRenderIntervalMs) {
    return false;
  }
  g_sweepLastCandidatePollMs = now;

  const std::vector<karr::BleCandidate> candidates = karr::BleClient::candidates();

  for (const auto& candidate : candidates) {
    const auto it = g_sweepCooldowns.find(candidate.address);
    if (it != g_sweepCooldowns.end() && (now - it->second) < kSweepCooldownMs) {
      continue;  // still cooling down from a recent attempt.
    }
    attemptSweepCandidate(candidate);
    return true;  // one attempt per tick -- resume scanning, come back next tick.
  }
  return false;
}

// AutoSweep's "back" (PWR, and/or long-A -- ui.h's "Post-stage-6 feature"
// comment: "matching existing convention"). Stops scanning and, if a
// connection happens to still be open (this can only actually occur if
// "back" is pressed in the narrow window between a successful
// connectAndAuthenticate() returning and attemptSweepCandidate()'s own
// disconnect() call completing moments later -- effectively unreachable in
// practice, but checked rather than assumed, same "document, don't
// silently paper over" discipline ble_client.cpp itself uses throughout),
// disconnects it too, so the sweep never leaves a connection dangling open
// behind it the way simply abandoning the loop would.
void stopAutoSweep() {
  Serial.println("[ui] auto-sweep: stopping");
  if (karr::BleClient::isConnected()) {
    karr::BleClient::disconnect();
  }
  karr::BleClient::stopScan();
  g_state = ScreenState::Idle;
}

// Verifies a CHANGE_MODE by reading the unit's mode back, the way the apps do
// (DeviceOperationExecutor.kt): CHANGE_MODE is acknowledged, then a fresh
// READ_MODE is compared to the requested mode. The change is reported
// confirmed only on a match; a mismatch, a missing mode byte, or a READ_MODE
// that doesn't return is reported as not-confirmed -- and, like the apps, the
// CHANGE_MODE is NOT repeated. Either way the menu header's mode (g_readyMode)
// is refreshed to whatever the unit actually reports.
//
// Called only after the CHANGE_MODE send itself returned ok. Issues one more
// blocking sendCommand (READ_MODE) -- the same accepted blocking pattern the
// rest of this screen already uses -- so in the worst case a mode change can
// take up to two command timeouts.
void verifyModeChange(const std::vector<uint8_t>& changeModePayload) {
  g_state = ScreenState::CommandMenu;
  const karr::KarrDeviceMode target =
      changeModePayload.empty()
          ? karr::KarrDeviceMode::Unconfigured
          : karr::modeFromStatusByte(changeModePayload[0]);
  Serial.println("[ui] CHANGE_MODE acknowledged; reading the mode back");
  // In-flight feedback for the second blocking read (see handleSendCommand).
  drawWorking("Mode", "Verifying", "change");
  // acceptGenericAck=false: a bare ACK_OK is not a mode read-back. Wait for
  // the real READ_MODE data frame (or time out), exactly as the app's
  // changeAndConfirm does -- otherwise a unit that acks before its data frame
  // would make a successful change look unverified.
  const karr::CommandResult read = karr::BleClient::sendCommand(
      karr::QtCommand::ReadMode, karr::kCommandTimeoutMs, {}, /*acceptGenericAck=*/false);
  drainLatchedButtonsAfterBlockingSend();
  if (read.disconnected) {
    // The link dropped during the read-back. The CHANGE_MODE itself was
    // acknowledged, but it can't be confirmed and the unit is gone -- route to
    // the scan list exactly like a mid-command disconnect on the primary send
    // path (handleUnpromptedDisconnect, same result.disconnected check), rather
    // than leaving a stale "unverified" ack on a now-dead command menu.
    handleUnpromptedDisconnect();
    return;
  }
  const bool hasByte = read.ok && !read.responsePayload.empty();
  const karr::KarrDeviceMode actual =
      hasByte ? karr::modeFromStatusByte(read.responsePayload[0])
              : karr::KarrDeviceMode::Unconfigured;
  if (hasByte) {
    g_readyMode = actual;  // header reflects the unit's real mode, match or not
  }
  switch (karr::classifyModeChange(target, read.ok, !read.responsePayload.empty(), actual)) {
    case karr::ModeChangeOutcome::Confirmed:
      Serial.printf("[ui] mode change confirmed: %s\n", modeLabel(actual));
      showAck("Sent", std::string("Now ") + modeLabel(actual));
      break;
    case karr::ModeChangeOutcome::Mismatch:
      Serial.printf("[ui] mode change MISMATCH: got %s want %s\n", modeLabel(actual),
                    modeLabel(target));
      showAck("Failed", std::string("Got ") + modeLabel(actual) + " not " + modeLabel(target));
      break;
    case karr::ModeChangeOutcome::NoModeByte:
      Serial.println("[ui] mode change unverified: READ_MODE returned no mode byte");
      showAck("Failed", "Sent, no mode byte");
      break;
    case karr::ModeChangeOutcome::Unverified:
      Serial.println("[ui] mode change unverified: READ_MODE did not return");
      showAck("Failed", "Sent, mode unverified");
      break;
  }
}

// Sends a CommandMenu row's command (PLAN.md section 11 step 5 / section 8's
// full catalog, now command_menu.h's 49-row catalog -- Part 3 refactor).
// BLOCKS for up to karr::kCommandTimeoutMs -- see ble_client.h's doc comment
// on sendCommand() and ui.h's stage-5 header comment for why that's an
// accepted design here, same reasoning handleSelect()'s own blocking connect
// call already established.
//
// `menuIndex` is a master kCommandMenu index (NOT g_opIndexInCategory's
// category-relative one) -- every call site below resolves it via
// masterIndexForCategoryOp() (handleCommandMenuSelect()) or already has it
// (handleConfirmSend(), via g_confirmMenuIndex) before calling this.
//
// Every row, read or mutating, reaches this function on a single press --
// EXCEPT the one row with `confirm == true` (the immobilizer-output test),
// which detours through the new Confirm screen first (see
// handleCommandMenuSelect()/drawConfirm() and ui.h's header comment) --
// The payload passed to sendCommand() is `item.payload` unless the caller
// supplies `payloadOverride` (only handleValuePickSend(), with the byte the
// user chose). `item.payload` is empty for a plain read row (matches
// sendCommand()'s own default, so those are unaffected) and holds the row's
// real payload (e.g. `{0x00}` for Lock/Unlock, `{0x0A}` for Trunk, the mode
// code for a ChangeMode row) for every mutating row.
void handleSendCommand(size_t menuIndex,
                       const std::vector<uint8_t>* payloadOverride = nullptr) {
  const CommandMenuItem& item = kCommandMenu[menuIndex];
  const std::vector<uint8_t>& payload = payloadOverride ? *payloadOverride : item.payload;
  // Diagnostic breadcrumb only: the command label, its code, and the payload
  // LENGTH -- never the payload bytes. (Twin of the response-path breadcrumb,
  // kept byte-free for the same hygiene reason; these payloads are static
  // control codes rather than PII, but leaving raw byte dumps around is the
  // pattern that regresses into a leak.)
  Serial.printf("[ui] sending %s cmd=%u (%u payload byte(s))\n",
                item.label,
                static_cast<unsigned>(item.command),
                static_cast<unsigned>(payload.size()));

  // In-flight feedback: sendCommand() blocks the loop task for up to
  // kCommandTimeoutMs with no update() tick, so draw a "Sending" screen first
  // (same synchronous canvas-push drawStatus() uses for the blocking connect)
  // rather than leaving the last screen frozen.
  drawWorking("Send", "Sending", item.label);
  const karr::CommandResult result =
      karr::BleClient::sendCommand(item.command, karr::kCommandTimeoutMs, payload);
  drainLatchedButtonsAfterBlockingSend();

  if (result.ok) {
    if (item.mutating) {
      // A CHANGE_MODE is verified against the unit's actual mode with a
      // follow-up READ_MODE (see verifyModeChange); every other mutating row
      // keeps the brief ack below.
      if (item.command == karr::QtCommand::ChangeMode) {
        verifyModeChange(payload);
        return;
      }
      // Same brief acknowledgment the old handleConfirmSend() success path
      // used: a mutating command's own response is, at best, an
      // empty/short generic ACK with no data in it worth a dedicated
      // read-and-dismiss screen -- what the user needs is confirmation the
      // command fired, which showAck() already gives, reusing the exact
      // same mechanism/wording every other outcome in this UI uses.
      Serial.printf("[ui] mutating command sent: %s\n", item.label);
      g_state = ScreenState::CommandMenu;
      showAck("Sent", item.label);
      return;
    }

    // Read row: unchanged from stage 5 -- the persistent Response screen
    // gives a human time to actually READ a multi-byte payload (a VIN, a
    // firmware version, a mode byte), shown as hex per PLAN.md section 8.
    g_responseLabel = item.label;
    g_responsePayload = result.responsePayload;
    g_responseIsVin = (item.command == karr::QtCommand::ReadVin);
    switch (item.command) {
      case karr::QtCommand::ReadMode: g_responseKind = ResponseKind::Mode; break;
      case karr::QtCommand::ReadState: g_responseKind = ResponseKind::State; break;
      case karr::QtCommand::ReadVehicleBatteryVoltage:
        g_responseKind = ResponseKind::Battery;
        break;
      case karr::QtCommand::ReadFirmwareVersion: g_responseKind = ResponseKind::Firmware; break;
      case karr::QtCommand::ReadViolations: g_responseKind = ResponseKind::Violations; break;
      case karr::QtCommand::ReadViolationInhibit:
        g_responseKind = ResponseKind::ViolationInhibit;
        break;
      case karr::QtCommand::ReadAllSettings: g_responseKind = ResponseKind::Settings; break;
      case karr::QtCommand::CanReadFlag: g_responseKind = ResponseKind::CanReadFlag; break;
      case karr::QtCommand::CheckCanErrors: g_responseKind = ResponseKind::CanErrors; break;
      case karr::QtCommand::ReadRemotes: g_responseKind = ResponseKind::Remotes; break;
      case karr::QtCommand::ReadSpecificSetting:
        g_responseKind = ResponseKind::SpecificSetting;
        break;
      default: g_responseKind = ResponseKind::Generic; break;
    }
    // Keep the menu header's mode current when the user reads it back
    // explicitly (Status > Mode): the header shows g_readyMode, otherwise set
    // only once at auth. Mode is the low 3 bits of payload[0]; modeFromStatusByte
    // masks the armed bits.
    if (item.command == karr::QtCommand::ReadMode && !result.responsePayload.empty()) {
      g_readyMode = karr::modeFromStatusByte(result.responsePayload[0]);
    }
    g_responseScroll = 0;
    g_state = ScreenState::Response;
    // Diagnostic breadcrumb only. The raw payload is deliberately NOT printed:
    // a read payload can carry PII (VIN from ReadVin, GPS from ReadState,
    // per-fob serials from ReadRemotes) and Serial is a persistent channel.
    Serial.printf("[ui] response: %u byte(s), kind=%d (genericAck=%d)\n",
                  static_cast<unsigned>(result.responsePayload.size()),
                  static_cast<int>(g_responseKind),
                  result.wasGenericAck ? 1 : 0);
    return;
  }

  Serial.printf("[ui] command failed: %s\n", result.error.c_str());

  // Route to the scan list (not back to the command menu) if the failure
  // was actually a disconnect -- same "show it, then return to the scan
  // list and resume scanning" behavior an unprompted disconnect already
  // gets from CommandMenu/Response (handleUnpromptedDisconnect() above),
  // rather than the plain "return to command menu" every other command
  // failure gets (PLAN.md section 11 step 5's own instruction to
  // distinguish these two cases). Applies equally to a mutating row now
  // that both paths funnel through this one function (same reasoning the
  // old handleConfirmSend() used for its own mid-send disconnect case).
  //
  // Review correction (LOW, independent stage-5 review): this used to
  // check isConnected() here instead of result.disconnected. Both usually
  // agree, but NimBLE's own GAP event handler calls the disconnect
  // callback (which sets g_disconnectPending, which is what produced this
  // result in the first place) BEFORE it updates its internal connection
  // state that isConnected() reads -- so there's a narrow window where
  // this WAS a disconnect (result.disconnected is true) but isConnected()
  // can still briefly read true too. Checking result.disconnected
  // directly removes that race instead of just tolerating it (it was
  // cosmetic either way -- the next update() tick's own
  // isConnected()-based poll would have caught and corrected it a moment
  // later -- but there's no reason to leave a race in when the result
  // already carries the answer).
  if (result.disconnected) {
    handleUnpromptedDisconnect();
    return;
  }

  // Non-disconnect failure (a write error, a timeout, or an ACK_ERROR):
  // brief acknowledgment, same pattern as every other failure in this UI.
  // g_state is deliberately left at CommandMenu -- this function is always
  // called from CommandMenu now (the Confirm detour that used to call its
  // own equivalent from a different screen is gone), so update()'s render
  // dispatch (see its own comment) already falls back to whatever g_state
  // currently is once this ack expires, which is CommandMenu either way.
  showAck("Failed", result.error);
}

// CommandMenu operation-level Button-A short-press handler (update() calls
// this, not handleSendCommand() directly, to keep a single named entry
// point for the row-select action). Part 3 refactor: a row with
// `confirm == true` (today, only the Output tests "Immob" row) detours to
// the new Confirm screen instead of sending immediately -- every other
// row, read or mutating, still sends on this single press exactly as
// before.
void handleCommandMenuSelect() {
  const size_t masterIndex = masterIndexForCategoryOp(g_categoryIndex, g_opIndexInCategory);
  const CommandMenuItem& item = kCommandMenu[masterIndex];
  // Value operations pick their byte first; nothing is sent from here.
  if (valuePickerForCommand(item.command, g_valuePicker)) {
    g_valuePickMenuIndex = masterIndex;
    g_state = ScreenState::ValuePick;
    return;
  }
  if (item.confirm) {
    g_confirmMenuIndex = masterIndex;
    g_state = ScreenState::Confirm;
    return;
  }
  handleSendCommand(masterIndex);
}

// Confirm screen's Button-A short-press handler: sends the pending
// operation (g_confirmMenuIndex) via the same handleSendCommand() path
// every other row uses. g_state is set to CommandMenu BEFORE calling
// handleSendCommand() (not after) so that a non-disconnect failure -- which
// leaves g_state untouched, same "left at CommandMenu" convention
// handleSendCommand()'s own doc comment describes -- lands back on
// CommandMenu's operation list (g_commandMenuLevel is already Operation,
// unchanged by this function) rather than staying stuck on Confirm. A
// success/disconnect outcome still drives its own transition exactly as
// it already does for every other row (showAck()+CommandMenu, Response, or
// handleUnpromptedDisconnect()'s Scan transition).
void handleConfirmSend() {
  g_state = ScreenState::CommandMenu;
  handleSendCommand(g_confirmMenuIndex);
}

// ValuePick screen's Button-A short-press handler: sends the picker's row
// with the chosen byte. g_state is set to CommandMenu first, for the same
// reason handleConfirmSend() does.
void handleValuePickSend() {
  g_state = ScreenState::CommandMenu;
  const std::vector<uint8_t> payload = pickerPayload(g_valuePicker);
  handleSendCommand(g_valuePickMenuIndex, &payload);
}

} // namespace

namespace Ui {

void begin() {
  M5.begin();

  // M5Unified's own default hold threshold is 500ms, independent of the
  // 700ms we want for "long-press". Without this, a 500-699ms press falls
  // into neither wasClicked() nor a hold-based check -- align the library's
  // internal threshold with kLongPressMs so there is no dead zone.
  //
  // Post-stage-6 update (user request, after real-hardware testing): the
  // A/B button roles were swapped end to end (see ui.h's "Post-stage-6
  // update" note for the full picture), and the long-press "back" role
  // moved from Button B to Button A along with everything else -- this
  // threshold has to move with it, onto the button that now actually
  // serves that role, or Button A would be left with no hold-threshold
  // alignment at all.
  M5.BtnA.setHoldThresh(kLongPressMs);
  // Button B has one long-press role (ValuePick's big step); same threshold
  // so "hold" means the same on both buttons.
  M5.BtnB.setHoldThresh(kLongPressMs);

  // Post-stage-6 update (user request, after real-hardware testing):
  // rotated 90 degrees from the previous value (1 -- 240x135 landscape) to
  // 0 -- 135x240 portrait. M5GFX/LovyanGFX's rotation 0 and rotation 2 are
  // both valid 90-degree rotations away from rotation 1 (a mirrored pair --
  // one is the other upside-down); 0 was picked (over 2, this file's
  // original guess) because M5GFX's own Panel_M5StickCPlus config
  // (M5GFX.cpp) declares panel_width=135/panel_height=240 NATIVELY -- i.e.
  // rotation 0 is the panel's own unrotated orientation, which is also the
  // orientation M5Stack designed this form factor to be held in (front
  // Button A below the screen, within natural thumb reach) -- matching the
  // user's explicit request that the large button (A) be at the bottom.
  // Still flagged for the user's own eyes to confirm once flashed, not
  // just inferred from a datasheet: if it's still wrong, the ONLY other
  // candidate is 2 (every layout constant below is already derived from
  // M5.Display.width()/height() or from the 135x240 dimensions
  // generically, not from which of the two rotations produced them, so
  // flipping this one argument is still the complete fix either way).
  M5.Display.setRotation(0);
  M5.Display.fillScreen(TFT_BLACK);
  M5.Display.setTextColor(TFT_WHITE, TFT_BLACK);
  M5.Display.setTextSize(1);

  // Off-screen double-buffer setup (see `canvas`'s own declaration comment
  // above for why this exists). setColorDepth(16) BEFORE createSprite():
  // setColorDepth() internally deletes/recreates the sprite at whatever
  // width/height it already has, which is 0x0 the first time this runs
  // (verified against LGFX_Sprite::setColorDepth()/createSprite() in
  // .pio/libdeps/m5stick-c-plus/M5GFX/src/lgfx/v1/LGFX_Sprite.hpp -- calling
  // it AFTER createSprite() would needlessly delete and recreate the real
  // buffer a second time, just to set a depth createSprite() would then
  // have to redo its allocation under) -- so the depth must be set first,
  // then the actual w x h allocation done once, explicitly, right after.
  // M5.Display.width()/height() here (not canvas.width()/height(), which
  // doesn't have a buffer yet to report real dimensions from) -- called
  // AFTER setRotation(0) above so these already reflect the post-rotation
  // 135x240 portrait panel, not the pre-rotation 240x135 landscape one.
  canvas.setColorDepth(16);
  if (!canvas.createSprite(M5.Display.width(), M5.Display.height())) {
    // Review correction (MEDIUM, independent review of the canvas/flicker
    // fix): logging alone left the firmware's actual behavior unchanged
    // on failure -- button handling kept running against a canvas that
    // silently no-ops every draw, which is worse than a crash because
    // nothing LOOKS wrong. g_canvasReady=false now actually stops
    // update() from processing any further input (see its own check) --
    // this still runs before karr::BleClient::begin() has touched
    // NimBLE's own heap use (see main.cpp's setup()), so free heap here
    // is close to this firmware's best case, and 64,800 bytes
    // (135*240*2, see `canvas`'s own declaration comment) is a small
    // fraction of the ESP32's 320KB total RAM -- this is expected to be
    // very unlikely, which is exactly why it needs a loud, unmissable
    // failure mode rather than a quiet one if it ever does happen.
    Serial.println("[ui] WARNING: canvas allocation failed -- halting input");
    g_canvasReady = false;
    M5.Display.fillScreen(TFT_ORANGE);
    M5.Display.setTextColor(TFT_BLACK, TFT_ORANGE);
    M5.Display.setCursor(4, 4);
    M5.Display.println("Display error.");
    M5.Display.setCursor(4, 20);
    M5.Display.println("Reset the device.");
    return;  // Skip canvas.setTextSize() below -- there's no buffer to set it on.
  }
  canvas.setTextSize(1);

  // Boot lands on the Logo home screen (ScreenState::Logo) and WAITS there
  // for Button A -- no timed splash/delay. update()'s first forced render
  // (g_forceRender) draws it through the canvas like every other screen.
  g_state = ScreenState::Logo;
}

void update() {
  // Review correction (MEDIUM, independent review of the canvas/flicker
  // fix): if begin() couldn't allocate the display's off-screen buffer,
  // stop here, unconditionally, before touching M5.update()/any button
  // state at all. The real panel is already showing a clear, direct
  // (non-canvas) error screen from begin()'s own failure path; letting
  // button handling keep running below would mean every button still
  // "works" with zero visual feedback on a broken screen -- including,
  // worst case, firing a mutating command blind.
  if (!g_canvasReady) {
    return;
  }

  M5.update();

  bool forceRenderNow = false;

  // Raw press/release edge logging is kept unconditionally, regardless of
  // screen state -- unchanged from stage 1/3's intent ("that logging is
  // kept as-is, not replaced"). Post-stage-6 update (user request, after
  // real-hardware testing): the checks below are swapped from BtnA to BtnB
  // (and vice versa) along with every other A/B reference in this file --
  // see ui.h's "Post-stage-6 update" note -- and the log text moves WITH
  // its check in each case, so "Button X pressed/released" always still
  // names the actual physical button that fired, not the role it used to
  // play before the swap.
  if (M5.BtnB.wasPressed()) {
    Serial.println("Button B pressed");
  }
  if (M5.BtnB.wasReleased()) {
    Serial.println("Button B released");
  }
  if (M5.BtnA.wasPressed()) {
    Serial.println("Button A pressed");
  }

  // Post-stage-6 update (user request): the third physical button, the
  // side/top power button exposed by M5Unified as M5.BtnPWR (see ui.h's
  // "Post-stage-6 update" note on this button for the full picture) --
  // same unconditional raw press/release logging as BtnA/BtnB above,
  // regardless of screen state.
  if (M5.BtnPWR.wasPressed()) {
    Serial.println("Button PWR pressed");
  }
  if (M5.BtnPWR.wasReleased()) {
    Serial.println("Button PWR released");
  }

  // Review correction (LOW, independent stage-5 review): while a brief
  // failure acknowledgment is showing (showAck()'s overlay -- "Connect
  // failed: ...", "Command failed: ...") the screen UNDERNEATH it used to
  // keep reacting to presses anyway, since this dispatch never checked
  // for one. On Scan that's low-stakes (worst case, an extra connect
  // retry on whatever's still selected); on CommandMenu it meant a blind
  // A press during the overlay silently re-sent whatever row happened to
  // be selected. Harmless today (every row this stage offers is a read),
  // but exactly the kind of thing that must NOT be allowed once stage 6
  // adds a mutating command behind this same menu -- fixed now, while
  // the actual consequence is still a spurious read, not a spurious
  // lock/unlock. Long-A "back" is deliberately exempt in CommandMenu/
  // Response: the user should never be stuck unable to escape just
  // because an ack happens to be showing.
  const bool ackShowing = (g_ackUntilMs != 0);

  if (g_state == ScreenState::Logo) {
    // Top-level home screen: A enters the menu (Idle). No back from here;
    // B/PWR/long-A do nothing. Does not start scanning.
    if (!ackShowing && M5.BtnA.wasClicked()) {
      Serial.println("[ui] logo: entering menu");
      g_state = ScreenState::Idle;
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::Idle) {
    // Back (long-A or PWR, same pair every other screen uses) returns to the
    // Logo home screen. Checked first so it is exclusive with select/cycle.
    if (M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked()) {
      Serial.println("[ui] back: returning to logo");
      g_state = ScreenState::Logo;
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnB.wasClicked()) {
      // Auto-connect-&-send feature (ui.h's "Post-stage-6 feature" comment):
      // Idle is now a real 2-row menu, same B=move/A=select convention every
      // other menu in this file (drawScanList()/drawCommandMenu()) already
      // uses, rather than this screen's old single "A starts scanning"
      // behavior. Row 0 ("Manual scan") reproduces that old behavior exactly;
      // row 1 ("Auto-connect & send") is new, below.
      g_idleIndex = (g_idleIndex + 1) % kIdleMenuCount;
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnA.wasClicked()) {
      if (g_idleIndex == 0) {
        Serial.println("[ui] starting scan");
        // Review correction (LOW-MEDIUM, independent review of the BtnPWR
        // change): now that PWR can stop a scan and return here, "back,
        // then scan again" is a real, expected user action -- clear
        // whatever was remembered from before so it reads as a fresh
        // scan, not a list still showing every device ever seen (some
        // possibly long out of range) with stale RSSI. See
        // BleClient::clearCandidates()'s own doc comment.
        karr::BleClient::clearCandidates();
        karr::BleClient::startScan();
        g_state = ScreenState::Scan;
      } else {
        Serial.println("[ui] opening auto-connect operation picker");
        g_autoPickIndex = firstSweepableIndex();
        g_state = ScreenState::AutoPick;
      }
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::Scan) {
    // Review correction (MEDIUM, independent review of the BtnPWR
    // change): the PWR-back branch and the A/B branches used to be TWO
    // SEPARATE if/else-if chains below, which meant a single tick could
    // fire both -- either a genuinely simultaneous press, or (the more
    // likely real case) a PWR click the AXP192 power chip had been
    // holding since partway through a blocking handleSelect() call,
    // surfacing on the very next tick after it returns and racing
    // whatever button press that same tick also sees. Merged into ONE
    // if/else-if chain, PWR-back checked first, so only one of these can
    // ever fire per tick -- matching the mutual exclusivity every other
    // screen's back gesture already has with that screen's other
    // actions.
    //
    // Review correction: PWR-back is now gated by !ackShowing here too,
    // reversing this screen's original "a dedicated back control should
    // always work" reasoning -- that reasoning is correct for the
    // existing long-A-back gesture on CommandMenu/Response
    // (those screens can otherwise get stuck with nothing else to do),
    // but Scan never had a back gesture before this change, so there's
    // no "stuck" precedent to match, and Scan's own ack overlays
    // ("Connect failed: ...", "Disconnected: ...") already self-clear in
    // ~1.2s. Without this gate, a held PWR click surfacing right as a
    // "Connect failed:" ack appears would silently discard that ack AND
    // exit Scan to Idle, when the user most likely meant "cancel the
    // connect that just failed on its own," not "also leave the scan
    // list."
    if (!ackShowing && M5.BtnPWR.wasClicked()) {
      Serial.println("[ui] back: stopping scan");
      karr::BleClient::stopScan();
      g_state = ScreenState::Idle;
      forceRenderNow = true;
    } else if (M5.BtnA.wasReleasedAfterHold()) {
      // Long-press (>= kLongPressMs) is reported distinctly from a short
      // press, per PLAN.md section 9. wasReleasedAfterHold() and
      // wasClicked() are mutually exclusive by construction (confirmed
      // in stage 1 against Button_Class.inl's state machine), so this
      // cannot double-fire against BtnA's own short-press branch below.
      Serial.println("Button A long-press (no-op in scan list)");
    } else if (!ackShowing && M5.BtnA.wasClicked()) {
      Serial.println("Button A released");
      handleSelect();  // may block for several seconds -- see ui.h.
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnB.wasClicked()) {
      moveSelectionDown();
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::CommandMenu) {
    // Part 3 refactor: CommandMenu is now 2-level. The category list
    // (g_commandMenuLevel == Category) and a category's own operation list
    // (Operation) have DIFFERENT back semantics -- category-list back
    // disconnects (same as the old flat menu always did), operation-list
    // back just returns to the category list -- so they're handled in
    // separate branches below, rather than one shared button chain.
    if (g_commandMenuLevel == CommandMenuLevel::Category) {
      // Post-stage-6 update (user request): BtnPWR's dedicated "back" (see
      // ui.h's "Post-stage-6 update" note on BtnPWR) does exactly what
      // long-A already does here -- reuses handleBackToScan() unchanged,
      // not a second copy of its logic -- and is checked alongside it, NOT
      // gated by ackShowing, same exemption long-A already has. This is
      // CommandMenu's top level, so back here disconnects -- same meaning
      // the old flat menu's own back always had.
      if (M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked()) {
        handleBackToScan();
        forceRenderNow = true;
      } else if (!ackShowing && M5.BtnB.wasClicked()) {
        g_categoryIndex = (g_categoryIndex + 1) % categoryCount();
        forceRenderNow = true;
      } else if (!ackShowing && M5.BtnA.wasClicked()) {
        Serial.printf("[ui] entering category: %s\n", categoryLabel(g_categoryIndex));
        g_commandMenuLevel = CommandMenuLevel::Operation;
        g_opIndexInCategory = 0;
        forceRenderNow = true;
      }
    } else {
      // Operation level: back returns to the category list WITHOUT
      // disconnecting -- the one place this refactor's back semantics
      // differ from every other screen's long-A/PWR meaning.
      if (M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked()) {
        g_commandMenuLevel = CommandMenuLevel::Category;
        forceRenderNow = true;
      } else if (!ackShowing && M5.BtnB.wasClicked()) {
        const size_t count = operationCountInCategory(g_categoryIndex);
        g_opIndexInCategory = count == 0 ? 0 : (g_opIndexInCategory + 1) % count;
        forceRenderNow = true;
      } else if (!ackShowing && M5.BtnA.wasClicked()) {
        Serial.println("Button A released");
        // handleCommandMenuSelect(): every row sends immediately on this
        // single press via handleSendCommand(), EXCEPT the one row with
        // confirm == true, which detours to the new Confirm screen
        // instead. May block for up to kCommandTimeoutMs when it sends --
        // see ui.h.
        handleCommandMenuSelect();
        forceRenderNow = true;
      }
    }

    // Unprompted disconnect while sitting in CommandMenu (PLAN.md section
    // 6 item 5) -- re-checks g_state since handleBackToScan()/
    // handleCommandMenuSelect() above may have already left CommandMenu
    // this same tick (the latter via handleSendCommand()'s own disconnect
    // handling, which already performs this exact transition -- this
    // check is for the case where NOTHING was pressed this tick and the
    // unit simply dropped the connection on its own).
    if (g_state == ScreenState::CommandMenu && !karr::BleClient::isConnected()) {
      handleUnpromptedDisconnect();
      forceRenderNow = true;
    }

    // Unsolicited unit pushes are surfaced only here (connected and idle).
    // Held back while any overlay is up so one event cannot overwrite
    // another, or a "Sent"/"Failed" ack; it stays queued until then. Checked
    // after the buttons so a press on this tick is still honoured.
    if (g_state == ScreenState::CommandMenu && g_ackUntilMs == 0 && showPendingUnitEvent()) {
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::Confirm) {
    // Confirm (Part 3 refactor): reached only from CommandMenu's operation
    // level, only for the one row with confirm == true. Per the feature
    // brief: "A = confirm, B / PWR / long-A = cancel" -- cancel returns to
    // the operation list WITHOUT disconnecting (unlike every other
    // screen's long-A/PWR, which disconnects); B is repurposed as a third
    // cancel control here since there's no selection on this screen for it
    // to move.
    if (M5.BtnB.wasClicked() || M5.BtnPWR.wasClicked() || M5.BtnA.wasReleasedAfterHold()) {
      Serial.println("[ui] confirm: cancelled");
      g_state = ScreenState::CommandMenu;
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnA.wasClicked()) {
      Serial.println("[ui] confirm: sending");
      // May block for up to kCommandTimeoutMs -- see ui.h.
      handleConfirmSend();
      forceRenderNow = true;
    }

    // Unprompted disconnect while sitting on Confirm -- same reasoning as
    // the CommandMenu/Response branches: a unit can drop the connection
    // while this screen is showing just as easily as while any other
    // post-authentication screen is.
    if (g_state == ScreenState::Confirm && !karr::BleClient::isConnected()) {
      handleUnpromptedDisconnect();
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::ValuePick) {
    // PWR/long-A cancel back to the operation list without disconnecting,
    // as on Confirm. B is not a cancel here: short and long press step the
    // value. wasReleasedAfterHold() and wasClicked() are mutually exclusive,
    // so a hold never also counts as a single step.
    if (M5.BtnPWR.wasClicked() || M5.BtnA.wasReleasedAfterHold()) {
      Serial.println("[ui] value-pick: cancelled");
      g_state = ScreenState::CommandMenu;
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnB.wasReleasedAfterHold()) {
      g_valuePicker = pickerCoarse(g_valuePicker);
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnB.wasClicked()) {
      g_valuePicker = pickerFine(g_valuePicker);
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnA.wasClicked()) {
      Serial.println("[ui] value-pick: sending");
      // May block for up to kCommandTimeoutMs -- see ui.h.
      handleValuePickSend();
      forceRenderNow = true;
    }

    // Unprompted disconnect mid-pick, handled as on Confirm.
    if (g_state == ScreenState::ValuePick && !karr::BleClient::isConnected()) {
      handleUnpromptedDisconnect();
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::Response) {
    // Post-stage-6 update (user request): BtnPWR's dedicated "back" (see
    // ui.h's "Post-stage-6 update" note on BtnPWR) does exactly what
    // long-A already does here -- reuses handleBackToScan() unchanged --
    // and is checked alongside it.
    if (M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked()) {
      handleBackToScan();
      forceRenderNow = true;
    } else if (M5.BtnA.wasClicked()) {
      // A dismisses the response and returns to the menu.
      g_state = ScreenState::CommandMenu;
      forceRenderNow = true;
    } else if (M5.BtnB.wasClicked() && g_responseKind != ResponseKind::Generic) {
      // B scrolls the decoded Mode/State view down one page (overlapping by
      // one row), wrapping to the top once already at the bottom. A no-op
      // when everything fits on one screen.
      const int maxScroll = responseMaxScroll(responseDecodedRows().size());
      if (maxScroll > 0) {
        g_responseScroll = g_responseScroll >= maxScroll
                               ? 0
                               : std::min(maxScroll, g_responseScroll +
                                                         std::max(1, responseRowCapacity() - 1));
        forceRenderNow = true;
      }
    }

    // Unprompted disconnect while reading a Response (PLAN.md section 6
    // item 5) -- same reasoning as the CommandMenu branch above.
    if (g_state == ScreenState::Response && !karr::BleClient::isConnected()) {
      handleUnpromptedDisconnect();
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::AutoPick) {
    // Auto-connect-&-send feature's operation picker (ui.h's "Post-stage-6
    // feature" comment). Same B=move/A=select convention as CommandMenu's
    // own handling just above, over the same kCommandMenu array, just with
    // this screen's OWN selection index (g_autoPickIndex) -- picking here
    // never sends anything by itself, it only chooses which operation the
    // sweep will repeat once AutoSweep actually starts (startAutoSweep()).
    // Long-A/PWR both cancel back to Idle, nothing started -- same "both
    // back controls work, and neither is gated by ackShowing" convention
    // CommandMenu/Response already use (this screen never shows an
    // ack itself, so the ackShowing guards on the other branches are
    // technically always false here, but kept anyway for the same
    // defensive consistency).
    if (M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked()) {
      Serial.println("[ui] auto-pick cancelled");
      g_state = ScreenState::Idle;
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnB.wasClicked()) {
      // Skips non-sweepable (mode-switch) rows.
      g_autoPickIndex = nextSweepableIndex(g_autoPickIndex);
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnA.wasClicked()) {
      Serial.println("[ui] auto-pick operation selected");
      // sanitizeSweepIndex(): defensive -- never let a non-sweepable row
      // become the sweep operation, even if g_autoPickIndex somehow lands on one.
      const size_t picked = sanitizeSweepIndex(g_autoPickIndex);
      // Safety guard (user request): a MUTATING picked operation must not
      // arm the sweep immediately -- it would otherwise fire at every unit
      // the sweep authenticates to, unattended, with no further per-unit
      // confirmation (see AutoSweep's own ground-truth comment above). Route
      // through the new one-time SweepArmConfirm screen instead; a read
      // (sweepArmNeedsConfirm() false) arms directly, exactly as before this
      // change. sweepArmNeedsConfirm() (command_menu.h) is the single source
      // of truth for this check -- deliberately not `kCommandMenu[picked].
      // mutating` inlined here.
      if (sweepArmNeedsConfirm(kCommandMenu[picked])) {
        g_pendingSweepIndex = picked;
        g_state = ScreenState::SweepArmConfirm;
      } else {
        g_sweepCommandIndex = picked;
        startAutoSweep();  // clears cooldowns/stats, clears candidates, starts scanning.
      }
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::SweepArmConfirm) {
    // Pre-arm confirmation (see ScreenState::SweepArmConfirm's own doc
    // comment): A arms the sweep (proceeds into AutoSweep exactly as a read
    // would have gone directly from AutoPick); B/PWR/long-A cancel back to
    // AutoPick WITHOUT arming. No connection exists yet at this point in the
    // flow (AutoPick/this screen both precede any connect attempt), so --
    // unlike the manual `Confirm` screen's own branch below, which can be
    // sitting on top of a live connection -- there's nothing to disconnect
    // and no unprompted-disconnect check is needed here.
    if (M5.BtnB.wasClicked() || M5.BtnPWR.wasClicked() || M5.BtnA.wasReleasedAfterHold()) {
      Serial.println("[ui] sweep-arm: cancelled");
      g_state = ScreenState::AutoPick;
      forceRenderNow = true;
    } else if (!ackShowing && M5.BtnA.wasClicked()) {
      Serial.println("[ui] sweep-arm: confirmed, arming sweep");
      g_sweepCommandIndex = g_pendingSweepIndex;
      startAutoSweep();  // clears cooldowns/stats, clears candidates, starts scanning.
      forceRenderNow = true;
    }
  } else if (g_state == ScreenState::AutoSweep) {
    // Auto-connect-&-send feature's running sweep (ui.h's "Post-stage-6
    // feature" comment). Back (long-A or PWR) is checked FIRST, same
    // "checked before everything else, mutually exclusive" pattern the
    // Scan/CommandMenu/Response branches above all already use --
    // stops the sweep and returns to Idle; nothing else on this screen for
    // a button to do (there's no selection to move, and sending is fully
    // automatic), so the only other thing this branch does is drive the
    // sweep loop itself via runSweepTick() (may block for several seconds,
    // even up to tens of seconds in the worst case -- see
    // attemptSweepCandidate()'s own doc comment -- exactly when it finds a
    // candidate to try; a no-op, near-instant call every other tick while
    // nothing is ready).
    if (M5.BtnA.wasReleasedAfterHold() || M5.BtnPWR.wasClicked()) {
      Serial.println("[ui] auto-sweep: back requested");
      stopAutoSweep();
      forceRenderNow = true;
    } else if (runSweepTick()) {
      forceRenderNow = true;
    }

    // Independent-review correction: the check above only sees button
    // state as of THIS tick's own M5.update() call, at the very top of
    // update() -- it cannot see a press that happened entirely WITHIN
    // runSweepTick()'s own blocking attempt, just above. g_sweepStopRequested
    // is how attemptSweepCandidate()'s own cancelRequested lambda (which
    // DOES call M5.update() repeatedly while that attempt is in flight)
    // reports such a press back out here, once the attempt it interrupted
    // has actually unwound -- see attemptSweepCandidate()'s own doc
    // comment for the full history.
    if (g_sweepStopRequested) {
      g_sweepStopRequested = false;
      Serial.println("[ui] auto-sweep: back requested mid-attempt");
      stopAutoSweep();
      forceRenderNow = true;
    }
  }
  // No trailing `else` here -- every ScreenState value is matched by one
  // of the `if`/`else if` branches above (Logo/Idle/Scan/CommandMenu/
  // Confirm/ValuePick/Response/AutoPick/SweepArmConfirm/AutoSweep), unlike
  // the render dispatch further down (which keeps drawScanList() as an
  // intentional catch-all). A bare `else` here would silently swallow a future ScreenState added without
  // updating this chain -- independent-review correction, this used to be
  // `} else { // ScreenState::AutoSweep`.

  const uint32_t now = millis();

  // The acknowledgment screen expiring also needs an immediate redraw, so
  // the list screen reappears right away rather than after the next
  // periodic refresh.
  if (g_ackUntilMs != 0 && now >= g_ackUntilMs) {
    g_ackUntilMs = 0;
    forceRenderNow = true;
  }

  const bool timeToRefresh = (now - g_lastRenderMs) >= kRenderIntervalMs;
  if (!(forceRenderNow || g_forceRender ||
        (timeToRefresh && g_state != ScreenState::Logo))) {
    return;
  }

  // Restart the highlighted-row marquee whenever the screen changes, so
  // returning to a menu scrolls its selected row from the start instead of
  // resuming mid-word (within a screen, rowLabel() restarts on label change).
  // Runs only on frames that render, which a state change always forces.
  static ScreenState marqueePrevState = ScreenState::Logo;
  if (g_state != marqueePrevState) {
    marqueePrevState = g_state;
    g_marqueeLabel.clear();
  }

  // Poll the live candidate list here (Ui owns this polling, see ui.h) --
  // only while actually showing the scan list (not during an ack overlay
  // or the CommandMenu/Response screens), and only on frames that are
  // actually about to render, so a 10ms loop() tick doesn't copy the
  // candidate vector 100x/sec for nothing.
  if (g_state == ScreenState::Scan && g_ackUntilMs == 0) {
    g_candidates = karr::BleClient::candidates();
  }

  if (g_ackUntilMs != 0) {
    drawAckScreen();
  } else if (g_state == ScreenState::Logo) {
    drawLogo();
  } else if (g_state == ScreenState::Idle) {
    drawIdle();
  } else if (g_state == ScreenState::CommandMenu) {
    drawCommandMenu();
  } else if (g_state == ScreenState::Confirm) {
    drawConfirm();
  } else if (g_state == ScreenState::ValuePick) {
    drawValuePick();
  } else if (g_state == ScreenState::Response) {
    drawResponse();
  } else if (g_state == ScreenState::AutoPick) {
    drawAutoPick();
  } else if (g_state == ScreenState::SweepArmConfirm) {
    drawSweepArmConfirm();
  } else if (g_state == ScreenState::AutoSweep) {
    drawAutoSweep();
  } else {
    drawScanList();
  }

  // Push the just-composed frame to the real panel in ONE call, after
  // whichever draw*() above actually ran -- see `canvas`'s own
  // declaration comment for why this, not each draw*() pushing
  // individually, is what eliminates the flash: the user never sees the
  // panel mid-redraw, only this one complete frame. drawStatus() is the
  // one draw function NOT reached through this dispatch (it's called
  // directly from inside the blocking connectAndAuthenticate() call, see
  // its own doc comment) -- it pushes itself for that reason.
  canvas.pushSprite(0, 0);

  g_lastRenderMs = now;
  g_forceRender = false;
}

} // namespace Ui
