#ifndef KARR_VALUE_PICKER_H
#define KARR_VALUE_PICKER_H

// Pure model behind ui.cpp's ValuePick screen: the two "value operations"
// whose single payload byte the user chooses on the device rather than
// having it fixed in command_menu.h's row.
//
//   - ReadSpecificSetting: one of the confirmed selectors in
//     specific_setting_options.h (Discrete).
//   - SnowMode: hours, 1..255, as SnowMode.kt's MIN_HOURS/MAX_HOURS
//     (Numeric).
//
// No other command has a picker. Every step returns a new state, so there is
// no hidden mutation; only the label/payload helpers allocate.
//
// Framework-free (std plus the protocol lib) so it is natively
// unit-testable (test/test_value_picker), same pattern as command_menu.*.

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "protocol.h"
#include "specific_setting_options.h"

namespace karr {

enum class ValuePickerMode : uint8_t {
  Discrete,  // cursor is an index into kSpecificSettingOptions.
  Numeric,   // cursor is the value itself, within [minValue, maxValue].
};

struct ValuePickerState {
  ValuePickerMode mode = ValuePickerMode::Discrete;
  uint16_t cursor = 0;
  // Numeric only (unused, left 0, for Discrete). uint16_t so stepping past
  // 255 can't overflow before it is wrapped.
  uint16_t minValue = 0;
  uint16_t maxValue = 0;
  uint16_t coarseStep = 0;
};

// Fills `out` with `cmd`'s picker, positioned on the value the menu row used
// to send as a fixed payload (selector 0x00 / 1 hour), and returns true.
// Returns false, leaving `out` untouched, for every command with no picker.
bool valuePickerForCommand(karr::QtCommand cmd, ValuePickerState& out);

// One step forward. Discrete: the next option, wrapping last -> first.
// Numeric: +1, wrapping maxValue -> minValue.
ValuePickerState pickerFine(const ValuePickerState& state);

// Big step forward. Numeric: +coarseStep, treating [minValue, maxValue] as a
// ring, so overshooting the top carries the remainder round from the bottom
// (with 1..255 and step 10: 250 -> 5). Discrete: same as pickerFine().
ValuePickerState pickerCoarse(const ValuePickerState& state);

// The payload byte the current position stands for.
uint8_t pickerSelectedByte(const ValuePickerState& state);

// The single-byte command payload, {pickerSelectedByte(state)}.
std::vector<uint8_t> pickerPayload(const ValuePickerState& state);

// Display text for the current value, e.g. "0x05 Short pulse duration" or
// "6 hours".
std::string pickerValueLabel(const ValuePickerState& state);

// Discrete: 1-based position, e.g. "3/22". Numeric: the range, e.g. "1-255".
std::string pickerPositionLabel(const ValuePickerState& state);

}  // namespace karr

#endif  // KARR_VALUE_PICKER_H
