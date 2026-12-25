#include "ble_client.h"

#include <Arduino.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <freertos/semphr.h>
#include <freertos/task.h>

#include <algorithm>
#include <atomic>
#include <map>

#include "ble_classify.h"
#include "candidate_freshness.h"
#include "key_store.h"
#include "log_redact.h"

// Stage 4 (PLAN.md section 11 step 4 / section 6 items 3-5): connect +
// GATT discovery + notify subscription + auth handshake, on top of
// stage 3's scan/classify/list code below (unchanged).
//
// NimBLE-Arduino 2.5.2 API facts this stage's connect path relies on,
// verified directly against the installed sources (not assumed from
// memory/older NimBLE docs, same diligence stage 3's header comment
// describes for the scan API):
//   - NimBLEClient::connect(const NimBLEAddress&, ...) with the default
//     asyncConnect=false BLOCKS the calling task until the connection
//     completes or NimBLEClient::setConnectTimeout()'s timeout (in
//     MILLISECONDS -- confirmed from NimBLEClient.cpp's constructor
//     default of 30000 and its use alongside other ms-valued connection
//     parameters) elapses; it returns false on failure/timeout rather
//     than throwing (NimBLEClient.cpp's connect(), "error:" label).
//   - NimBLEClient::getService(uuid) / NimBLERemoteService::
//     getCharacteristic(uuid) each trigger a BLOCKING GATT discovery
//     procedure if not already cached (NimBLEClient.cpp's
//     retrieveServices()/retrieveCharacteristics()), returning nullptr if
//     the service/characteristic isn't found -- neither takes an explicit
//     timeout parameter, so this stage relies on NimBLE's own internal
//     GATT-procedure timeout rather than layering a second one on top;
//     flagged here for a reviewer, not silently assumed safe.
//   - NimBLERemoteCharacteristic::subscribe(notifications, callback,
//     response) both writes the CCCD and registers `callback` to be
//     invoked (on the NimBLE host task, NOT the Arduino loop task) for
//     every subsequent notification; `response=true` (this file's choice)
//     means that CCCD write itself blocks for a write-response, matching
//     the "verify discovery/subscribe succeeded before moving on"
//     pattern this whole flow uses.
//   - NimBLERemoteCharacteristic::canWrite()/canWriteNoResponse() report
//     which of writeValue(..., response=true/false) the characteristic
//     actually supports; this file prefers write-with-response (waits for
//     an ack) and falls back to write-without-response, per this stage's
//     brief ("check whether the characteristic supports write-with-
//     response and use the appropriate NimBLE write call").
//   - NimBLEClientCallbacks::onDisconnect(client, reason) fires on the
//     NimBLE host task for ANY disconnect, including one triggered by
//     this file's own disconnect() -- it's the single hook used for both
//     "the unit dropped us mid-handshake" (surfaced as
//     ConnectStatus::Disconnected inside the auth wait loop) and
//     "the unit dropped us while sitting in Ready" (surfaced via
//     isConnected()/takeDisconnectReason(), polled from ui.cpp).
//
// Threading note: the notify callback and the disconnect callback run on
// NimBLE's own host task, not the Arduino loop task that calls
// connectAndAuthenticate()/isConnected()/etc. Notification payloads cross
// that boundary through a FreeRTOS queue (g_notifyQueue); the "did we just
// disconnect" flag/reason cross it through std::atomic<bool>/<int> --
// scalar flags, not heap-allocating structures, so (unlike stage 3's
// g_candidates review correction) a lock-free atomic is the right-sized
// primitive here, not a mutex.
//
// Stage 5 (PLAN.md section 11 step 5 / section 8's six read rows): adds
// BleClient::sendCommand() at the bottom of this file, on top of
// everything above (unchanged). It reuses writeFrame(), g_notifyQueue, and
// QtProtocolCodec::parse() as-is -- the only new file-scope state is
// g_characteristic (below), which keeps the subscribed characteristic
// reachable after connectAndAuthenticate() has already returned into the
// Ready/command-menu state; see its own declaration comment and
// sendCommand()'s doc comment for the request/response-matching and
// disconnect-handling decisions this stage had to make.
//
// Stage 6 (PLAN.md section 11 step 6 / section 8's two mutating rows):
// widens sendCommand() below with a default-argument `payload` parameter
// so LockDoors/UnlockDoors (driven from ui.cpp's new Confirm screen) can
// send their `{0x00}` payload through this same write/wait path -- no
// other change to this file; the response-matching rule (accepted codes
// == {command, AckError, AckOk}) that stage 5's review fixed is untouched.

