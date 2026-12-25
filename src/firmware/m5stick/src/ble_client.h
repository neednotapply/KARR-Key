#ifndef KARR_BLE_CLIENT_H
#define KARR_BLE_CLIENT_H

// Stage 3 (PLAN.md section 11, step 3 / section 6 items 1-2): NimBLE
// central scan, classified with ble_classify.h, into a de-duplicated
// candidate list.
//
// Stage 4 (PLAN.md section 11, step 4 / section 6 items 3-5): adds
// connect + GATT discovery + notify subscription + driving the auth state
// machine (lib/karr_protocol/auth.h's KarrAuthenticationSession), plus
// disconnect handling (item 5's "on disconnect at any point...") and the
// "long B = back" cancel hook (PLAN.md section 9). The key lookup needed
// to answer a unit's challenge comes
// from key_store.h's KeyStore, via a lambda built inside
// connectAndAuthenticate() in ble_client.cpp (see that file) -- this
// header's public surface never needs to mention KeyStore.
//
// Unlike ble_classify.h, this uses NimBLE-Arduino types directly, so it's
// hardware-only, not natively testable. Written against the actually
// installed NimBLE-Arduino 2.5.2 sources
// (.pio/libdeps/m5stick-c-plus/NimBLE-Arduino/src/NimBLEScan.h /
// NimBLEAdvertisedDevice.h / NimBLEClient.h / NimBLERemoteService.h /
// NimBLERemoteCharacteristic.h), not assumed from memory or older docs --
// same diligence stage 3 used for the scan API, which caught real version
// differences (see ble_client.cpp's stage-4 header comment for what was
// specifically checked for this stage: connect()'s blocking/timeout
// semantics, getService()/getCharacteristic()'s blocking discovery,
// subscribe()'s response parameter, and writeValue()'s response
// parameter).
//
// Stage 5 (PLAN.md section 11, step 5 / section 8's six read rows): adds
// sendCommand(), on top of everything above (unchanged) -- sends an
// already-authenticated no-payload read command and waits for the unit's
// response, reusing writeFrame()/the notify queue/QtProtocolCodec::parse()
// the auth handshake in ble_client.cpp already established, plus one new
// piece of state (the subscribed characteristic, now also kept at file
// scope so it's reachable after connectAndAuthenticate() has already
// returned) -- see CommandResult/sendCommand() below and ble_client.cpp's
// doc comment on sendCommand() for the request/response-matching and
// disconnect-handling design decisions this stage had to make that
// PLAN.md doesn't spell out.
//
// Stage 6 (PLAN.md section 11, step 6 / section 8's two mutating rows):
// widens sendCommand() with a default-argument `payload` parameter (empty
// by default, so every stage-5 call site that passes none keeps sending
// an empty payload exactly as before) so LockDoors/UnlockDoors can send
// their `{0x00}` payload through the SAME path, rather than duplicating
// the write/wait loop for two commands. The response-matching rule below
// (accepted codes == {command, AckError, AckOk}) is UNCHANGED -- it
// already matches how the real app's BleCommandExchange.sendAndAwait()
// treats a mutating command's ack too (the expected code is the command
// itself; a generic ACK_OK is still an acceptable alternative), so this
// stage only threads the payload through, it does not touch the matching
// logic itself (out of scope for this stage, see this file's own brief).

#include <NimBLEDevice.h>

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "auth.h"  // karr::KarrDeviceMode

