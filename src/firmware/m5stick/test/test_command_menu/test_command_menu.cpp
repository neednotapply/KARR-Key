// Native Unity test for the framework-free menu model (src/command_menu.*).
// Verifies the full 49-row recovered-operation catalog's shape and a set of
// provenance spot-checks against QtCommand/RecoveredWorkflowCatalog, per
// the firmware's own feature brief.

#include <unity.h>

#include <cstring>
#include <string>

#include "command_menu.h"
#include "protocol.h"

using karr::CommandMenuItem;
using karr::kCategories;
using karr::kCategoryCount;
using karr::kCommandMenu;
using karr::kCommandMenuCount;
using karr::QtCommand;

void setUp(void) {}
void tearDown(void) {}

bool isKnownCategory(const char* category) {
  for (size_t i = 0; i < kCategoryCount; ++i) {
    if (std::strcmp(category, kCategories[i]) == 0) {
      return true;
    }
  }
  return false;
}

void test_command_menu_count_is_49(void) {
  TEST_ASSERT_EQUAL_UINT32(49u, kCommandMenuCount);
}

// Every row's category must be exactly one of kCategories, and the
// per-category counts must sum to the full row count (each row maps to
// exactly one category -- trivially true for a single `category` field,
// but this also confirms no row's category string is a typo/unknown
// value).
void test_every_row_category_is_known_and_counts_sum_to_total(void) {
  size_t total = 0;
  for (size_t c = 0; c < kCategoryCount; ++c) {
    size_t count = 0;
    for (size_t i = 0; i < kCommandMenuCount; ++i) {
      if (std::strcmp(kCommandMenu[i].category, kCategories[c]) == 0) {
        ++count;
      }
    }
    total += count;
  }
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    TEST_ASSERT_TRUE_MESSAGE(isKnownCategory(kCommandMenu[i].category),
                              "row category must be one of kCategories");
  }
  TEST_ASSERT_EQUAL_UINT32(kCommandMenuCount, total);
}

const CommandMenuItem* findRow(QtCommand command, const std::vector<uint8_t>& payload) {
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    if (kCommandMenu[i].command == command && kCommandMenu[i].payload == payload) {
      return &kCommandMenu[i];
    }
  }
  return nullptr;
}

void test_immobilizer_output_row_requires_confirm_and_is_not_sweepable(void) {
  const CommandMenuItem* row = findRow(QtCommand::VehicleControl, {0x02});
  TEST_ASSERT_NOT_NULL(row);
  TEST_ASSERT_TRUE(row->mutating);
  TEST_ASSERT_TRUE(row->confirm);
  TEST_ASSERT_FALSE(row->sweepable);
}

void test_alarm_output_row_is_not_sweepable(void) {
  const CommandMenuItem* row = findRow(QtCommand::VehicleControl, {0x07});
  TEST_ASSERT_NOT_NULL(row);
  TEST_ASSERT_FALSE(row->sweepable);
  TEST_ASSERT_FALSE(row->confirm);
}

// Every ChangeMode row, every LearnDoors row, the SnowMode row and the
// ReadSpecificSetting row have sweepable==false; all other rows
// sweepable==true.
void test_sweepable_exclusions_match_expected_set(void) {
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    const CommandMenuItem& row = kCommandMenu[i];
    const bool expectedNonSweepable =
        row.command == QtCommand::ChangeMode || row.command == QtCommand::LearnDoors ||
        row.command == QtCommand::SnowMode || row.command == QtCommand::ReadSpecificSetting;
    if (expectedNonSweepable) {
      TEST_ASSERT_FALSE_MESSAGE(row.sweepable, row.label);
    } else {
      // The Alarm and Immob VehicleControl rows are also non-sweepable
      // (checked individually above); every remaining row must be
      // sweepable.
      const bool isAlarmOrImmob = row.command == QtCommand::VehicleControl &&
                                   row.payload.size() == 1 &&
                                   (row.payload[0] == 0x07 || row.payload[0] == 0x02);
      if (isAlarmOrImmob) {
        TEST_ASSERT_FALSE_MESSAGE(row.sweepable, row.label);
      } else {
        TEST_ASSERT_TRUE_MESSAGE(row.sweepable, row.label);
      }
    }
  }
}

// Only the Immob row has confirm==true.
void test_only_immobilizer_row_requires_confirm(void) {
  size_t confirmCount = 0;
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    if (kCommandMenu[i].confirm) {
      ++confirmCount;
      TEST_ASSERT_EQUAL(static_cast<int>(QtCommand::VehicleControl),
                         static_cast<int>(kCommandMenu[i].command));
      TEST_ASSERT_EQUAL_UINT32(1u, kCommandMenu[i].payload.size());
      TEST_ASSERT_EQUAL_UINT8(0x02, kCommandMenu[i].payload[0]);
    }
  }
  TEST_ASSERT_EQUAL_UINT32(1u, confirmCount);
}

void test_spot_check_silent_lock(void) {
  const CommandMenuItem* row = findRow(QtCommand::SilentLock, {0x00});
  TEST_ASSERT_NOT_NULL(row);
  TEST_ASSERT_TRUE(row->mutating);
}

void test_spot_check_clear_violations(void) {
  const CommandMenuItem* row = findRow(QtCommand::ClearViolations, {});
  TEST_ASSERT_NOT_NULL(row);
  TEST_ASSERT_TRUE(row->mutating);
}

