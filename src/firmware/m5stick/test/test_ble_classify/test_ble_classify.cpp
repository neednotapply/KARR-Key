// PlatformIO Unity test for the stage-3 BLE scan classifier (PLAN.md
// section 11, step 3 / section 6 item 1). Runs on [env:native] -- no
// hardware needed. Kept as its own test suite directory (rather than
// appended to test_protocol/test_protocol.cpp) since it covers an unrelated
// module (src/ble_classify.*, not lib/karr_protocol). PlatformIO's test
// runner on this installed version needs each suite in its own
// test/<name>/ subdirectory (not just a loose test/test_*.cpp file) to keep
// their main()/setUp()/tearDown() from colliding at link time -- see
// test_protocol/test_protocol.cpp's history for why that one was moved.

#include <unity.h>

#include <string>

#include "ble_classify.h"

using karr::classify;

void setUp(void) {}
void tearDown(void) {}

// PLAN.md section 11 step 3 case 1: a name starting with "DR " or "QT "
// matches.
void test_name_prefix_dr_matches(void) {
  const karr::BleClassification result = classify("DR 12345678", false);
  TEST_ASSERT_TRUE(result.nameMatched);
  TEST_ASSERT_FALSE(result.serviceMatched);
  TEST_ASSERT_TRUE(result.isCandidate());
}

void test_name_prefix_qt_matches(void) {
  const karr::BleClassification result = classify("QT 87654321", false);
  TEST_ASSERT_TRUE(result.nameMatched);
  TEST_ASSERT_TRUE(result.isCandidate());
}

void test_name_prefix_matches_lowercase(void) {
  // Review correction: the plain "DR "/"QT " prefix check is case-sensitive
  // in the Kotlin reference, same as here. A fully lowercase name still
  // matches, but only because it also happens to have the exact serial
  // shape ("DR"/"QT" + space + 7-8 hex digits), which is checked
  // case-insensitively via a separate path -- see ble_classify.h/.cpp.
  const karr::BleClassification result = classify("dr 12345678", false);
  TEST_ASSERT_TRUE(result.nameMatched);
  TEST_ASSERT_TRUE(result.isCandidate());
}

// Review correction: a case-mangled look-alike that is NOT a well-formed
// serial must not match through either path. An earlier draft's merged
// case-insensitive prefix check would have wrongly matched this.
void test_case_mangled_lookalike_does_not_match(void) {
  const karr::BleClassification result = classify("Dr Pepper Speaker", false);
  TEST_ASSERT_FALSE(result.nameMatched);
  TEST_ASSERT_FALSE(result.isCandidate());
}

void test_name_prefix_matches_with_surrounding_whitespace(void) {
  const karr::BleClassification result = classify("  qt 11111111  ", false);
  TEST_ASSERT_TRUE(result.nameMatched);
  TEST_ASSERT_TRUE(result.isCandidate());
}

// PLAN.md section 11 step 3 case 2: a name that doesn't match and has no
// UART service UUID doesn't match.
void test_non_matching_name_and_no_uart_service_is_not_a_candidate(void) {
  const karr::BleClassification result = classify("Random Headphones", false);
  TEST_ASSERT_FALSE(result.nameMatched);
  TEST_ASSERT_FALSE(result.serviceMatched);
  TEST_ASSERT_FALSE(result.isCandidate());
}

void test_empty_name_and_no_uart_service_is_not_a_candidate(void) {
  const karr::BleClassification result = classify("", false);
  TEST_ASSERT_FALSE(result.isCandidate());
}

// Look-alike names (no "DR "/"QT " + space prefix) must not match -- same
// intent as the Kotlin comment on the POSSIBLE-tier check this subset is
// derived from (keeps "Drone"/"Dryer"/"QT-4" out).
void test_lookalike_name_does_not_match(void) {
  const karr::BleClassification result = classify("Drone Controller", false);
  TEST_ASSERT_FALSE(result.nameMatched);
  TEST_ASSERT_FALSE(result.isCandidate());
}

void test_short_name_without_space_does_not_match(void) {
  const karr::BleClassification result = classify("DR", false);
  TEST_ASSERT_FALSE(result.nameMatched);
  TEST_ASSERT_FALSE(result.isCandidate());
}

// PLAN.md section 11 step 3 case 3: a device with no matching name but the
// UART service UUID present does match.
void test_uart_service_present_matches_regardless_of_name(void) {
  const karr::BleClassification result = classify("Random Headphones", true);
  TEST_ASSERT_FALSE(result.nameMatched);
  TEST_ASSERT_TRUE(result.serviceMatched);
  TEST_ASSERT_TRUE(result.isCandidate());
}

void test_uart_service_present_with_empty_name_matches(void) {
  const karr::BleClassification result = classify("", true);
  TEST_ASSERT_TRUE(result.serviceMatched);
  TEST_ASSERT_TRUE(result.isCandidate());
}

// Both checks can match at once; isCandidate() must still be true (it's an
// OR, not an exclusive-or).
void test_both_checks_matching_is_still_a_single_candidate(void) {
  const karr::BleClassification result = classify("DR 12345678", true);
  TEST_ASSERT_TRUE(result.nameMatched);
  TEST_ASSERT_TRUE(result.serviceMatched);
  TEST_ASSERT_TRUE(result.isCandidate());
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_name_prefix_dr_matches);
  RUN_TEST(test_name_prefix_qt_matches);
  RUN_TEST(test_name_prefix_matches_lowercase);
  RUN_TEST(test_name_prefix_matches_with_surrounding_whitespace);
  RUN_TEST(test_case_mangled_lookalike_does_not_match);
  RUN_TEST(test_non_matching_name_and_no_uart_service_is_not_a_candidate);
  RUN_TEST(test_empty_name_and_no_uart_service_is_not_a_candidate);
  RUN_TEST(test_lookalike_name_does_not_match);
  RUN_TEST(test_short_name_without_space_does_not_match);
  RUN_TEST(test_uart_service_present_matches_regardless_of_name);
  RUN_TEST(test_uart_service_present_with_empty_name_matches);
  RUN_TEST(test_both_checks_matching_is_still_a_single_candidate);
  return UNITY_END();
}
