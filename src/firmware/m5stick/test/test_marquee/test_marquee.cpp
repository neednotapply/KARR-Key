// Native tests for src/marquee.* (highlighted-row label scrolling).

#include <unity.h>

#include <string>

#include "marquee.h"

using karr::marqueeSlice;

void setUp(void) {}
void tearDown(void) {}

static void expectSlice(const char* expected, const std::string& got) {
  TEST_ASSERT_EQUAL_STRING(expected, got.c_str());
}

void test_fits_returned_unchanged(void) {
  expectSlice("Lock", marqueeSlice("Lock", 7, 5000, 900, 250, 3));
}

void test_exact_width_unchanged(void) {
  expectSlice("Settings", marqueeSlice("Settings", 8, 5000, 900, 250, 3));
}

void test_overflow_hold_shows_start(void) {
  expectSlice("Diagnos", marqueeSlice("Diagnostics", 7, 0, 900, 250, 3));
}

void test_hold_boundary_inclusive(void) {
  expectSlice("Diagnos", marqueeSlice("Diagnostics", 7, 900, 900, 250, 3));
}

void test_one_step_after_hold(void) {
  expectSlice("iagnost", marqueeSlice("Diagnostics", 7, 1150, 900, 250, 3));
}

// One ms short of the first step: integer division keeps the offset at 0, so
// the glyph dwells for the whole step window rather than creeping.
void test_sub_step_dwell_holds_offset(void) {
  expectSlice("Diagnos", marqueeSlice("Diagnostics", 7, 1149, 900, 250, 3));
}

void test_wrap_shows_gap_then_restart(void) {
  expectSlice("s   Dia", marqueeSlice("Diagnostics", 7, 3400, 900, 250, 3));
}

void test_full_loop_returns_to_start(void) {
  expectSlice("Diagnos", marqueeSlice("Diagnostics", 7, 4400, 900, 250, 3));
}

void test_zero_maxchars_empty(void) {
  expectSlice("", marqueeSlice("x", 0, 5000, 900, 250, 3));
}

void test_zero_step_no_scroll(void) {
  expectSlice("Diagnos", marqueeSlice("Diagnostics", 7, 5000, 900, 0, 3));
}

void test_zero_gap_wraps_tight(void) {
  expectSlice("GHAB", marqueeSlice("ABCDEFGH", 4, 2400, 900, 250, 0));
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_fits_returned_unchanged);
  RUN_TEST(test_exact_width_unchanged);
  RUN_TEST(test_overflow_hold_shows_start);
  RUN_TEST(test_hold_boundary_inclusive);
  RUN_TEST(test_one_step_after_hold);
  RUN_TEST(test_sub_step_dwell_holds_offset);
  RUN_TEST(test_wrap_shows_gap_then_restart);
  RUN_TEST(test_full_loop_returns_to_start);
  RUN_TEST(test_zero_maxchars_empty);
  RUN_TEST(test_zero_step_no_scroll);
  RUN_TEST(test_zero_gap_wraps_tight);
  return UNITY_END();
}
