#ifndef KARR_SPECIFIC_SETTING_OPTIONS_H
#define KARR_SPECIFIC_SETTING_OPTIONS_H

// The 22 confirmed READ_SPECIFIC_SETTING selectors and their labels, as in
// qtSpecificSettingOptions (QtSpecificSetting.kt). Shared by the response
// decoder (response_decode.*, to label an answer) and the on-device value
// picker (value_picker.*, to choose which selector to ask for), so the two
// can never drift apart.
//
// Framework-free (only <cstddef>/<cstdint>) so it is natively testable.

#include <cstddef>
#include <cstdint>

namespace karr {

struct SpecificSettingOption {
  uint8_t selector;
  const char* label;
};

extern const SpecificSettingOption kSpecificSettingOptions[];
extern const size_t kSpecificSettingOptionCount;

}  // namespace karr

#endif  // KARR_SPECIFIC_SETTING_OPTIONS_H