namespace karr {

// A classified scan candidate (PLAN.md section 6 item 2: "name + RSSI").
struct BleCandidate {
  std::string address;        // MAC address string, e.g. "aa:bb:cc:dd:ee:ff"
  // Stage 4: the address TYPE (public/random/etc, from
  // NimBLEAdvertisedDevice::getAddressType()) must be carried alongside
  // the address string -- NimBLEAddress's string+type constructor needs
  // both to reconstruct the exact same address connectAndAuthenticate()
  // later connects to; the address string alone (toString()) loses the
  // type byte, and guessing it (e.g. always assuming public) would
  // silently fail to connect to a device using a random address.
  uint8_t addressType = 0;
  std::string name;           // advertised name, empty if the device sent none
  int8_t rssi = 0;
  bool nameMatched = false;    // ble_classify.h: name-prefix check matched
  bool serviceMatched = false; // ble_classify.h: UART service UUID matched
  // millis() of the most recent advertisement sighting. BleClient::candidates()
  // (ble_client.cpp) prunes entries older than kCandidateMaxAgeMs via
  // candidate_freshness.h, so a departed unit stops appearing in the scan list
  // and the auto-sweep. 0 only until the first sighting stamps it.
  uint32_t lastSeenMs = 0;
};

// The Microchip transparent UART characteristic advertised by KARR units
// (PLAN.md section 6 GATT identifiers table) -- write + notify, same
// characteristic. Lives here, not ble_classify.h, since ble_classify.h is
// scan-time classification only (PLAN.md section 6 item 1); this is a
// GATT-level identifier only needed once a connection is underway, which
// is this file's concern. The matching service UUID (kUartServiceUuid) is
// already in ble_classify.h, reused as-is (not duplicated) from
// ble_client.cpp.
constexpr const char* kUartCharacteristicUuid = "49535343-1e4d-4bd9-ba61-23c647249616";

// Outcome of one connectAndAuthenticate() attempt (PLAN.md section 6
// items 3-5). `Authenticated` is the only success case; every other value
// is a failure PLAN.md section 9/11 says to show briefly on screen before
// returning to the scan list.
enum class ConnectStatus {
  Authenticated,
  ConnectFailed,
  ServiceNotFound,
  CharacteristicNotFound,
  SubscribeFailed,
  AuthTimeout,
  AuthFailed,
  Disconnected,  // unexpected disconnect mid-handshake (PLAN.md section 6 item 5)
  Cancelled,      // long-B "back" during Connecting/Authenticating (PLAN.md section 9)
};

struct ConnectResult {
  ConnectStatus status = ConnectStatus::ConnectFailed;
  // Human-readable, UI-ready. Never contains key material (there's no
  // path for it to -- see KeyStore's own hygiene notes).
  std::string detail;

  // Valid when status == Authenticated.
  karr::KarrDeviceMode unitMode = karr::KarrDeviceMode::Unconfigured;
  bool hasUnitModel = false;
  uint8_t unitModel = 0;
};

// Budget for a single read-command round trip (one write + one notify),
// PLAN.md section 11 step 5's "pick a reasonable timeout and justify it".
// Deliberately much smaller than ble_client.cpp's kAuthTimeoutMs (~15s,
// which has to cover the WHOLE multi-step handshake -- several writes and
// several notifies, plus user-paced key entry/lookup folded in). A single
// read command here is exactly one write followed by one notify, so 5s is
// generous slack for ordinary BLE latency while still failing promptly --
// well before the user would wonder if the button press registered -- if
// the unit has gone silent without tripping a clean GATT-level disconnect.
constexpr uint32_t kCommandTimeoutMs = 5000;

// Outcome of one BleClient::sendCommand() call (PLAN.md section 11 step 5 /
// section 8's six read rows). `ok == true` is the only success case;
// `error` is set on every failure -- not connected, a write failure, a
// timeout, a disconnect mid-wait, or an ACK_ERROR response (see
// ble_client.cpp's sendCommand() doc comment for the response-matching
// rules this now follows -- matched to the real app's
// BleCommandExchange.sendAndAwait(), not an independently-invented rule;
// an earlier draft failed closed on ANY recognized-but-different code,
// which an Opus review found would likely reject a real unit's valid
// ACK_OK-then-data sequence) -- and, like every error string in this
// firmware, never contains key material (nothing in this command path
// ever touches key bytes in the first place).
struct CommandResult {
  bool ok = false;
  std::vector<uint8_t> responsePayload;  // valid when ok == true
  // True when `ok` and the matched response was a generic ACK_OK rather
  // than `command` echoed back with its actual data -- the real app
  // accepts both as a valid answer (BleCommandExchange.kt's
  // `acceptGenericAck`), but a bare ACK with no payload is worth the UI
  // saying something different about than "here is the unit's state",
  // say, which is what an empty `responsePayload` alone wouldn't
  // distinguish.
  bool wasGenericAck = false;
  std::string error;  // valid when ok == false
  // True when `error` is specifically because the link dropped mid-wait
  // (as opposed to a timeout/write failure/ACK_ERROR) -- lets a caller
  // route on this directly instead of separately re-checking
  // isConnected() afterward, which can briefly still read true in the
  // narrow window NimBLE's own disconnect handling leaves (see
  // isConnected()'s doc comment below) -- an Opus review flagged that
  // race as the source of a cosmetic misroute in an earlier draft.
  bool disconnected = false;
};

class BleClient {
 public:
  // Initializes NimBLEDevice and installs the scan callback that classifies
  // every advertisement and updates the candidate list. Call once from
  // setup(), after Ui::begin() (see main.cpp) -- doesn't start scanning by
  // itself, call startScan() after this.
  static void begin();

