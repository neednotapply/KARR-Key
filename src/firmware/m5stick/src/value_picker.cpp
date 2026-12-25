#include "value_picker.h"

#include <cstdio>

namespace karr {

namespace {

// SnowMode.kt MIN_HOURS / MAX_HOURS.
constexpr uint16_t kSnowMinHours = 1;
constexpr uint16_t kSnowMaxHours = 255;
constexpr uint16_t kSnowCoarseStep = 10;

// Advances `state` by `step`, wrapping within the mode's own ring.
ValuePickerState advance(const ValuePickerState& state, uint16_t step) {
  ValuePickerState next = state;
  if (state.mode == ValuePickerMode::Discrete) {
    next.cursor = static_cast<uint16_t>((state.cursor + step) % kSpecificSettingOptionCount);
  } else {
    const unsigned span = state.maxValue - state.minValue + 1u;
    next.cursor = static_cast<uint16_t>(state.minValue +
                                        (state.cursor - state.minValue + step) % span);
  }
  return next;
}

}  // namespace

bool valuePickerForCommand(karr::QtCommand cmd, ValuePickerState& out) {
  if (cmd == karr::QtCommand::ReadSpecificSetting) {
    ValuePickerState state;
    state.mode = ValuePickerMode::Discrete;
    for (size_t i = 0; i < kSpecificSettingOptionCount; ++i) {
      if (kSpecificSettingOptions[i].selector == 0x00) {
        state.cursor = static_cast<uint16_t>(i);
        break;
      }
    }
    out = state;
    return true;
  }
  if (cmd == karr::QtCommand::SnowMode) {
    ValuePickerState state;
    state.mode = ValuePickerMode::Numeric;
    state.cursor = kSnowMinHours;
    state.minValue = kSnowMinHours;
    state.maxValue = kSnowMaxHours;
    state.coarseStep = kSnowCoarseStep;
    out = state;
    return true;
  }
  return false;
}

ValuePickerState pickerFine(const ValuePickerState& state) { return advance(state, 1); }

ValuePickerState pickerCoarse(const ValuePickerState& state) {
  return advance(state, state.mode == ValuePickerMode::Numeric ? state.coarseStep : 1);
}

uint8_t pickerSelectedByte(const ValuePickerState& state) {
  if (state.mode == ValuePickerMode::Discrete) {
    return kSpecificSettingOptions[state.cursor].selector;
  }
  return static_cast<uint8_t>(state.cursor);
}

std::vector<uint8_t> pickerPayload(const ValuePickerState& state) {
  return {pickerSelectedByte(state)};
}

std::string pickerValueLabel(const ValuePickerState& state) {
  if (state.mode == ValuePickerMode::Discrete) {
    char prefix[8];
    snprintf(prefix, sizeof(prefix), "0x%02X ",
             static_cast<unsigned>(pickerSelectedByte(state)));
    return std::string(prefix) + kSpecificSettingOptions[state.cursor].label;
  }
  return std::to_string(static_cast<unsigned>(state.cursor)) +
         (state.cursor == 1 ? " hour" : " hours");
}

std::string pickerPositionLabel(const ValuePickerState& state) {
  if (state.mode == ValuePickerMode::Discrete) {
    return std::to_string(static_cast<unsigned>(state.cursor) + 1) + "/" +
           std::to_string(static_cast<unsigned>(kSpecificSettingOptionCount));
  }
  return std::to_string(static_cast<unsigned>(state.minValue)) + "-" +
         std::to_string(static_cast<unsigned>(state.maxValue));
}

}  // namespace karr
