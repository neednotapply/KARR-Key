#ifndef KARR_BLE_CLASSIFY_H
#define KARR_BLE_CLASSIFY_H

// Stage 3 (PLAN.md section 11, step 3 / section 6 item 1): scan-time
// candidate classification.
//
// Framework-free on purpose, same reason lib/karr_protocol stayed
// framework-free (see PLAN.md section 4) -- no NimBLE/Arduino/M5Unified
// types here, so this is natively unit-testable from test/test_ble_classify.cpp
// without hardware.
//
// This is a DELIBERATELY SIMPLIFIED subset of the Kotlin reference,
// CompatibleKarrDevice.classify
// (../../shared/transport/src/main/java/com/karr/key/ble/CompatibleKarrDevice.kt).
// PLAN.md section 6 item 1 calls out exactly two checks to port and
// explicitly says NOT to port the rest:
//   (a) advertised name matches the Kotlin reference's two name-based
//       checks: a case-SENSITIVE trimmed "DR "/"QT " prefix, OR (separately)
//       an uppercased exact-serial shape ("DR"/"QT" + space + 7-8 hex
//       digits) -- NOT a single case-insensitive prefix check. An earlier
//       draft of this port merged both into one case-insensitive prefix
//       check, which matched a strictly larger (wrong) set of names than
//       the real app does -- e.g. "Dr Pepper Speaker" or "dr hello" would
//       have matched here but don't in CompatibleKarrDevice.kt. Fixed during
//       stage-3 review; see ble_classify.cpp for the corrected logic.
//   (b) the advertisement's service UUIDs include the Microchip
//       transparent UART service used by KARR units.
// Not ported (out of scope for this stage, per PLAN.md section 6 item 1):
//   - the exact-serial-format regex that distinguishes the Kotlin
//     CONFIRMED_FORMAT tier from the POSSIBLE tier,
//   - manufacturer-data dealer-frame decoding (recoverDealerEmbeddedName /
//     dealerUnitTypeCode / hasDealerVinTail and friends),
//   - the KARR/SWDS branded-name and 13-character dealer-base32-serial
//     fallback checks.
// Those can be added in a later stage if the simple name/service check
// turns out to need tightening against real-world false positives; PLAN.md
// treats the full tier system as a nice-to-have, not a stage-3 requirement.
//
// Simplification: rather than reproducing KarrCandidateTier
// (OTHER/POSSIBLE/CONFIRMED_FORMAT) and its evidence strings, this just
// tracks which of the two checks matched (nameMatched / serviceMatched) as
// independent booleans. That's enough for a "candidate or not" scan list
// and leaves a hook for showing *why* a device matched later, without
// committing to the Kotlin tier-ranking semantics this stage doesn't need.

#include <string>

namespace karr {

// The Microchip transparent UART service advertised by KARR units
// (PLAN.md section 6 GATT identifiers table). Kept as a plain string (not a
// NimBLEUUID) to keep this header framework-free; ble_client.cpp is
// responsible for comparing a real advertised UUID against this.
constexpr const char* kUartServiceUuid = "49535343-fe7d-4ae5-8fa9-9fafd205e455";

struct BleClassification {
  // Trimmed + uppercased advertised name starts with "DR " or "QT ".
  bool nameMatched = false;
  // The advertisement's service UUID list includes kUartServiceUuid.
  bool serviceMatched = false;

  bool isCandidate() const { return nameMatched || serviceMatched; }
};

// `name` is the raw advertised name, any case/whitespace -- this function
// does the trim+uppercase normalization itself. `hasUartService` is whether
// the caller already determined the UART service UUID is present among the
// advertisement's service UUIDs (done on the NimBLE side with a real UUID
// comparison, since that type isn't available here).
BleClassification classify(const std::string& name, bool hasUartService);

} // namespace karr

#endif // KARR_BLE_CLASSIFY_H