  // Starts a continuous (indefinite-duration) active scan. Active scan (not
  // passive) is used so scan-response data (which can carry the name on
  // devices that only put it there, not in the primary advertisement) is
  // requested; "indefinite" is NimBLEScan::start()'s duration=0, which scans
  // until stop() is called rather than for a fixed window -- there's no
  // fixed scan window in this stage's UI, the list is meant to just keep
  // updating live (PLAN.md section 11 step 3 / this stage's brief, item 4).
  static void startScan();

  // Stops scanning. Called internally by connectAndAuthenticate() (PLAN.md
  // section 6 item 1: "stop scanning" before connecting), which also
  // resumes it itself on any failure/cancellation (see
  // connectAndAuthenticate()'s doc comment below).
  //
  // Review correction (NIT, independent review of the BtnPWR change):
  // this comment used to say ui.cpp never needed to call stopScan()
  // itself -- true before this change, no longer true after it: ui.cpp's
  // Scan-state button handler now calls this DIRECTLY (BtnPWR's "stop
  // the scan and go back to Idle" action), a second real call site
  // beyond connectAndAuthenticate()'s own internal use.
  static void stopScan();

  // Current candidates, strongest RSSI first (ties broken by the
  // candidate map's key (MAC address) order, which a stable_sort leaves
  // untouched for equal-RSSI entries -- see ble_client.cpp; NOT by
  // recency of update). Returns a snapshot copy: cheap at this stage's
  // expected candidate-list sizes (a handful of nearby BLE advertisers)
  // and avoids exposing the internal list's locking to callers in
  // ui.cpp/main.cpp.
  static std::vector<BleCandidate> candidates();

  // Review correction (LOW-MEDIUM, independent review of the BtnPWR
  // change): drops every remembered candidate. Nothing previously called
  // this -- candidates() accumulates forever, by design, across a single
  // continuous scan session (stage 3's own brief: "no staleness pruning
  // required yet"), but the new PWR-back-to-Idle-then-A-to-scan-again
  // cycle makes that permanence visible in a way it wasn't before: a
  // user doing "back, then scan again" reasonably expects a fresh list,
  // not every device ever seen since boot (including ones now long out
  // of range) still sitting there with stale RSSI. Call this before
  // startScan() wherever re-starting should feel like starting over --
  // see ui.cpp's Idle-state button handler for the one call site this
  // was added for.
  static void clearCandidates();

