#include "specific_setting_options.h"

namespace karr {

// Selector labels, as in qtSpecificSettingOptions (QtSpecificSetting.kt).
//
// Keep each label short: the on-device ValuePick screen (ui.cpp drawValuePick)
// word-wraps the "0xNN <label>" value at text size 2 on the 135px screen and
// budgets six rows before the button hints; every label below wraps to <= 5.
// A much longer label would be truncated there (the draw loop caps at six
// rows), so prefer concise wording when adding or renaming one.
const SpecificSettingOption kSpecificSettingOptions[] = {
    {0x00, "Auto-lock with ignition"},
    {0x01, "Auto-unlock with ignition"},
    {0x02, "Passive arm locks doors"},
    {0x03, "User arming"},
    {0x04, "Lock / unlock pulse"},
    {0x05, "Short pulse duration"},
    {0x06, "Arm / disarm tones"},
    {0x07, "Parking-light OEM trigger"},
    {0x08, "Setting 8 (unmapped on DR1)"},
    {0x09, "Setting 9 (unmapped on DR1)"},
    {0x0A, "Confirmation chirp duration"},
    {0x0B, "Factory-alarm output duration"},
    {0x0C, "Arm / disarm trigger polarity"},
    {0x0D, "User factory-alarm inhibit"},
    {0x0E, "Alarm output"},
    {0x0F, "Setting 15 (unmapped on DR1)"},
    {0x10, "Unlock in user mode"},
    {0x11, "Shock sensor sensitivity"},
    {0x12, "BCA mode duration"},
    {0x13, "Alarm color"},
    {0x14, "Dealer arming"},
    {0x15, "Auto-lock on Bluetooth disconnect"},
};

const size_t kSpecificSettingOptionCount =
    sizeof(kSpecificSettingOptions) / sizeof(kSpecificSettingOptions[0]);

}  // namespace karr