void test_spot_check_remote_learn_on_and_off(void) {
  const CommandMenuItem* on = findRow(QtCommand::RemoteLearn, {0x01});
  const CommandMenuItem* off = findRow(QtCommand::RemoteLearn, {0x00});
  TEST_ASSERT_NOT_NULL(on);
  TEST_ASSERT_NOT_NULL(off);
  TEST_ASSERT_TRUE(on->mutating);
  TEST_ASSERT_TRUE(off->mutating);
}

void test_spot_check_reset_to_default(void) {
  const CommandMenuItem* row = findRow(QtCommand::ResetToDefault, {});
  TEST_ASSERT_NOT_NULL(row);
  TEST_ASSERT_TRUE(row->mutating);
}

void test_spot_check_immobilizer_output(void) {
  const CommandMenuItem* row = findRow(QtCommand::VehicleControl, {0x02});
  TEST_ASSERT_NOT_NULL(row);
  TEST_ASSERT_TRUE(row->mutating);
  TEST_ASSERT_TRUE(row->confirm);
}

// sweepArmNeedsConfirm() (ui.cpp's sweep-arm safety gate): exhaustively, for
// every row in kCommandMenu, it must exactly equal that row's `mutating`
// field -- this pins the predicate as the single source of truth ui.cpp is
// required to call rather than inlining `item.mutating` at the call site.
void test_sweep_arm_needs_confirm_matches_mutating_for_every_row(void) {
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    const CommandMenuItem& row = kCommandMenu[i];
    TEST_ASSERT_EQUAL_MESSAGE(row.mutating, karr::sweepArmNeedsConfirm(row), row.label);
  }
}

// The three destructive sweepable ops specifically must require confirm.
void test_sweep_arm_needs_confirm_true_for_destructive_sweepable_ops(void) {
  const CommandMenuItem* resetToDefault = findRow(QtCommand::ResetToDefault, {});
  const CommandMenuItem* clearRemotes = findRow(QtCommand::ClearRemotes, {});
  const CommandMenuItem* clearViolations = findRow(QtCommand::ClearViolations, {});
  TEST_ASSERT_NOT_NULL(resetToDefault);
  TEST_ASSERT_NOT_NULL(clearRemotes);
  TEST_ASSERT_NOT_NULL(clearViolations);
  TEST_ASSERT_EQUAL_STRING("Factory rst", resetToDefault->label);
  TEST_ASSERT_EQUAL_STRING("Clear rem", clearRemotes->label);
  TEST_ASSERT_EQUAL_STRING("Clear viol", clearViolations->label);
  TEST_ASSERT_TRUE(resetToDefault->sweepable);
  TEST_ASSERT_TRUE(clearRemotes->sweepable);
  TEST_ASSERT_TRUE(clearViolations->sweepable);
  TEST_ASSERT_TRUE(karr::sweepArmNeedsConfirm(*resetToDefault));
  TEST_ASSERT_TRUE(karr::sweepArmNeedsConfirm(*clearRemotes));
  TEST_ASSERT_TRUE(karr::sweepArmNeedsConfirm(*clearViolations));
}

// A representative read (ReadState) must NOT require confirm.
void test_sweep_arm_needs_confirm_false_for_read_state(void) {
  const CommandMenuItem* readState = findRow(QtCommand::ReadState, {});
  TEST_ASSERT_NOT_NULL(readState);
  TEST_ASSERT_FALSE(readState->mutating);
  TEST_ASSERT_FALSE(karr::sweepArmNeedsConfirm(*readState));
}

// 2-level nav helpers.
void test_category_nav_helpers_cover_every_row(void) {
  TEST_ASSERT_EQUAL_UINT32(kCategoryCount, karr::categoryCount());
  size_t total = 0;
  for (size_t c = 0; c < karr::categoryCount(); ++c) {
    const size_t n = karr::operationCountInCategory(c);
    total += n;
    for (size_t k = 0; k < n; ++k) {
      const size_t masterIndex = karr::masterIndexForCategoryOp(c, k);
      TEST_ASSERT_TRUE(masterIndex < kCommandMenuCount);
      TEST_ASSERT_EQUAL_STRING(karr::categoryLabel(c), kCommandMenu[masterIndex].category);
    }
  }
  TEST_ASSERT_EQUAL_UINT32(kCommandMenuCount, total);
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_command_menu_count_is_49);
  RUN_TEST(test_every_row_category_is_known_and_counts_sum_to_total);
  RUN_TEST(test_immobilizer_output_row_requires_confirm_and_is_not_sweepable);
  RUN_TEST(test_alarm_output_row_is_not_sweepable);
  RUN_TEST(test_sweepable_exclusions_match_expected_set);
  RUN_TEST(test_only_immobilizer_row_requires_confirm);
  RUN_TEST(test_spot_check_silent_lock);
  RUN_TEST(test_spot_check_clear_violations);
  RUN_TEST(test_spot_check_remote_learn_on_and_off);
  RUN_TEST(test_spot_check_reset_to_default);
  RUN_TEST(test_spot_check_immobilizer_output);
  RUN_TEST(test_category_nav_helpers_cover_every_row);
  RUN_TEST(test_sweep_arm_needs_confirm_matches_mutating_for_every_row);
  RUN_TEST(test_sweep_arm_needs_confirm_true_for_destructive_sweepable_ops);
  RUN_TEST(test_sweep_arm_needs_confirm_false_for_read_state);
  return UNITY_END();
}
