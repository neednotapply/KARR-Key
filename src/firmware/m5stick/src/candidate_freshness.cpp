#include "candidate_freshness.h"

namespace karr {

bool isCandidateStale(uint32_t nowMs, uint32_t lastSeenMs, uint32_t maxAgeMs) {
  // Unsigned wraparound-safe elapsed time: if millis() has wrapped since the
  // sighting, nowMs < lastSeenMs numerically, but (nowMs - lastSeenMs) in
  // uint32_t arithmetic is still the true elapsed milliseconds mod 2^32.
  return (nowMs - lastSeenMs) >= maxAgeMs;
}

}  // namespace karr