namespace karr {

namespace {

// ---- stage 3: scan/classify/list (unchanged) ----

// Serializes access to g_candidates between the NimBLE host task (which
// calls ScanCallbacks::onResult()) and whichever Arduino task calls
// BleClient::candidates() (Ui::update(), polled from main.cpp's loop() --
// see ui.cpp's header comment for which module owns the polling).
//
// Review correction (stage 3 review): this was originally a portMUX_TYPE
// spinlock (portENTER_CRITICAL/portEXIT_CRITICAL), which disables
// interrupts on the current core for its duration. Both sides here do heap
// allocation while "holding" it (std::map node allocation, std::string
// copies, vector growth) -- safe in principle since both callers are task
// context, not an ISR, but heap allocation while interrupts are disabled is
// exactly the kind of thing ESP-IDF's own docs warn against (risk of
// priority inversion against anything else needing the heap). A FreeRTOS
// mutex is the correct primitive for two tasks guarding a heap-allocating
// critical section; a spinlock is for ISR-safe, allocation-free, very-short
// sections, which this isn't once the candidate list has any real size.
SemaphoreHandle_t g_candidatesMutex = xSemaphoreCreateMutex();

// Keyed by MAC address string so a repeat sighting of the same device updates
// RSSI/name (and last-seen time) in place instead of appending a duplicate row.
std::map<std::string, BleCandidate> g_candidates;

// A candidate not seen advertising within this window is pruned by
// candidates() below, so a unit that has left range drops off the scan list
// and stops being an auto-sweep target instead of lingering with a frozen
// RSSI. Ports the apps' shared DiscoveryFreshness MAX_AGE_MILLIS (10_000ms).
constexpr uint32_t kCandidateMaxAgeMs = 10000;

NimBLEScan* g_scan = nullptr;

class ScanCallbacks : public NimBLEScanCallbacks {
 public:
  // onResult() fires once a complete advertisement (including scan
  // response, if any) is available -- used instead of onDiscovered() so
  // getName()/getServiceUUID() see data that may only have arrived with the
  // scan response, not just the initial advertisement packet.
  void onResult(const NimBLEAdvertisedDevice* device) override {
    const std::string address = device->getAddress().toString();
    const uint8_t addressType = device->getAddressType();
    const std::string name = device->getName();
    // Static: a UUID parse on every single advertisement seen (not just
    // candidates) was needless repeated work -- the UUID is a fixed
    // constant (review nit).
    static const NimBLEUUID kUartServiceUuidParsed{std::string(kUartServiceUuid)};
    const bool hasUartService = device->isAdvertisingService(kUartServiceUuidParsed);

    const BleClassification classification = classify(name, hasUartService);
    if (!classification.isCandidate()) {
      return;
    }

    const int8_t rssi = device->getRSSI();
    bool isNew = false;
    bool rssiChanged = false;

    xSemaphoreTake(g_candidatesMutex, portMAX_DELAY);
    auto it = g_candidates.find(address);
    if (it == g_candidates.end()) {
      isNew = true;
      BleCandidate candidate;
      candidate.address = address;
      candidate.addressType = addressType;
      candidate.name = name;
      candidate.rssi = rssi;
      candidate.nameMatched = classification.nameMatched;
      candidate.serviceMatched = classification.serviceMatched;
      candidate.lastSeenMs = millis();
      g_candidates.emplace(address, candidate);
    } else {
      rssiChanged = (it->second.rssi != rssi);
      it->second.rssi = rssi;
      it->second.addressType = addressType;
      // A later sighting with no name (e.g. a bare scan-response-only
      // repeat) shouldn't blank out a name we already captured.
      if (!name.empty()) {
        it->second.name = name;
      }
      // Evidence only accumulates -- once matched, stays matched, even if
      // a later sighting (e.g. missing scan-response data this time)
      // wouldn't have matched on its own.
      it->second.nameMatched = it->second.nameMatched || classification.nameMatched;
      it->second.serviceMatched = it->second.serviceMatched || classification.serviceMatched;
      it->second.lastSeenMs = millis();
    }
    xSemaphoreGive(g_candidatesMutex);

    // Serial debug logging per this stage's brief: the only way to verify
    // scanning worked on real hardware without reading the on-device
    // screen. Done outside the critical section -- Serial I/O doesn't need
    // to be inside it, and printf-ing while holding a spinlock is best
    // avoided.
    if (isNew) {
      Serial.printf(
          "[ble] new candidate %s name=\"%s\" rssi=%d nameMatch=%d serviceMatch=%d\n",
          redactMacForLog(address).c_str(), name.c_str(), rssi, classification.nameMatched ? 1 : 0,
          classification.serviceMatched ? 1 : 0);
    } else if (rssiChanged) {
      Serial.printf("[ble] candidate %s rssi -> %d\n", redactMacForLog(address).c_str(), rssi);
    }
  }
};

ScanCallbacks g_scanCallbacks;

// ---- stage 4: connect / GATT / auth ----

// Overall budget for "connect through authenticated", per this stage's
// brief ("pick a reasonable value for this device and document it, e.g.
// ~15s covering the whole connect-through-auth sequence"). Split into two
// separate timeouts rather than one shared deadline:
//   - kConnectTimeoutMs bounds just the initial GAP connection
//     (NimBLEClient::setConnectTimeout()) -- NimBLE's own internal value
//     this parameter feeds into.
//   - kAuthTimeoutMs bounds the wait, after a successful connect +
//     discovery + subscribe, for the unit's REQUEST_AUTH notification and
//     the rest of the handshake (PLAN.md section 6 item 5's "wait ... for
//     the unit's unsolicited REQUEST_AUTH frame", sized to the plan's own
//     "~15s" figure).
// Neither covers GATT discovery itself (see this file's header comment on
// getService()/getCharacteristic() not taking a timeout parameter) --
// flagged as a known gap, not a silent omission.
constexpr uint32_t kConnectTimeoutMs = 10000;
constexpr uint32_t kAuthTimeoutMs = 15000;

// Connection parameters requested before connect()
// (NimBLEClient::setConnectionParams()). Intervals are in 1.25ms units, the
// supervision timeout in 10ms units. NimBLE's default interval is 30-50ms;
// connect + discovery + auth + command send are sequential round-trips, so a
// shorter interval speeds up the whole flow. Only the interval is tightened;
// the supervision timeout stays at NimBLE's default so a dropped link is still
// noticed as quickly as before. Deliberately conservative, and PENDING
// ON-HARDWARE VALIDATION like the rest of the BLE timing.
constexpr uint16_t kConnIntervalMin = 12;          // 15ms
constexpr uint16_t kConnIntervalMax = 24;          // 30ms
constexpr uint16_t kConnLatency = 0;               // no skipped events
constexpr uint16_t kConnSupervisionTimeout = 256;  // 2.56s (NimBLE default)

// How often the auth wait loop polls the notify queue (xQueueReceive's
// block time) -- short enough that cancelRequested()/the overall deadline
// are checked promptly, long enough not to spin the CPU for nothing.
constexpr uint32_t kAuthPollIntervalMs = 20;

// Same role as kAuthPollIntervalMs above, for sendCommand()'s wait loop
// (stage 5) -- identical value, kept as its own named constant rather than
// reused so the two loops' tuning can diverge later without conflating
// "the auth handshake's poll cadence" with "a single command's poll
// cadence" in a diff.
constexpr uint32_t kCommandPollIntervalMs = 20;

// Review correction (LOW-MEDIUM, independent stage-5 review): this
// protocol has no request id/sequence number, so sendCommand() can't
// fully distinguish a stale reply to a PREVIOUS (timed-out) command from
// the real reply to a new one if the same command is retried quickly and
// the unit's late answer to the old request arrives after the new
// request's own pre-write drain but before the unit's real answer to the
// new request. Documented, not claimed fixable, in sendCommand()'s own
// comment -- this constant is the one mitigation that IS possible without
// protocol support: after a timeout, the NEXT call gives any such
// straggler a short grace window to arrive (and be drained) before
// sending its own request, shrinking but not eliminating the race.
constexpr uint32_t kLateReplyGraceMs = 250;

// Set true when sendCommand() returns via its timeout path; read (and
// cleared) at the top of the NEXT sendCommand() call to trigger the grace
// drain above. Arduino-task-only (sendCommand() is never called
// concurrently with itself), so a plain bool is fine -- unlike
// g_disconnectPending/g_client, nothing on the NimBLE host task ever
// touches this one.
bool g_previousCommandTimedOut = false;

// Review correction (MEDIUM, stage-4 Opus review): plain NimBLEClient*,
// read from ClientCallbacks::onDisconnect()/onNotify() on the NimBLE host
// task and written from the Arduino task, is a data race; made atomic so
// the identity checks in both callbacks below (added by the same review
// correction) see a consistent value rather than a torn/stale read.
std::atomic<NimBLEClient*> g_client{nullptr};

// Stage 5: the subscribed UART characteristic, kept at file scope so
// sendCommand() (called from the Ready/command-menu state, well after
// connectAndAuthenticate() has returned) can still reach it -- previously
// `characteristic` was a plain local inside connectAndAuthenticate(), which
// was fine when the only writer was that same function's own auth-wait
// loop. Set once subscribe() succeeds (see connectAndAuthenticate()), and
// cleared in lockstep with g_client everywhere g_client is cleared
// (cleanupAndFail(), disconnect()) -- same reasoning as g_client itself:
// sendCommand() only ever reads it from the Arduino task, same task that
// sets/clears it, so plain-atomic (not mutex) is enough, matching g_client.
std::atomic<NimBLERemoteCharacteristic*> g_characteristic{nullptr};

std::atomic<bool> g_disconnectPending{false};
std::atomic<int> g_lastDisconnectReasonCode{0};

QueueHandle_t g_notifyQueue = nullptr;

class ClientCallbacks : public NimBLEClientCallbacks {
 public:
  // Runs on the NimBLE host task. Fires for ANY disconnect -- one that
  // happens mid-handshake (the connectAndAuthenticate() wait loop checks
  // g_disconnectPending directly) and one that happens later while idle in
  // Ready (ui.cpp polls isConnected()/takeDisconnectReason() instead).
  //
  // Review correction (MEDIUM, stage-4 Opus review): a single
  // ClientCallbacks instance is reused across every connection attempt
  // (deleteCallbacks=false, see connectAndAuthenticate()), and
  // NimBLEDevice::deleteClient() defers the ACTUAL object delete until the
  // real GAP disconnect event fires -- so a client torn down by
  // cleanupAndFail()/disconnect() can still deliver a LATE onDisconnect()
  // here after this file has already moved on to (or started) a different
  // attempt. Without this identity check, that stale callback would set
  // g_disconnectPending for whichever attempt happens to be current when
  // it finally arrives, producing a false "Disconnected" on a brand new,
  // otherwise-healthy connection. cleanupAndFail()/disconnect() clear
  // g_client to nullptr (or to a new client's pointer) BEFORE deleting the
  // old one, specifically so this comparison can tell a late callback
  // from the CURRENT connection's callback apart.
  //
  // Residual risk, not fully eliminated (documented, not silently
  // claimed solved): if the old client's deferred delete completes and a
  // new NimBLEClient happens to be allocated at the exact same address
  // before this stale callback arrives, the identity check would be
  // fooled. Considered unlikely enough at this protocol's connection
  // cadence to accept for this stage rather than add a generation
  // counter on top.
  void onDisconnect(NimBLEClient* client, int reason) override {
    if (client != g_client.load()) {
      return;
    }
    g_lastDisconnectReasonCode = reason;
    g_disconnectPending = true;
  }
};

ClientCallbacks g_clientCallbacks;

// Runs on the NimBLE host task (per subscribe()'s notify_callback doc
// comment in NimBLERemoteCharacteristic.h) -- copies the payload onto the
// heap and hands ownership to the queue; the consumer
// (connectAndAuthenticate()'s wait loop, on the Arduino task) takes
// ownership back out and deletes it. Kept tiny and allocation-only (no
// other NimBLE API calls besides getClient(), a simple accessor) since it
// runs on NimBLE's own task.
//
// Review correction (MEDIUM, stage-4 Opus review): same class of bug as
// ClientCallbacks::onDisconnect() above -- a notification from a
// characteristic belonging to a client this file has already torn down
// (or superseded with a new attempt) must not be queued as if it belonged
// to the current attempt. See onDisconnect()'s comment for the identity-
// check rationale and its documented residual risk.
void onNotify(NimBLERemoteCharacteristic* characteristic, uint8_t* data, size_t length,
              bool /*isNotify*/) {
  if (characteristic == nullptr || characteristic->getClient() != g_client.load()) {
    return;
  }
  auto* payload = new std::vector<uint8_t>(data, data + length);
  if (g_notifyQueue == nullptr || xQueueSend(g_notifyQueue, &payload, 0) != pdTRUE) {
    // Queue missing or full (shouldn't happen at this protocol's traffic
    // rate) -- drop rather than leak or block the NimBLE host task.
    delete payload;
  }
}

// Drains and frees any queued-but-unconsumed notification payloads --
// called when tearing down a connection attempt so a stale payload from
// one attempt can't be misread as belonging to the next.
void drainNotifyQueue() {
  if (g_notifyQueue == nullptr) {
    return;
  }
  std::vector<uint8_t>* payload = nullptr;
  while (xQueueReceive(g_notifyQueue, &payload, 0) == pdTRUE) {
    delete payload;
  }
}

// How long to wait, in the specific case where the client we're about to
// delete has ALREADY transitioned to disconnected (as opposed to one we
// are initiating the disconnect on ourselves), before actually freeing it.
//
// Review correction (LOW-MEDIUM, stage-4 Opus review): NimBLEClient.cpp's
// own GAP event handler, on the NimBLE host task, sets m_connStatus =
// DISCONNECTED a few instructions BEFORE it finishes reading
// m_config.deleteOnDisconnect in that same handler. isConnected() (and
// hence this file's own disconnect-detection) can observe "disconnected"
// from the Arduino task in that narrow window, and NimBLEDevice::
// deleteClient() -- seeing m_connStatus already DISCONNECTED, not
// CONNECTED/DISCONNECTING -- takes its "delete immediately" branch rather
// than its deferred-delete branch, which could free the object while the
// host task is still inside that same handler (a cross-core
// use-after-free). This short delay is a pragmatic mitigation, not a
// complete fix -- the fully correct fix (deferred to a later stage,
// flagged here rather than silently claimed solved) is to never delete
// from the Arduino task at all: NimBLEClient::setSelfDelete(true, true)
// plus only ever clearing this file's own g_client pointer from here.
constexpr uint32_t kPreDeleteGraceMs = 5;

void deleteClientSafely(NimBLEClient* client) {
  if (client == nullptr) {
    return;
  }
  if (!client->isConnected()) {
    vTaskDelay(pdMS_TO_TICKS(kPreDeleteGraceMs));
  }
  NimBLEDevice::deleteClient(client);
}

// Common cleanup for every connectAndAuthenticate() failure/cancellation
// path: delete the NimBLEClient, drop any stale queued notifications,
// resume scanning (per this stage's brief -- see ble_client.h's doc
// comment on connectAndAuthenticate()), and build the ConnectResult to
// return.
//
// NimBLEDevice::deleteClient() (verified directly against
// NimBLEDevice.cpp) already does the right thing regardless of connection
// state: if CONNECTED/DISCONNECTING it calls disconnect() itself and
// defers the actual delete until the GAP disconnect event completes; if
// CONNECTING it cancels the attempt and defers similarly; otherwise it
// deletes immediately (see deleteClientSafely()'s comment on the narrow
// risk in that last case). So this deliberately does NOT call
// client->disconnect() itself first -- that would just be redundant with
// what deleteClient() already does, not a correctness issue either way.
ConnectResult cleanupAndFail(NimBLEClient* client, ConnectStatus status, const std::string& detail) {
  // Clear g_client to nullptr BEFORE deleting -- this is what lets
  // ClientCallbacks::onDisconnect()/onNotify()'s identity checks (see
  // their comments above) recognize a late callback from THIS client as
  // stale once it's no longer the current one. Guarded by a
  // compare-so-we-only-clear-our-own-pointer, even though in this
  // specific call graph (connectAndAuthenticate() calling this
  // synchronously, single Arduino task) g_client can't actually have
  // changed to something else first -- cheap insurance against that
  // assumption changing later.
  NimBLEClient* expected = client;
  g_client.compare_exchange_strong(expected, nullptr);
  // Stage 5: the characteristic belongs to this same connection attempt --
  // clear it unconditionally in lockstep with g_client above, same as
  // disconnect() below does. Harmless on the paths where it was never set
  // this attempt (e.g. a failure before subscribe() ever ran).
  g_characteristic = nullptr;
  deleteClientSafely(client);
  g_disconnectPending = false;
  drainNotifyQueue();

  ConnectResult result;
  result.status = status;
  result.detail = detail;

  // startScan() needs g_scan, which begin() always sets before this
  // function can ever run -- safe to call unconditionally here.
  NimBLEScan* scan = NimBLEDevice::getScan();
  if (scan != nullptr) {
    scan->start(0, false, true);
  }

  return result;
}

// Review correction round 2 (LOW, independent stage-4 review): a
// disconnect that happens to land during getService()/getCharacteristic()/
// subscribe() -- as opposed to during the auth wait loop further below,
// which already checks g_disconnectPending directly -- was being reported
// as whatever generic failure that blocking call itself returned
// (ServiceNotFound/CharacteristicNotFound/SubscribeFailed), even though the
// REAL cause was already recorded in g_disconnectPending by
// ClientCallbacks::onDisconnect() racing with that call. PLAN.md section 6
// item 5 asks to "show the reason" on any disconnect; a misleading
// "service not found" instead of "the unit dropped the connection" is the
// kind of thing that would send someone chasing the wrong problem on real
// hardware. Not applied to the initial connect() failure above (or to
// Cancelled, which has its own clear meaning): a disconnect callback can't
// fire before a GAP connection has ever existed, so checking there would
// be a harmless no-op, not a real fix.
ConnectResult cleanupAndFailPreferringDisconnect(NimBLEClient* client, ConnectStatus fallbackStatus,
                                                   const std::string& fallbackDetail) {
  // Read BEFORE cleanupAndFail() runs -- it unconditionally clears
  // g_disconnectPending itself, so it must be checked first here.
  if (g_disconnectPending.load()) {
    const std::string detail =
        "Disconnected: " +
        std::string(NimBLEUtils::returnCodeToString(g_lastDisconnectReasonCode.load()));
    return cleanupAndFail(client, ConnectStatus::Disconnected, detail);
  }
  return cleanupAndFail(client, fallbackStatus, fallbackDetail);
}

// Writes `frame` to `characteristic`, preferring write-with-response
// (waits for the unit to ack) and falling back to write-without-response
// if that's all the characteristic supports -- per this stage's brief.
bool writeFrame(NimBLERemoteCharacteristic* characteristic, const std::vector<uint8_t>& frame,
                 std::string& error) {
  if (characteristic->canWrite()) {
    if (characteristic->writeValue(frame.data(), frame.size(), /*response=*/true)) {
      return true;
    }
    error = "Write (with response) to the unit failed.";
    return false;
  }
  if (characteristic->canWriteNoResponse()) {
    if (characteristic->writeValue(frame.data(), frame.size(), /*response=*/false)) {
      return true;
    }
    error = "Write (without response) to the unit failed.";
    return false;
  }
  error = "The KARR characteristic does not support writing.";
  return false;
}

// Single KeyStore instance used to answer auth challenges -- separate
// from key_command.cpp's own instance (KeyStore holds no member state, so
// multiple instances over the same NVS namespace/keys are safe; see
// key_store.h).
KeyStore g_keyStore;

} // namespace

void BleClient::begin() {
  NimBLEDevice::init("");

  g_notifyQueue = xQueueCreate(8, sizeof(std::vector<uint8_t>*));

  g_scan = NimBLEDevice::getScan();

  // Review correction (HIGH, stage 3 review): setScanCallbacks()'s default
  // wantDuplicates is false, which tells the NimBLE controller to filter
  // repeat advertisements from the same address (NimBLEScan::start() calls
  // setDuplicateFilter(1) in that case -- confirmed against
  // NimBLEScan.cpp). That left each candidate reported to onResult()
  // roughly once, so "update RSSI/name on repeat sightings" almost never
  // actually ran -- RSSI stayed frozen at its first-seen value except when
  // the controller's own dedup cache happened to overflow. Passing `true`
  // here disables that controller-side filtering so onResult() keeps
  // firing for every advertisement, which is what the candidate-tracking
  // logic below (and the evidence-accumulation comment on nameMatched/
  // serviceMatched) was written assuming.
  g_scan->setScanCallbacks(&g_scanCallbacks, /*wantDuplicates=*/true);
  g_scan->setActiveScan(true);

  // Review correction (HIGH, stage 3 review): NimBLEScan's own internal
  // result cache (m_scanResults, separate from this file's g_candidates)
  // defaults to unlimited (setMaxResults(0xFF) is effectively "no limit" --
  // confirmed against NimBLEScan.cpp) and is only cleared when a scan
  // *ends*. start(0, ...) below scans indefinitely, so without this call
  // that internal cache would grow for every advertisement seen (not just
  // candidates) for as long as the firmware runs -- slow heap exhaustion,
  // plus a linear scan of that growing list on every single advertisement.
  // setMaxResults(0) tells NimBLE not to keep that internal list at all and
  // rely purely on the callback, which is safe here since onResult() above
  // already copies out everything it needs (address/name/RSSI/service
  // flag) before returning -- it never holds onto the NimBLEAdvertisedDevice
  // pointer past the callback.
  g_scan->setMaxResults(0);

  // Interval/window in ms, not specified by PLAN.md -- chosen as a
  // reasonable default for a handheld scanner (frequent enough to pick up
  // nearby advertisers promptly; window < interval per NimBLE's own
  // requirement so the radio has time to also handle other BLE duties).
  // Flagged here for a reviewer to retune against real hardware if needed.
  g_scan->setInterval(100);
  g_scan->setWindow(80);
}

void BleClient::startScan() {
  if (g_scan == nullptr) {
    return;
  }
  // duration=0 means "scan indefinitely, until stop() is called" in
  // NimBLEScan::start() -- confirmed against NimBLEScan.cpp, not assumed.
  // isContinue=false so clearResults()/stats reset on a fresh start();
  // restart=true so calling this again (e.g. after a stopScan()) always
  // takes effect even if a scan is still technically in progress.
  g_scan->start(0, false, true);
}

void BleClient::stopScan() {
  if (g_scan == nullptr) {
    return;
  }
  g_scan->stop();
}

std::vector<BleCandidate> BleClient::candidates() {
  std::vector<BleCandidate> result;

  xSemaphoreTake(g_candidatesMutex, portMAX_DELAY);
  // Read `now` AFTER taking the lock. onResult() stamps lastSeenMs under this
  // same mutex, so reading now inside the critical section guarantees now >=
  // every stored lastSeenMs (millis() is monotonic). Reading it before the
  // lock would let a sighting that fires in the gap stamp lastSeenMs > now, so
  // the unsigned (now - lastSeenMs) would underflow to a huge value and wrongly
  // prune a unit that was just seen. (A genuine millis() wrap is still handled
  // by candidate_freshness.h's wraparound-safe subtraction.)
  const uint32_t now = millis();
  // Prune candidates not seen advertising within kCandidateMaxAgeMs so a unit
  // that has left range drops off the scan list and stops being an auto-sweep
  // target, rather than lingering with a frozen RSSI (ports the apps' shared
  // DiscoveryFreshness / pruneStaleDevices). This is the single access point
  // for g_candidates, so pruning here covers BOTH drawScanList()'s snapshot
  // and runSweepTick()'s target scan, and keeps the map bounded.
  for (auto it = g_candidates.begin(); it != g_candidates.end();) {
    if (isCandidateStale(now, it->second.lastSeenMs, kCandidateMaxAgeMs)) {
      it = g_candidates.erase(it);
    } else {
      ++it;
    }
  }
  result.reserve(g_candidates.size());
  for (const auto& entry : g_candidates) {
    result.push_back(entry.second);
  }
  xSemaphoreGive(g_candidatesMutex);

  // Strongest signal first (RSSI is negative dBm; less negative = closer /
  // stronger). A stable sort leaves same-RSSI entries in map (address)
  // order rather than reshuffling them run to run -- PLAN.md only asks for
  // "simple RSSI-descending", not an exact replica of the Kotlin
  // tier-then-RSSI-then-name comparator.
  std::stable_sort(result.begin(), result.end(),
                    [](const BleCandidate& a, const BleCandidate& b) { return a.rssi > b.rssi; });

  return result;
}

void BleClient::clearCandidates() {
  xSemaphoreTake(g_candidatesMutex, portMAX_DELAY);
  g_candidates.clear();
  xSemaphoreGive(g_candidatesMutex);
}

ConnectResult BleClient::connectAndAuthenticate(
    const BleCandidate& candidate, const std::function<void(const std::string&)>& statusCallback,
    const std::function<bool()>& cancelRequested) {
  auto notify = [&](const std::string& message) {
    if (statusCallback) {
      statusCallback(message);
    }
  };
  auto cancelled = [&]() { return cancelRequested && cancelRequested(); };

  stopScan();
  g_disconnectPending = false;
  // A timed-out sendCommand() from a PREVIOUS connection has no bearing on
  // this fresh one -- don't carry its grace-delay flag over.
  g_previousCommandTimedOut = false;
  drainNotifyQueue();

  notify("Connecting...");
  if (cancelled()) {
    return cleanupAndFail(nullptr, ConnectStatus::Cancelled, "Cancelled.");
  }

  const NimBLEAddress address(candidate.address, candidate.addressType);
  NimBLEClient* client = NimBLEDevice::createClient(address);
  if (client == nullptr) {
    return cleanupAndFail(nullptr, ConnectStatus::ConnectFailed,
                           "Could not allocate a BLE client (max connections reached?).");
  }
  g_client = client;
  // deleteCallbacks=false: g_clientCallbacks is a static, file-scope
  // object, not something NimBLEClient should ever try to delete.
  client->setClientCallbacks(&g_clientCallbacks, /*deleteCallbacks=*/false);
  client->setConnectTimeout(kConnectTimeoutMs);
  // Faster round-trips for connect + auth + send; see the constants' comment.
  client->setConnectionParams(kConnIntervalMin, kConnIntervalMax, kConnLatency,
                              kConnSupervisionTimeout);
  // Review correction round 2 (LOW, independent stage-4 review of the
  // round-1 comment below): NimBLEClient's default connectFailRetries is
  // 2, and connect()'s actual internal wait is
  // (timeout + 7*connIntervalMax) * (connectFailRetries + 1) -- confirmed
  // directly in NimBLEClient.cpp's connect(). The round-1 comment's "~3x
  // for an unresponsive peer" framing was imprecise, though: those retries
  // only fire on a specific GAP error (0x3e, connection-establishment
  // failure), not on a peer that's simply absent/out of range -- an
  // absent peer times out through the host's own single connect duration
  // either way, retries or not. 0x3e failures ARE common on ESP32 in
  // practice, so the real trade-off setConnectRetries(0) makes is:
  // this step's worst case is now reliably bounded near kConnectTimeoutMs
  // (useful since this whole call can't be cancelled mid-flight -- see
  // this function's header comment), at the cost of giving up retrying a
  // transient 0x3e that a second attempt might have recovered from. A
  // future tuning option, not applied here to avoid changing already-
  // reviewed behavior without a reason to: setConnectRetries(1) with a
  // shorter per-attempt kConnectTimeoutMs, trading some of that bound back
  // for resilience to a single transient failure.
  client->setConnectRetries(0);

  // NOTE (documented gap, see ble_client.h's doc comment on this
  // function): connect() below blocks synchronously inside NimBLE with no
  // way for this loop to interrupt it mid-call -- cancellation can only be
  // checked BETWEEN steps, not during this particular one.
  if (!client->connect()) {
    return cleanupAndFail(client, ConnectStatus::ConnectFailed,
                           "Could not connect to the unit (" +
                               std::string(NimBLEUtils::returnCodeToString(client->getLastError())) +
                               ").");
  }

  notify("Discovering service...");
  if (cancelled()) {
    return cleanupAndFail(client, ConnectStatus::Cancelled, "Cancelled.");
  }

  // Static: parsed once, not once per connection attempt -- same reasoning
  // as the scan callback's kUartServiceUuidParsed above.
  static const NimBLEUUID kServiceUuid{std::string(kUartServiceUuid)};
  static const NimBLEUUID kCharacteristicUuid{std::string(kUartCharacteristicUuid)};

  NimBLERemoteService* service = client->getService(kServiceUuid);
  if (service == nullptr) {
    return cleanupAndFailPreferringDisconnect(client, ConnectStatus::ServiceNotFound,
                                               "KARR UART service not found on this device.");
  }

  NimBLERemoteCharacteristic* characteristic = service->getCharacteristic(kCharacteristicUuid);
  if (characteristic == nullptr) {
    return cleanupAndFailPreferringDisconnect(client, ConnectStatus::CharacteristicNotFound,
                                               "KARR UART characteristic not found on this device.");
  }

  notify("Subscribing...");
  if (cancelled()) {
    return cleanupAndFail(client, ConnectStatus::Cancelled, "Cancelled.");
  }

  drainNotifyQueue();  // discard anything queued before subscribe() below.
  if (!characteristic->subscribe(/*notifications=*/true, onNotify, /*response=*/true)) {
    return cleanupAndFailPreferringDisconnect(client, ConnectStatus::SubscribeFailed,
                                               "Could not subscribe to the unit's UART characteristic.");
  }

  // Stage 5: make the subscribed characteristic reachable from
  // sendCommand(), called later from the Ready/command-menu state, well
  // after this function has returned. Set as soon as subscribe() succeeds
  // (not gated on auth completing below) -- harmless either way, since
  // sendCommand() is only ever actually invoked by ui.cpp once this
  // function has already returned Authenticated.
  g_characteristic = characteristic;

  notify("Authenticating...");

  // KeyLookup bound to KeyStore::lookup(); keyPurposeForMode()
  // (lib/karr_protocol/auth.h) maps the unit's reported KarrDeviceMode to
  // Customer/Dealer. Revision (real-hardware correction, see
  // key_store.h's header comment): no longer passes `candidate.name` --
  // the real app's own key storage is never keyed by serial, only by
  // purpose, so there's nothing here for it to look up by. `candidate` is
  // still captured and used elsewhere in this function (the serial
  // substitution inside legacyAnswerChallenge(), via session.onPacket()'s
  // own unitSerial parameter below) -- that is a completely different,
  // unaffected mechanism; only the KEY-BYTES lookup changed.
  KarrAuthenticationSession session([](KarrDeviceMode mode, std::vector<uint8_t>& outKey) {
    return g_keyStore.lookup(keyPurposeForMode(mode), outKey);
  });

  // Review correction (LOW, stage-4 Opus review): a deadline computed as
  // "millis() + budget" and compared with "millis() > deadline" breaks
  // across millis()'s uint32_t wraparound (~49.7 days of uptime) -- right
  // at the wrap, this could time out instantly or never time out.
  // Comparing ELAPSED time instead (current - start) is wraparound-safe
  // because unsigned subtraction itself wraps consistently either way.
  const uint32_t startMs = millis();
  ConnectResult result;
  bool done = false;

  while (!done) {
    if (g_disconnectPending.load()) {
      const std::string detail =
          "Disconnected: " +
          std::string(NimBLEUtils::returnCodeToString(g_lastDisconnectReasonCode.load()));
      g_disconnectPending = false;
      // The link is already gone -- no live client to disconnect() again,
      // but still delete/clear it and resume scanning.
      return cleanupAndFail(client, ConnectStatus::Disconnected, detail);
    }
    if (cancelled()) {
      return cleanupAndFail(client, ConnectStatus::Cancelled, "Cancelled.");
    }
    if ((millis() - startMs) >= kAuthTimeoutMs) {
      return cleanupAndFail(client, ConnectStatus::AuthTimeout,
                             "Timed out waiting for the unit to authenticate.");
    }

    std::vector<uint8_t>* payload = nullptr;
    if (xQueueReceive(g_notifyQueue, &payload, pdMS_TO_TICKS(kAuthPollIntervalMs)) != pdTRUE) {
      continue;  // nothing arrived this tick -- loop back and re-check timeout/cancel.
    }

    const PacketParseResult parsed = QtProtocolCodec::parse(*payload);
    delete payload;
    if (!parsed.ok) {
      // Not a well-formed ORIGINAL-mode frame -- ignore and keep waiting,
      // same as the Kotlin side treats an unparsable notification (no
      // AuthenticationAction to react to).
      continue;
    }

    const AuthAction action = session.onPacket(candidate.name, parsed.packet);
    switch (action.type) {
      case AuthActionType::Send: {
        const std::vector<uint8_t> frame = QtProtocolCodec::generateOriginal(action.command, action.payload);
        std::string writeError;
        if (!writeFrame(characteristic, frame, writeError)) {
          return cleanupAndFail(client, ConnectStatus::AuthFailed, writeError);
        }
        break;
      }
      case AuthActionType::Authenticated: {
        result.status = ConnectStatus::Authenticated;
        result.detail = "Authenticated.";
        result.unitMode = action.unitMode;
        result.hasUnitModel = action.hasUnitModel;
        result.unitModel = action.unitModel;
        done = true;
        break;
      }
      case AuthActionType::Failed: {
        return cleanupAndFail(client, ConnectStatus::AuthFailed, action.failureReason);
      }
      case AuthActionType::None:
      default:
        break;  // not an actionable packet (e.g. an ACK) -- keep waiting.
    }
  }

  // Success: stay connected, leave scanning stopped (per this function's
  // doc comment in ble_client.h) -- g_client stays set for
  // isConnected()/disconnect() to act on from the Ready state.
  return result;
}

bool BleClient::isConnected() {
  NimBLEClient* client = g_client.load();
  return client != nullptr && client->isConnected();
}

bool BleClient::takeDisconnectReason(std::string& reason) {
  if (!g_disconnectPending.exchange(false)) {
    return false;
  }
  reason = "Disconnected: " +
           std::string(NimBLEUtils::returnCodeToString(g_lastDisconnectReasonCode.load()));
  return true;
}

void BleClient::disconnect() {
  // Swap g_client to nullptr and act on whatever it held -- same
  // identity-check rationale as cleanupAndFail() (see its comment): this
  // must happen BEFORE deleteClientSafely() so a late callback for the
  // client being torn down here is recognized as stale.
  NimBLEClient* client = g_client.exchange(nullptr);
  // Stage 5: same lockstep-clear as cleanupAndFail() -- see g_characteristic's
  // declaration comment.
  g_characteristic = nullptr;
  deleteClientSafely(client);
  g_disconnectPending = false;
  drainNotifyQueue();
}

bool BleClient::pollUnsolicited(QtCommand& outCmd, std::vector<uint8_t>& outPayload) {
  if (!isConnected() || g_notifyQueue == nullptr) {
    return false;
  }

  std::vector<uint8_t>* payload = nullptr;
  if (xQueueReceive(g_notifyQueue, &payload, 0) != pdTRUE) {
    return false;
  }

  const PacketParseResult parsed = QtProtocolCodec::parse(*payload);
  delete payload;  // ownership came with the dequeue, same as sendCommand().

  QtCommand command;
  if (!parsed.ok || !parsed.packet.command(command)) {
    return false;
  }
  if (command != QtCommand::VehicleEvent && command != QtCommand::RemoteLearnt &&
      command != QtCommand::RemoteTestReceived) {
    return false;
  }
  outCmd = command;
  outPayload = parsed.packet.payload;
  return true;
}

CommandResult BleClient::sendCommand(QtCommand command, uint32_t timeoutMs,
                                      const std::vector<uint8_t>& payload,
                                      bool acceptGenericAck) {
  CommandResult result;

  // The one failure path callable (and worth exercising) with no real
  // KARR unit in range -- see this stage's verification notes.
  if (!isConnected()) {
    result.error = "Not connected.";
    return result;
  }

  NimBLERemoteCharacteristic* characteristic = g_characteristic.load();
  if (characteristic == nullptr) {
    // Shouldn't be reachable if isConnected() just returned true --
    // g_characteristic and g_client are set/cleared together (see
    // g_characteristic's declaration comment) -- but fail closed rather
    // than hand a null pointer to writeFrame() below on the strength of
    // that invariant alone.
    result.error = "Not connected.";
    return result;
  }

  // Review correction (LOW-MEDIUM, independent stage-5 review): if the
  // PREVIOUS call timed out, its request might still get an answer from
  // the unit any moment now -- give that straggler a short window to
  // actually arrive (and the drain below to actually catch it) before
  // sending this new request, rather than drain-then-immediately-write,
  // which only catches what had already arrived by the time this line
  // runs. See kLateReplyGraceMs's declaration for why this can reduce but
  // not eliminate the underlying ambiguity (no sequence number).
  if (g_previousCommandTimedOut) {
    g_previousCommandTimedOut = false;
    vTaskDelay(pdMS_TO_TICKS(kLateReplyGraceMs));
  }

  // Drop anything that arrived before THIS specific request was sent
  // (e.g. a stray late notification left over from the previous command,
  // or the tail of an in-flight one) -- same hygiene as the subscribe()-
  // time drain in connectAndAuthenticate() above.
  drainNotifyQueue();

  // Stage 6: `payload` defaults to empty (see ble_client.h), which is
  // correct for PLAN.md section 8's six read commands -- none of them take
  // one -- and threaded straight through for the two mutating commands
  // (ui.cpp's kCommandMenu LockDoors/UnlockDoors rows), which send `{0x00}`
  // here. The response-matching logic below this call is unchanged either
  // way.
  const std::vector<uint8_t> frame = QtProtocolCodec::generateOriginal(command, payload);
  std::string writeError;
  if (!writeFrame(characteristic, frame, writeError)) {
    result.error = writeError;
    return result;
  }

  // Same wraparound-safe "elapsed, not deadline" comparison as the auth
  // wait loop above, and for the same reason (millis() uint32_t wrap).
  const uint32_t startMs = millis();

  while (true) {
    // Peek, don't consume: unlike the auth wait loop (which owns the
    // entire handshake and so is the right place to consume/report a
    // disconnect itself), sendCommand() is called from a state
    // (Ready/command-menu) where ui.cpp ALREADY polls
    // isConnected()/takeDisconnectReason() on every tick to catch an
    // unprompted disconnect. Leaving g_disconnectPending set here means
    // that existing mechanism still fires normally right after this call
    // returns, and supplies the authoritative reason text -- this
    // function only needs to notice the flag to fail the in-flight
    // request promptly, not to own reporting it.
    if (g_disconnectPending.load()) {
      result.disconnected = true;
      result.error = "Disconnected: " +
                      std::string(NimBLEUtils::returnCodeToString(g_lastDisconnectReasonCode.load()));
      return result;
    }
    if ((millis() - startMs) >= timeoutMs) {
      g_previousCommandTimedOut = true;
      result.error = "Timed out waiting for the unit's response.";
      return result;
    }

    std::vector<uint8_t>* payload = nullptr;
    if (xQueueReceive(g_notifyQueue, &payload, pdMS_TO_TICKS(kCommandPollIntervalMs)) != pdTRUE) {
      continue;  // nothing arrived this tick -- loop back and re-check timeout/disconnect.
    }

    const PacketParseResult parsed = QtProtocolCodec::parse(*payload);
    delete payload;
    if (!parsed.ok) {
      // Not a well-formed ORIGINAL-mode frame -- ignore and keep waiting,
      // same tolerance the auth wait loop gives an unparsable notification.
      continue;
    }

    QtCommand responseCommand;
    if (!parsed.packet.command(responseCommand)) {
      // The code parsed but isn't one of this firmware's ported QtCommand
      // values (protocol.h only ports a small subset of the ~70 real
      // codes) -- can't possibly be the answer to a KNOWN read command, so
      // treat it the same as an unparsable frame: ignore, keep waiting,
      // rather than erroring out on traffic this firmware was never going
      // to be able to interpret as "the response" either way.
      continue;
    }

    // Review correction (MEDIUM, independent stage-5 review): matched to
    // the real app's BleCommandExchange.sendAndAwait() accepted-code set
    // -- {command, AckError, AckOk} -- rather than the stricter "any
    // recognized-but-different code is a hard error" rule this replaced
    // (see ble_client.h's doc comment on sendCommand() for why that rule
    // was wrong, not just differently opinionated: it would likely have
    // rejected a real unit's valid ACK_OK response).
    if (responseCommand == command) {
      result.ok = true;
      result.responsePayload = parsed.packet.payload;
      return result;
    }
    if (acceptGenericAck && responseCommand == QtCommand::AckOk) {
      // Also a success, same as the real app treats a generic ack as an
      // acceptable answer -- not every command necessarily comes back
      // with its own distinct response code on real hardware. When a caller
      // passes acceptGenericAck=false (the mode-change read-back), an AckOk
      // is NOT the answer: it falls through to the skip-and-keep-waiting path
      // below, so the loop waits for the real command frame (or AckError, or
      // the timeout), mirroring BleCommandExchange's {command, AckError} set.
      result.ok = true;
      result.wasGenericAck = true;
      result.responsePayload = parsed.packet.payload;
      return result;
    }
    if (responseCommand == QtCommand::AckError) {
      QtErrorCode errorCode;
      if (qtErrorCodeFromAckErrorPayload(parsed.packet.payload, errorCode)) {
        result.error = "The unit reported an error: " + qtErrorCodeDisplayName(errorCode) + ".";
      } else {
        // Mirrors QtErrorCode.fromAckError()'s own null case (payload
        // isn't exactly 1 byte, or that byte isn't one of the 6 known
        // codes) -- a generic message rather than guessing.
        result.error = "The unit reported an error for this command.";
      }
      return result;
    }
    // Any other recognized code: not an error, not the answer either --
    // skip it and keep waiting, same as BleCommandExchange.kt's
    // `.first { in acceptedCodes }` silently passes over anything outside
    // its accepted set rather than treating it as a failure.
  }
}

} // namespace karr
