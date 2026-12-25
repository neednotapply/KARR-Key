// Native tests for src/value_picker.* (the ValuePick screen's pure model).

#include <unity.h>

#include <cstring>
#include <vector>

#include "command_menu.h"
#include "value_picker.h"

using karr::QtCommand;
using karr::ValuePickerMode;
using karr::ValuePickerState;
using karr::pickerCoarse;
using karr::pickerFine;
using karr::pickerPayload;
using karr::pickerPositionLabel;
using karr::pickerSelectedByte;
using karr::pickerValueLabel;
using karr::valuePickerForCommand;

void setUp(void) {}
void tearDown(void) {}

static ValuePickerState pickerFor(QtCommand cmd) {
  ValuePickerState state;
  TEST_ASSERT_TRUE(valuePickerForCommand(cmd, state));
  return state;
}

static ValuePickerState settingAt(uint16_t index) {
  ValuePickerState state = pickerFor(QtCommand::ReadSpecificSetting);
  state.cursor = index;
  return state;
}

static ValuePickerState hoursAt(uint16_t hours) {
  ValuePickerState state = pickerFor(QtCommand::SnowMode);
  state.cursor = hours;
  return state;
}

void test_setting_picker_is_discrete_at_selector_zero(void) {
  const ValuePickerState state = pickerFor(QtCommand::ReadSpecificSetting);
  TEST_ASSERT_TRUE(state.mode == ValuePickerMode::Discrete);
  TEST_ASSERT_EQUAL_UINT8(0x00, pickerSelectedByte(state));
  TEST_ASSERT_EQUAL_UINT32(22, karr::kSpecificSettingOptionCount);
}

void test_snow_picker_is_numeric_one_to_255(void) {
  const ValuePickerState state = pickerFor(QtCommand::SnowMode);
  TEST_ASSERT_TRUE(state.mode == ValuePickerMode::Numeric);
  TEST_ASSERT_EQUAL_UINT16(1, state.minValue);
  TEST_ASSERT_EQUAL_UINT16(255, state.maxValue);
  TEST_ASSERT_EQUAL_UINT16(1, state.cursor);
  TEST_ASSERT_EQUAL_UINT16(10, state.coarseStep);
}

void test_other_commands_have_no_picker(void) {
  ValuePickerState state;
  TEST_ASSERT_FALSE(valuePickerForCommand(QtCommand::ReadState, state));
  TEST_ASSERT_FALSE(valuePickerForCommand(QtCommand::LockDoors, state));
  TEST_ASSERT_FALSE(valuePickerForCommand(QtCommand::ReadMode, state));
}

// value_picker.h promises a no-picker command leaves `out` untouched. The
// caller (ui.cpp) reuses the persistent g_valuePicker across calls, so a
// regression that wrote into `out` on the false path would matter.
void test_no_picker_leaves_out_untouched(void) {
  ValuePickerState sentinel;
  sentinel.mode = ValuePickerMode::Numeric;
  sentinel.cursor = 4242;
  sentinel.minValue = 7;
  sentinel.maxValue = 99;
  sentinel.coarseStep = 33;
  ValuePickerState out = sentinel;
  TEST_ASSERT_FALSE(valuePickerForCommand(QtCommand::ReadState, out));
  TEST_ASSERT_TRUE(out.mode == sentinel.mode);
  TEST_ASSERT_EQUAL_UINT16(sentinel.cursor, out.cursor);
  TEST_ASSERT_EQUAL_UINT16(sentinel.minValue, out.minValue);
  TEST_ASSERT_EQUAL_UINT16(sentinel.maxValue, out.maxValue);
  TEST_ASSERT_EQUAL_UINT16(sentinel.coarseStep, out.coarseStep);
}

// The initial byte is exactly what the menu row used to send.
void test_initial_byte_matches_menu_row_default(void) {
  int pickerRows = 0;
  for (size_t i = 0; i < karr::kCommandMenuCount; ++i) {
    ValuePickerState state;
    if (!valuePickerForCommand(karr::kCommandMenu[i].command, state)) continue;
    ++pickerRows;
    TEST_ASSERT_EQUAL_UINT32(1, karr::kCommandMenu[i].payload.size());
    TEST_ASSERT_EQUAL_UINT8(karr::kCommandMenu[i].payload[0], pickerSelectedByte(state));
  }
  TEST_ASSERT_EQUAL_INT(2, pickerRows);
}

