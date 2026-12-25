#ifndef KARR_LOG_REDACT_H
#define KARR_LOG_REDACT_H

// Masks BLE MAC addresses in strings bound for the Serial log.
//
// A unit's BLE address is PII under the project's standing "no PII in logs"
// rule, yet the scan/connect/sweep code logs candidate labels (which are the
// advertised name when present, else the raw address) and result strings to
// Serial for hardware debugging. redactMacForLog() lets those call sites keep
// logging a useful breadcrumb while replacing any embedded MAC with a masked
// form, so a real-hardware serial capture never persists a full address. The
// ON-SCREEN label is never passed through this -- only the Serial copy.
//
// Framework-free (std::string only) so it is natively unit-testable, same
// pattern as vin_decode.* / response_decode.*.

#include <string>

namespace karr {

// Returns a copy of `text` in which every embedded MAC-style address -- six
// colon-separated hex byte pairs, e.g. "a1:b2:c3:d4:e5:f6" -- is masked to
// keep only its final octet: "**:**:**:**:**:f6". A label that is an
// advertised name (no MAC) passes through unchanged, as does any other text.
std::string redactMacForLog(const std::string& text);

}  // namespace karr

#endif  // KARR_LOG_REDACT_H