  // Blocking: stops scanning, connects to `candidate`, discovers the
  // UART service/characteristic, subscribes to notifications, and drives
  // karr::KarrAuthenticationSession to completion or failure (PLAN.md
  // section 6 items 3-5). The key lookup needed mid-handshake is answered
  // from key_store.h's KeyStore, keyed by `candidate.name` (the unit's
  // advertised serial, per BleCandidate) -- see ble_client.cpp.
  //
  // `statusCallback`, if set, is invoked with a short label (e.g.
  // "Connecting...", "Discovering service...", "Authenticating...")
  // before each blocking step, so the caller (ui.cpp) can update the
  // screen -- this stage's blocking design (PLAN.md section 11 step 4's
  // brief explicitly allows this) means there's no other way for the
  // caller to show interim progress.
  //
  // `cancelRequested`, if set, is polled between steps and inside the
  // notification-wait loop; returning true aborts the attempt (tears down
  // any partial connection) and returns ConnectStatus::Cancelled. This is
  // how PLAN.md section 9's long-B "back" gesture interrupts Connecting/
  // Authenticating -- EXCEPT for the single initial NimBLEClient::connect()
  // call itself, which (per NimBLEClient.h/.cpp, verified directly) blocks
  // synchronously inside NimBLE with no way to interrupt it mid-call short
  // of a second task; this stage accepts that one gap (document, don't
  // silently paper over) rather than adding async-connect complexity for
  // it alone -- see ble_client.cpp's header comment.
  //
  // On any failure/cancellation this ALSO resumes scanning (calls
  // startScan() itself) before returning, since there's nothing left for
  // the caller to do but show the result and return to the scan list. On
  // success (Authenticated), scanning is deliberately left stopped and
  // the connection left open -- the caller stays in the Ready state until
  // a disconnect (isConnected()/takeDisconnectReason() below) or an
  // explicit disconnect() (long-B back from Ready) sends it back to Scan.
  static ConnectResult connectAndAuthenticate(
      const BleCandidate& candidate, const std::function<void(const std::string&)>& statusCallback,
      const std::function<bool()>& cancelRequested);

  // True only while actually connected to a unit. Goes false once NimBLE's
  // own internal connection state transitions to disconnected, which
  // happens close to (but, per NimBLEClient.cpp's own GAP event handler,
  // not perfectly synchronized with) the disconnect callback firing --
  // see deleteClientSafely()'s comment in ble_client.cpp for why that
  // narrow gap matters. Works from ANY state including Ready (PLAN.md
  // section 6 item 5's "on disconnect at any point...") -- polled from
  // ui.cpp's Ready-state update() tick to detect an unprompted disconnect.
  static bool isConnected();

  // If a disconnect has happened since the last call, fills `reason` with
  // a short human-readable description and returns true, clearing the
  // pending flag (so it's only reported once). Use alongside isConnected()
  // from ui.cpp's Ready-state polling to show *why* the connection was
  // lost, not just that it was.
  static bool takeDisconnectReason(std::string& reason);

  // Disconnects (if connected) and tears down the client. Does NOT resume
  // scanning -- the caller (ui.cpp, on the long-B "back" gesture from
  // Connecting/Authenticating/Ready, PLAN.md section 9) is expected to
  // call startScan() itself right after, same division of responsibility
  // stage 3 already used (ui.cpp owns state-transition/screen decisions;
  // BleClient only does the BLE-level action).
  static void disconnect();