void test_fine_step_advances_and_wraps(void) {
  TEST_ASSERT_EQUAL_UINT8(0x01, pickerSelectedByte(pickerFine(settingAt(0))));
  TEST_ASSERT_EQUAL_UINT8(0x15, pickerSelectedByte(settingAt(21)));
  TEST_ASSERT_EQUAL_UINT8(0x00, pickerSelectedByte(pickerFine(settingAt(21))));
  TEST_ASSERT_EQUAL_UINT8(2, pickerSelectedByte(pickerFine(hoursAt(1))));
  TEST_ASSERT_EQUAL_UINT8(1, pickerSelectedByte(pickerFine(hoursAt(255))));
}

void test_coarse_step_numeric(void) {
  TEST_ASSERT_EQUAL_UINT8(11, pickerSelectedByte(pickerCoarse(hoursAt(1))));
  TEST_ASSERT_EQUAL_UINT8(255, pickerSelectedByte(pickerCoarse(hoursAt(245))));
  TEST_ASSERT_EQUAL_UINT8(1, pickerSelectedByte(pickerCoarse(hoursAt(246))));
  TEST_ASSERT_EQUAL_UINT8(5, pickerSelectedByte(pickerCoarse(hoursAt(250))));
  TEST_ASSERT_EQUAL_UINT8(10, pickerSelectedByte(pickerCoarse(hoursAt(255))));
}

void test_coarse_step_discrete_equals_fine(void) {
  for (uint16_t i = 0; i < 22; ++i) {
    TEST_ASSERT_EQUAL_UINT16(pickerFine(settingAt(i)).cursor, pickerCoarse(settingAt(i)).cursor);
  }
}

void test_selected_byte_and_payload(void) {
  TEST_ASSERT_EQUAL_UINT8(0x05, pickerSelectedByte(settingAt(5)));
  const std::vector<uint8_t> setting = pickerPayload(settingAt(17));
  TEST_ASSERT_EQUAL_UINT32(1, setting.size());
  TEST_ASSERT_EQUAL_UINT8(0x11, setting[0]);
  const std::vector<uint8_t> hours = pickerPayload(hoursAt(200));
  TEST_ASSERT_EQUAL_UINT32(1, hours.size());
  TEST_ASSERT_EQUAL_UINT8(200, hours[0]);
}

void test_value_labels(void) {
  TEST_ASSERT_EQUAL_STRING("0x05 Short pulse duration", pickerValueLabel(settingAt(5)).c_str());
  TEST_ASSERT_EQUAL_STRING("0x15 Auto-lock on Bluetooth disconnect",
                           pickerValueLabel(settingAt(21)).c_str());
  TEST_ASSERT_EQUAL_STRING("1 hour", pickerValueLabel(hoursAt(1)).c_str());
  TEST_ASSERT_EQUAL_STRING("6 hours", pickerValueLabel(hoursAt(6)).c_str());
}

void test_position_labels(void) {
  TEST_ASSERT_EQUAL_STRING("3/22", pickerPositionLabel(settingAt(2)).c_str());
  TEST_ASSERT_EQUAL_STRING("1-255", pickerPositionLabel(hoursAt(6)).c_str());
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_setting_picker_is_discrete_at_selector_zero);
  RUN_TEST(test_snow_picker_is_numeric_one_to_255);
  RUN_TEST(test_other_commands_have_no_picker);
  RUN_TEST(test_no_picker_leaves_out_untouched);
  RUN_TEST(test_initial_byte_matches_menu_row_default);
  RUN_TEST(test_fine_step_advances_and_wraps);
  RUN_TEST(test_coarse_step_numeric);
  RUN_TEST(test_coarse_step_discrete_equals_fine);
  RUN_TEST(test_selected_byte_and_payload);
  RUN_TEST(test_value_labels);
  RUN_TEST(test_position_labels);
  return UNITY_END();
}
