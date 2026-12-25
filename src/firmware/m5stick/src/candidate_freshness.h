#pragma once

#include <cstdint>

namespace karr {

// A scan candidate is "stale" once maxAgeMs or more has elapsed since it was
// last seen advertising. The subtraction is unsigned and wraparound-safe -- the
// same millis() idiom the command-wait timeout uses (ble_client.cpp): across a
// 32-bit millis() wrap, (nowMs - lastSeenMs) still yields the true elapsed
// interval. The boundary matches the apps' shared DiscoveryFreshness check,
// which treats a device as present while elapsed < MAX_AGE_MILLIS and expired
// once elapsed >= MAX_AGE_MILLIS (= 10_000) -- its own test asserts a device is
// expired at exactly lastSeen + MAX_AGE_MILLIS -- so a candidate exactly
// maxAgeMs old is already stale.
bool isCandidateStale(uint32_t nowMs, uint32_t lastSeenMs, uint32_t maxAgeMs);

}  // namespace karr