  // Sends `command` over the already-authenticated connection and waits up
  // to `timeoutMs` (pass kCommandTimeoutMs above, unless a caller has a
  // specific reason not to) for the unit's response. `payload` defaults to
  // empty, which is correct for PLAN.md section 8's six read rows (none of
  // them take one, same as every stage-5 call site that doesn't pass this
  // new parameter at all); stage 6's two mutating rows (LockDoors/
  // UnlockDoors) pass their own `{0x00}` payload here instead.
  //
  // Fails cleanly (CommandResult::ok == false, error == "Not connected.")
  // if isConnected() is false -- the one failure path actually callable,
  // and worth exercising, with no real unit in range (see this stage's
  // verification notes). Otherwise: writes the frame via the same
  // writeFrame() connectAndAuthenticate() uses, then waits for a
  // successfully QtProtocolCodec::parse()'d ORIGINAL-mode notification
  // whose command code is one this call actually accepts.
  //
  // Response-matching rules (review correction -- see ble_client.cpp's
  // sendCommand() for the full history): matched to the REAL app's
  // BleCommandExchange.sendAndAwait(), not independently invented. An
  // earlier draft failed closed on any recognized-but-different code,
  // reasoning that was "safer" -- an Opus review pointed out the real
  // protocol owner's own client doesn't do that, and the firmware's
  // stricter rule would likely reject a real unit's valid response (e.g.
  // one that answers with a generic ACK_OK before or instead of a data
  // frame). The accepted set is now exactly {`command`, AckError, AckOk},
  // same three outcomes BleCommandExchangeResult distinguishes:
  //   - `command` itself: success, CommandResult::responsePayload set.
  //   - AckOk: ALSO success (`wasGenericAck = true`) -- the real app
  //     treats a generic ack as an acceptable answer too, not an error.
  //   - AckError: failure. Its payload byte is decoded via
  //     qtErrorCodeFromAckErrorPayload() (protocol.h, stage-5 addition)
  //     for a specific message when possible, falling back to a generic
  //     one if the payload doesn't decode (mirrors
  //     QtErrorCode.fromAckError()'s own null case).
  //   - Any other recognized code, or one outside this firmware's ported
  //     QtCommand subset: NOT an error -- skipped, keep waiting. (This
  //     differs from the auth-handshake wait loop in connectAndAuthenticate(),
  //     which treats an unparsable frame as skip-and-continue but still has
  //     no "skip a recognized-but-irrelevant code" case of its own to
  //     compare against; this function's six read commands are a simpler,
  //     single-exchange shape than the multi-step handshake, closer to
  //     what BleCommandExchange.kt itself handles.)
  //
  // A mid-wait disconnect is detected via g_disconnectPending the same way
  // the auth loop does (CommandResult::disconnected = true, error set),
  // but -- unlike that loop -- does NOT consume/clear the pending flag:
  // it's left set so the caller's own normal isConnected()/
  // takeDisconnectReason() polling (ui.cpp) still sees it and drives the
  // SAME "disconnected -> back to scan list, resume scanning" transition
  // an unprompted disconnect already gets elsewhere, instead of this
  // function racing that mechanism or duplicating it.
  //
  // Blocking, with no cancellation hook (unlike connectAndAuthenticate()) --
  // not asked for by PLAN.md for this stage, and kCommandTimeoutMs's 5s
  // bound makes one unnecessary in practice.
  //
  // Known, documented (not silently papered over) limitation: this
  // protocol carries no request id/sequence number. drainNotifyQueue() is
  // called right before writing, discarding anything ALREADY queued, but
  // a response to a PREVIOUS call that arrives late -- after this call's
  // drain, after this call's write, but before the real unit answers THIS
  // request -- cannot be told apart from the real answer if it happens to
  // carry the same command code (realistically: the same read retried
  // quickly after a timeout). There is no way to fix this without the
  // protocol itself carrying a correlation id; flagged here rather than
  // claimed solved.
  // `acceptGenericAck` (default true) controls whether a bare generic ACK_OK
  // counts as the answer. The mode-change read-back passes false to mirror the
  // app's changeAndConfirm (acceptGenericAck=false): it must wait for the real
  // READ_MODE data frame, not a generic ack, or a successful change on a unit
  // that acks before (or instead of) its data frame would look like a
  // no-mode-byte failure. Every other caller keeps the default, so their
  // accepted-code set stays {command, AckOk, AckError} exactly as before.
  static CommandResult sendCommand(QtCommand command, uint32_t timeoutMs,
                                    const std::vector<uint8_t>& payload = {},
                                    bool acceptGenericAck = true);

  // NON-BLOCKING check for an unsolicited unit push. Takes at most ONE
  // queued notification (no wait). Returns true, with `outCmd`/`outPayload`
  // set, only if it is a VehicleEvent, RemoteLearnt or RemoteTestReceived
  // frame; anything else dequeued (unparsable, stale reply, other code) is
  // discarded -- the same frames sendCommand()'s pre-write drain would have
  // thrown away anyway. Returns false immediately if not connected.
  //
  // Call only from the loop task, BETWEEN commands (Ui::update() does): it
  // consumes from the same queue sendCommand() waits on. A push that arrives
  // while a command is in flight is skipped by sendCommand() and is not seen
  // here.
  static bool pollUnsolicited(QtCommand& outCmd, std::vector<uint8_t>& outPayload);

 private:
  BleClient() = delete;
};

} // namespace karr

#endif // KARR_BLE_CLIENT_H
