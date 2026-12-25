// Native tests for src/mode_change.* (CHANGE_MODE read-back classification).

#include <unity.h>

#include "mode_change.h"

using karr::classifyModeChange;
using karr::KarrDeviceMode;
using karr::ModeChangeOutcome;

void setUp(void) {}
void tearDown(void) {}

static void expectOutcome(karr::ModeChangeOutcome expected, karr::ModeChangeOutcome got) {
  TEST_ASSERT_EQUAL_INT(static_cast<int>(expected), static_cast<int>(got));
}

void test_confirmed_on_matching_readback(void) {
  expectOutcome(ModeChangeOutcome::Confirmed,
                classifyModeChange(KarrDeviceMode::User, true, true, KarrDeviceMode::User));
}

void test_mismatch_on_different_mode(void) {
  expectOutcome(ModeChangeOutcome::Mismatch,
                classifyModeChange(KarrDeviceMode::User, true, true, KarrDeviceMode::Valet));
}

void test_no_mode_byte_when_read_empty(void) {
  expectOutcome(ModeChangeOutcome::NoModeByte,
                classifyModeChange(KarrDeviceMode::User, true, false,
                                   KarrDeviceMode::Unconfigured));
}

void test_unverified_when_read_failed(void) {
  expectOutcome(ModeChangeOutcome::Unverified,
                classifyModeChange(KarrDeviceMode::User, false, false,
                                   KarrDeviceMode::Unconfigured));
}

// !readOk wins first.
void test_unverified_precedence_over_payload_flag(void) {
  expectOutcome(ModeChangeOutcome::Unverified,
                classifyModeChange(KarrDeviceMode::Dealer, false, true, KarrDeviceMode::Dealer));
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_confirmed_on_matching_readback);
  RUN_TEST(test_mismatch_on_different_mode);
  RUN_TEST(test_no_mode_byte_when_read_empty);
  RUN_TEST(test_unverified_when_read_failed);
  RUN_TEST(test_unverified_precedence_over_payload_flag);
  return UNITY_END();
}
