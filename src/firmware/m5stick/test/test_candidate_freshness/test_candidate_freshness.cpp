// Native tests for src/candidate_freshness.* (scan/sweep staleness pruning).

#include <unity.h>

#include "candidate_freshness.h"

using karr::isCandidateStale;

// The apps' shared DiscoveryFreshness window (MAX_AGE_MILLIS).
static const uint32_t kMaxAge = 10000;

void setUp(void) {}
void tearDown(void) {}

// Seen 2s ago, 10s window: fresh.
void test_fresh_recent_sighting(void) {
  TEST_ASSERT_FALSE(isCandidateStale(5000, 3000, kMaxAge));
}

// Seen this very tick (zero elapsed): fresh.
void test_fresh_zero_elapsed(void) {
  TEST_ASSERT_FALSE(isCandidateStale(3000, 3000, kMaxAge));
}

// Exactly maxAge old: the apps' DiscoveryFreshness prunes at elapsed >= MAX_AGE
// (its own test asserts expired at exactly lastSeen + MAX_AGE), so a candidate
// exactly maxAgeMs old is already stale.
void test_boundary_exactly_max_age_is_stale(void) {
  TEST_ASSERT_TRUE(isCandidateStale(13000, 3000, kMaxAge));
}

// One millisecond past maxAge: stale.
void test_just_over_max_age_is_stale(void) {
  TEST_ASSERT_TRUE(isCandidateStale(13001, 3000, kMaxAge));
}

// millis() wrapped since the sighting: lastSeen was 6ms before the wrap
// (UINT32_MAX - 5), now is 5ms after it, so the true elapsed is 11ms. Against a
// 10s window that is still fresh -- the unsigned subtraction must not read the
// wrap as a ~4.29e9 ms elapsed and prune a unit that is still right there.
void test_wraparound_fresh(void) {
  TEST_ASSERT_FALSE(isCandidateStale(5u, 4294967290u, kMaxAge));
}

// Same 11ms-across-a-wrap elapsed, but against a 10ms window -> stale. Proves
// the wrap math yields the real 11ms (not 0, not ~4.29e9).
void test_wraparound_stale(void) {
  TEST_ASSERT_TRUE(isCandidateStale(5u, 4294967290u, 10u));
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_fresh_recent_sighting);
  RUN_TEST(test_fresh_zero_elapsed);
  RUN_TEST(test_boundary_exactly_max_age_is_stale);
  RUN_TEST(test_just_over_max_age_is_stale);
  RUN_TEST(test_wraparound_fresh);
  RUN_TEST(test_wraparound_stale);
  return UNITY_END();
}
