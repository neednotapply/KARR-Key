// Native tests for src/response_decode.* (READ_MODE / READ_STATE decode).

#include <unity.h>

#include <string>
#include <vector>

#include "response_decode.h"

using karr::decodeBatteryResponse;
using karr::decodeCanErrorsResponse;
using karr::decodeCanReadFlagResponse;
using karr::decodeFirmwareResponse;
using karr::decodeModeResponse;
using karr::decodeRemoteLearntResponse;
using karr::decodeRemoteTestReceivedResponse;
using karr::decodeRemotesResponse;
using karr::decodeSettingsResponse;
using karr::decodeSpecificSettingResponse;
using karr::decodeStateResponse;
using karr::decodeVehicleEventResponse;
using karr::decodeViolationInhibitResponse;
using karr::decodeViolationsResponse;

void setUp(void) {}
void tearDown(void) {}

static void assertLines(const std::vector<std::string>& got,
                        const std::vector<std::string>& want) {
  TEST_ASSERT_EQUAL_UINT32(want.size(), got.size());
  for (size_t i = 0; i < want.size(); ++i) {
    TEST_ASSERT_EQUAL_STRING(want[i].c_str(), got[i].c_str());
  }
}

void test_mode_too_short(void) {
  assertLines(decodeModeResponse({0x00, 0x04}),
              {"Unable to decode: expected mode, unit type, and version bytes; received 2 "
               "payload bytes."});
}

void test_mode_installer_disarmed_dr1(void) {
  assertLines(decodeModeResponse({0x00, 0x04, 0x12}),
              {"Mode: Installer", "Security: Disarmed", "Unit type: DR1 CAN",
               "Unit version: 18"});
}

void test_mode_armed_and_masking(void) {
  // 0x0B: low 3 bits = 3 (No sale), bit 3 set = armed. Type 0x18 masks to 8.
  assertLines(decodeModeResponse({0x0B, 0x18, 0xFF}),
              {"Mode: No sale", "Security: Armed", "Unit type: QT7 GREEN",
               "Unit version: 255"});
}

void test_mode_unknown_type(void) {
  assertLines(decodeModeResponse({0x05, 0x0F, 0x01}),
              {"Mode: Valet", "Security: Disarmed", "Unit type: Unknown type 0xF",
               "Unit version: 1"});
}

void test_state_empty(void) {
  assertLines(decodeStateResponse({}),
              {"Unable to decode: expected at least one state byte; received 0 payload bytes."});
}

void test_state_single_byte(void) {
  // ignition + hood + front driver open.
  assertLines(decodeStateResponse({0x51}),
              {"Ignition: On", "Security: Not returned",
               "Front driver / wired doors: Open", "Front passenger door: Closed",
               "Rear driver door: Closed", "Rear passenger door: Closed", "Hood: Open",
               "Trunk: Closed", "Trunk shunt input: Closed"});
}

void test_state_two_bytes(void) {
  // all closed, ignition off, secondary: armed + disarm inhibit.
  assertLines(decodeStateResponse({0x00, 0x14}),
              {"Ignition: Off", "Security: Armed", "Front driver / wired doors: Closed",
               "Front passenger door: Closed", "Rear driver door: Closed",
               "Rear passenger door: Closed", "Hood: Closed", "Trunk: Closed",
               "Trunk shunt input: Closed", "Arm inhibit: No", "Disarm inhibit: Yes"});
}

void test_state_battery(void) {
  // 12345 mV = 0x3039 -> bytes 39 30.
  const auto lines = decodeStateResponse({0x80, 0x08, 0x39, 0x30});
  TEST_ASSERT_EQUAL_UINT32(12, lines.size());
  TEST_ASSERT_EQUAL_STRING("Trunk shunt input: Open", lines[8].c_str());
  TEST_ASSERT_EQUAL_STRING("Arm inhibit: Yes", lines[9].c_str());
  TEST_ASSERT_EQUAL_STRING("Battery: 12.345 V", lines[11].c_str());
  // Zero padding: 12005 mV = 0x2EE5.
  const auto padded = decodeStateResponse({0x00, 0x00, 0xE5, 0x2E});
  TEST_ASSERT_EQUAL_STRING("Battery: 12.005 V", padded[padded.size() - 1].c_str());
}

void test_state_extended_position(void) {
  std::vector<uint8_t> p(23, 0);
  // lat 40.5 -> raw 130500000 = 0x07C745A0 ; lon -74.25 -> raw 105750000 = 0x064D9DF0.
  p[15] = 0xA0; p[16] = 0x45; p[17] = 0xC7; p[18] = 0x07;
  p[19] = 0xF0; p[20] = 0x9D; p[21] = 0x4D; p[22] = 0x06;
  const auto lines = decodeStateResponse(p);
  TEST_ASSERT_EQUAL_STRING("Position: 40.500000, -74.250000", lines[lines.size() - 1].c_str());
  // Out-of-range latitude is omitted.
  std::vector<uint8_t> bad(23, 0xFF);
  const auto badLines = decodeStateResponse(bad);
  TEST_ASSERT_TRUE(badLines.back().rfind("Position", 0) != 0);
}

void test_battery_decode(void) {
  // 12345 mV = 0x3039 -> little-endian bytes 39 30.
  assertLines(decodeBatteryResponse({0x39, 0x30}),
              {"Battery: 12.345 V", "Raw: 12345 mV"});
  // Zero padding on the fractional part: 12005 mV = 0x2EE5.
  assertLines(decodeBatteryResponse({0xE5, 0x2E}),
              {"Battery: 12.005 V", "Raw: 12005 mV"});
}

void test_battery_too_short(void) {
  assertLines(decodeBatteryResponse({0x39}),
              {"Unable to decode: expected two voltage bytes; received 1 payload bytes."});
}

void test_firmware_decode(void) {
  // Selector 0x10, version 7.
  assertLines(decodeFirmwareResponse({0x10, 0x07}),
              {"Firmware version: 7", "Selector: 0x10"});
}

void test_firmware_too_short(void) {
  assertLines(decodeFirmwareResponse({0x10}),
              {"Unable to decode: expected a firmware selector and version byte; received 1 "
               "payload bytes."});
}

void test_violations_too_short(void) {
  assertLines(decodeViolationsResponse({0x00, 0x00, 0x00}),
              {"Unable to decode: expected a four-byte unit timestamp; received 3 payload "
               "bytes."});
}

void test_violations_empty_history(void) {
  // Header only (unit clock 1000), no slots.
  assertLines(decodeViolationsResponse({0xE8, 0x03, 0x00, 0x00}),
              {"Stored triggers: 0", "No triggers are stored in the returned history.",
               "Partial history: 0 of 12 slots returned."});
}

void test_violations_one_event(void) {
  // Unit clock 1000, one slot: event at 400 (600 s = 10 min ago), source 1 (Door).
  std::vector<uint8_t> p = {0xE8, 0x03, 0x00, 0x00, 0x90, 0x01, 0x00, 0x00, 0x01};
  assertLines(decodeViolationsResponse(p),
              {"Stored triggers: 1", "Slot 1: Door - 10m ago",
               "Partial history: 1 of 12 slots returned."});
}

void test_violations_empty_slot_skipped_and_future(void) {
  // Two slots: first empty (source 0xFF, skipped), second event ahead of the unit clock.
  // Unit clock 100; slot 2 event at 200, source 0 (Shock).
  std::vector<uint8_t> p = {0x64, 0x00, 0x00, 0x00,
                            0x00, 0x00, 0x00, 0x00, 0xFF,
                            0xC8, 0x00, 0x00, 0x00, 0x00};
  assertLines(decodeViolationsResponse(p),
              {"Stored triggers: 1", "Slot 2: Shock - timestamp is ahead of the unit clock",
               "Partial history: 2 of 12 slots returned."});
}

void test_violation_inhibit_too_short(void) {
  assertLines(decodeViolationInhibitResponse({0x01}, false, 0),
              {"Unable to decode: expected a two-byte inhibit mask; received 1 payload bytes."});
}

void test_violation_inhibit_empty_mask(void) {
  assertLines(decodeViolationInhibitResponse({0x00, 0x00}, true, 4),
              {"Inhibited triggers: None"});
}

void test_violation_inhibit_known_mask(void) {
  // 0x0105: bits 0, 2, 8.
  assertLines(decodeViolationInhibitResponse({0x05, 0x01}, true, 4),
              {"Inhibited triggers: Shock sensor, Hood, Tilt sensor"});
  // 0x01EF: every bit mapped for a non-QT6-CAN unit.
  assertLines(decodeViolationInhibitResponse({0xEF, 0x01}, true, 4),
              {"Inhibited triggers: Shock sensor, Door input, Hood, Trunk, "
               "Front passenger door, Rear driver door, Rear passenger door, Tilt sensor"});
}

void test_violation_inhibit_door_bit_by_model(void) {
  // 0x0012: bits 1 and 4. QT6 CAN (type nibble 0) maps bit 4, others bit 1;
  // the other bit of the pair is reported as unmapped.
  assertLines(decodeViolationInhibitResponse({0x12, 0x00}, true, 0x10),
              {"Inhibited triggers: Driver door", "Unmapped inhibit flags: 0x0002"});
  assertLines(decodeViolationInhibitResponse({0x12, 0x00}, true, 4),
              {"Inhibited triggers: Door input", "Unmapped inhibit flags: 0x0010"});
  // Unknown model behaves like a non-QT6-CAN unit.
  assertLines(decodeViolationInhibitResponse({0x12, 0x00}, false, 0),
              {"Inhibited triggers: Door input", "Unmapped inhibit flags: 0x0010"});
}

void test_violation_inhibit_unmapped_and_extra_bytes(void) {
  assertLines(decodeViolationInhibitResponse({0x00, 0xAA, 0x00}, false, 0),
              {"Inhibited triggers: None", "Unmapped inhibit flags: 0xAA00",
               "1 additional payload bytes were not mapped."});
}

// The ten lines every model gets, for an all-zero payload.
#define COMMON_ZERO_LINES                                                              \
  "Auto-lock with ignition: Off", "Auto-unlock with ignition: Off",                    \
      "Passive arm locks doors: No", "Lock / unlock pulse: 3.5 seconds",               \
      "Short pulse duration: 600 ms", "Confirmation chirp duration: 35 ms",            \
      "Shock sensor sensitivity: Level 0",                                             \
      "Borrowed Car Agreement (BCA) mode duration: 0 days",                            \
      "Dealer arming: Passive after doors", "Auto-lock on Bluetooth disconnect: Off"

void test_settings_too_short(void) {
  assertLines(decodeSettingsResponse({}, true, 0),
              {"Unable to decode: expected at least 22 settings bytes; received 0 payload bytes."});
  assertLines(decodeSettingsResponse(std::vector<uint8_t>(21, 0), true, 0),
              {"Unable to decode: expected at least 22 settings bytes; received 21 payload bytes."});
}

void test_settings_qt6_can_and_dr1(void) {
  // Each byte differs where it can, so a wrong offset shows up.
  const std::vector<uint8_t> payload = {1, 0, 1, 2, 2, 1, 1, 0, 0, 0, 2,
                                        3, 1, 1, 1, 0, 0, 7, 30, 2, 1, 1};
  assertLines(decodeSettingsResponse(payload, true, 0x10),
              {"Auto-lock with ignition: On", "Auto-unlock with ignition: Off",
               "Passive arm locks doors: Yes", "Lock / unlock pulse: Double unlock",
               "Short pulse duration: 400 ms", "Confirmation chirp duration: 55 ms",
               "Shock sensor sensitivity: Level 7",
               "Borrowed Car Agreement (BCA) mode duration: 30 days",
               "Dealer arming: Passive after timer", "Auto-lock on Bluetooth disconnect: On",
               "User arming: Passive after timer", "Arm / disarm tones: On",
               "Parking lights as OEM trigger: Off",
               "Factory-alarm output duration: Not available",
               "Arm / disarm trigger polarity: Active high", "User factory-alarm inhibit: On",
               "Alarm output: Horn", "Unlock in user mode: Off", "Alarm color: Red"});
  assertLines(decodeSettingsResponse(std::vector<uint8_t>(22, 0), true, 4),
              {COMMON_ZERO_LINES, "User arming: Passive after doors", "Arm / disarm tones: Off",
               "Parking-light OEM trigger: Off", "Factory-alarm output duration: 2 seconds",
               "Arm / disarm trigger polarity: Active low", "User factory-alarm inhibit: Off",
               "Alarm output: Siren", "Unlock in user mode: Off", "Alarm color: Green"});
}

void test_settings_qt6_blue_optional_byte(void) {
  std::vector<uint8_t> payload(22, 0);
  payload[8] = 1;
  payload[11] = 3;
  payload[13] = 1;
  payload[15] = 2;
  payload[19] = 3;
  std::vector<std::string> expected = {
      COMMON_ZERO_LINES,
      "User arming: Passive after doors",
      "Arm / disarm tones: Off",
      "Active-low trunk input: Off",
      "Trunk shunt trigger: Negative",
      "Active-low door inputs: Off",
      "Arm / disarm sensitivity: 6",
      "Arm / disarm trigger polarity: Active low",
      "Inhibit input mode: Active ground",
      "Alarm output: Siren",
      "Dome-light fade: Learn",
      "Unlock in user mode: Off",
      "OEM trigger duration: Not available"};
  assertLines(decodeSettingsResponse(payload, true, 1), expected);
  // A 23rd byte adds one line; anything after it is ignored.
  payload.push_back(1);
  payload.push_back(0xAA);
  expected.push_back("Parking lights as OEM trigger: On");
  assertLines(decodeSettingsResponse(payload, true, 1), expected);
}

void test_settings_qt6_green_and_red(void) {
  std::vector<uint8_t> payload(22, 0);
  payload[8] = 1;
  payload[9] = 1;
  payload[11] = 1;
  assertLines(decodeSettingsResponse(payload, true, 2),
              {COMMON_ZERO_LINES, "Active-low door inputs: On",
               "Factory-alarm output duration: 1 second"});
  assertLines(decodeSettingsResponse(payload, true, 3),
              {COMMON_ZERO_LINES, "User arming: Passive after doors", "Arm / disarm tones: Off",
               "Active-low trunk input: Off", "Step unlock: On", "Active-low door inputs: On",
               "Alarm output: Siren", "Dome-light fade: Off"});
}

void test_settings_unconfirmed_model(void) {
  const std::vector<uint8_t> payload(22, 0);
  const std::string note =
      "Some model-specific fields are hidden because this settings layout "
      "has not been confirmed for ";
  assertLines(decodeSettingsResponse(payload, false, 0),
              {COMMON_ZERO_LINES, note + "this unit."});
  assertLines(decodeSettingsResponse(payload, true, 7),
              {COMMON_ZERO_LINES, note + "DR2 ESP."});
  assertLines(decodeSettingsResponse(payload, true, 0x1F),
              {COMMON_ZERO_LINES, note + "Unknown type 0xF."});
}

void test_settings_unknown_values(void) {
  std::vector<uint8_t> payload(22, 0xFF);
  assertLines(decodeSettingsResponse(payload, true, 2),
              {"Auto-lock with ignition: Unknown value 255",
               "Auto-unlock with ignition: Unknown value 255",
               "Passive arm locks doors: Unknown value 255",
               "Lock / unlock pulse: Unknown value 255",
               "Short pulse duration: Unknown value 255",
               "Confirmation chirp duration: Unknown value 255",
               "Shock sensor sensitivity: Level 255",
               "Borrowed Car Agreement (BCA) mode duration: 255 days",
               "Dealer arming: Unknown value 255",
               "Auto-lock on Bluetooth disconnect: Unknown value 255",
               "Active-low door inputs: Unknown value 255",
               "Factory-alarm output duration: Unknown value 255"});
}

static bool anyLineContains(const std::vector<std::string>& lines, const std::string& text) {
  for (const std::string& line : lines) {
    if (line.find(text) != std::string::npos) return true;
  }
  return false;
}

static void assertSingleLineContains(const std::vector<std::string>& lines,
                                     const std::string& text) {
  TEST_ASSERT_EQUAL_UINT32(1, lines.size());
  TEST_ASSERT_TRUE(anyLineContains(lines, text));
}

// Fixtures for the next four decoders are ported from QtResponseDecoderTest.kt.
void test_can_read_flag_set_and_clear(void) {
  TEST_ASSERT_TRUE(anyLineContains(decodeCanReadFlagResponse({0x00}), "Clear (zero)"));
  TEST_ASSERT_TRUE(anyLineContains(decodeCanReadFlagResponse({0x01}), "Set (non-zero)"));
}

void test_can_read_flag_empty(void) {
  assertSingleLineContains(decodeCanReadFlagResponse({}), "a single flag byte");
}

void test_can_errors_healthy(void) {
  TEST_ASSERT_TRUE(anyLineContains(decodeCanErrorsResponse({0x00, 0x00, 0x00, 0x00}), "healthy"));
}

void test_can_errors_fault_byte_order(void) {
  const auto lines = decodeCanErrorsResponse({0x01, 0x00, 0x01, 0x01});
  TEST_ASSERT_EQUAL_UINT32(1, lines.size());
  TEST_ASSERT_TRUE(lines[0].rfind("Bus faults:", 0) == 0);
  TEST_ASSERT_TRUE(anyLineContains(lines, "Bus off"));
  TEST_ASSERT_TRUE(anyLineContains(lines, "TX passive"));
  TEST_ASSERT_TRUE(anyLineContains(lines, "Transmit error"));
  TEST_ASSERT_FALSE(anyLineContains(lines, "RX passive"));
}

void test_can_errors_too_short(void) {
  assertSingleLineContains(decodeCanErrorsResponse({0x00, 0x00}),
                           "four CAN-controller status bytes");
}

void test_remotes_serial_and_battery(void) {
  const auto lines = decodeRemotesResponse(
      {0x01, 0x01, 0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x00, 0x03});
  TEST_ASSERT_TRUE(anyLineContains(lines, "Learned remotes: 2"));
  TEST_ASSERT_TRUE(anyLineContains(lines, "serial 257, battery OK"));
  TEST_ASSERT_TRUE(anyLineContains(lines, "serial 2, battery low"));
}

void test_remotes_skip_inactive_slots(void) {
  const auto lines = decodeRemotesResponse(
      {0xAA, 0xBB, 0xCC, 0xDD, 0x00, 0x05, 0x00, 0x00, 0x00, 0x01});
  TEST_ASSERT_TRUE(anyLineContains(lines, "Learned remotes: 1"));
  TEST_ASSERT_TRUE(anyLineContains(lines, "serial 5"));
  for (const std::string& line : lines) {
    TEST_ASSERT_TRUE(line.rfind("Remote 1:", 0) != 0);
  }
}

void test_remotes_too_short(void) {
  assertSingleLineContains(decodeRemotesResponse({0x00}),
                           "at least one 5-byte remote record");
}

void test_specific_setting_dr1(void) {
  assertLines(decodeSpecificSettingResponse({0x04, 0x02}, true, 0x04),
              {"Setting: Lock / unlock pulse", "Value: Double unlock", "Selector: 0x04"});
}

void test_specific_setting_without_model_is_raw(void) {
  assertLines(decodeSpecificSettingResponse({0x04, 0x02}, false, 0),
              {"Setting: Lock / unlock pulse", "Value: Raw value 2", "Selector: 0x04"});
}

void test_specific_setting_too_short(void) {
  assertSingleLineContains(decodeSpecificSettingResponse({0x04}, true, 0x04),
                           "a setting selector and value byte");
}

static bool hasLine(const std::vector<std::string>& lines, const std::string& text) {
  for (const std::string& line : lines) {
    if (line == text) return true;
  }
  return false;
}

void test_mode_armed_bit7_only(void) {
  TEST_ASSERT_TRUE(hasLine(decodeModeResponse({0x80, 0x00, 0x01}), "Security: Armed"));
}

void test_mode_armed_bit3_only(void) {
  TEST_ASSERT_TRUE(hasLine(decodeModeResponse({0x08, 0x00, 0x01}), "Security: Armed"));
}

void test_mode_disarmed_neither_bit(void) {
  TEST_ASSERT_TRUE(hasLine(decodeModeResponse({0x00, 0x00, 0x01}), "Security: Disarmed"));
}

static void assertDr1Setting(uint8_t selector, uint8_t value, const char* settingLine,
                             const char* valueLine) {
  const auto lines = decodeSpecificSettingResponse({selector, value}, true, 0x04);
  TEST_ASSERT_EQUAL_UINT32(3, lines.size());
  TEST_ASSERT_EQUAL_STRING(settingLine, lines[0].c_str());
  TEST_ASSERT_EQUAL_STRING(valueLine, lines[1].c_str());
}

void test_specific_setting_dr1_values_and_labels(void) {
  assertDr1Setting(0x03, 0x01, "Setting: User arming", "Value: Active");
  assertDr1Setting(0x00, 0x01, "Setting: Auto-lock with ignition", "Value: On");
  assertDr1Setting(0x05, 0x01, "Setting: Short pulse duration", "Value: 400 ms");
  assertDr1Setting(0x0A, 0x01, "Setting: Confirmation chirp duration", "Value: 14 ms");
  assertDr1Setting(0x11, 0x07, "Setting: Shock sensor sensitivity", "Value: Level 7");
  assertDr1Setting(0x12, 0x03, "Setting: BCA mode duration", "Value: 3 days");
  assertDr1Setting(0x13, 0x02, "Setting: Alarm color", "Value: Red");
  assertDr1Setting(0x14, 0x01, "Setting: Dealer arming", "Value: Passive after timer");
}

void test_specific_setting_dr1_unmapped_selector(void) {
  assertLines(decodeSpecificSettingResponse({0x08, 0x01}, true, 0x04),
              {"Setting: Setting 8 (unmapped on DR1)", "Value: Raw value 1", "Selector: 0x08"});
}

void test_specific_setting_unknown_selector(void) {
  assertLines(decodeSpecificSettingResponse({0x7F, 0x00}, false, 0),
              {"Setting: Unknown selector", "Value: Raw value 0", "Selector: 0x7F"});
}

void test_remotes_all_inactive(void) {
  const auto lines = decodeRemotesResponse({0x00, 0x00, 0x00, 0x00, 0x00});
  TEST_ASSERT_TRUE(hasLine(lines, "Learned remotes: 0"));
  TEST_ASSERT_TRUE(hasLine(lines, "No active remotes are stored in the returned records."));
}

void test_remotes_capped_at_eight_slots(void) {
  std::vector<uint8_t> p;
  for (uint8_t serial = 1; serial <= 9; ++serial) {
    p.insert(p.end(), {serial, 0x00, 0x00, 0x00, 0x01});
  }
  TEST_ASSERT_EQUAL_UINT32(45, p.size());
  const auto lines = decodeRemotesResponse(p);
  TEST_ASSERT_TRUE(hasLine(lines, "Learned remotes: 8"));
  for (const std::string& line : lines) {
    TEST_ASSERT_TRUE(line.rfind("Partial list:", 0) != 0);
  }
}

void test_remotes_partial_list_text(void) {
  const auto lines = decodeRemotesResponse(
      {0x01, 0x00, 0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x00, 0x01});
  TEST_ASSERT_TRUE(hasLine(lines, "Partial list: 2 of 8 slots returned."));
}

void test_can_read_flag_raw_value_and_trailing_bytes(void) {
  TEST_ASSERT_TRUE(hasLine(decodeCanReadFlagResponse({0x0A}), "Raw value: 0x0A"));
  const auto lines = decodeCanReadFlagResponse({0x0A, 0x00});
  TEST_ASSERT_TRUE(hasLine(lines, "Raw value: 0x0A"));
  TEST_ASSERT_TRUE(hasLine(lines, "1 additional payload bytes were not mapped."));
}

void test_can_errors_trailing_bytes(void) {
  const auto lines = decodeCanErrorsResponse({0x00, 0x00, 0x00, 0x00, 0x00});
  TEST_ASSERT_TRUE(hasLine(lines, "Bus status: healthy - no CAN-controller faults reported"));
  TEST_ASSERT_TRUE(hasLine(lines, "1 additional payload bytes were not mapped."));
}

void test_vehicle_event_empty(void) {
  assertLines(decodeVehicleEventResponse({}),
              {"Unable to decode: expected at least one event-source byte; received 0 payload "
               "bytes."});
}

void test_vehicle_event_ignition(void) {
  assertLines(decodeVehicleEventResponse({0, 0}), {"Ignition: Off"});
  assertLines(decodeVehicleEventResponse({0, 1}), {"Ignition: On"});
  assertLines(decodeVehicleEventResponse({0, 0xAB}), {"Ignition: 0xAB"});
  assertLines(decodeVehicleEventResponse({0}), {"Ignition: unknown"});
}

void test_vehicle_event_doors(void) {
  assertLines(decodeVehicleEventResponse({1, 1, 0}), {"Front left door: Open"});
  assertLines(decodeVehicleEventResponse({1, 0, 1}), {"Front right door: Closed"});
  assertLines(decodeVehicleEventResponse({1, 1, 2}), {"Rear left door: Open"});
  assertLines(decodeVehicleEventResponse({1, 1, 3}), {"Rear right door: Open"});
  assertLines(decodeVehicleEventResponse({1, 1, 4}), {"Trunk: Open"});
  assertLines(decodeVehicleEventResponse({1, 1, 5}), {"Hood: Open"});
  assertLines(decodeVehicleEventResponse({1, 1, 6}), {"Door: Open"});
  assertLines(decodeVehicleEventResponse({1, 1, 14}), {"Any door: Open"});
  assertLines(decodeVehicleEventResponse({1, 2, 0x0F}), {"Door 0x0F: 0x02"});
  assertLines(decodeVehicleEventResponse({1, 1}), {"Door: Open"});
  assertLines(decodeVehicleEventResponse({1}), {"Door: unknown"});
}

void test_vehicle_event_bump(void) {
  assertLines(decodeVehicleEventResponse({7, 0}), {"Bump: Early warning"});
  assertLines(decodeVehicleEventResponse({7, 1}), {"Bump: Test trigger"});
  assertLines(decodeVehicleEventResponse({7, 2}), {"Bump: Full trigger"});
  assertLines(decodeVehicleEventResponse({7, 9}), {"Bump: 0x09"});
  assertLines(decodeVehicleEventResponse({7}), {"Bump: unknown"});
}

void test_vehicle_event_valet(void) {
  // Count is a little-endian u16 at Data[2..3]; absent below four bytes.
  assertLines(decodeVehicleEventResponse({8, 1, 0x02, 0x01}),
              {"Valet button: Pressed (count 258)"});
  assertLines(decodeVehicleEventResponse({8, 0, 0x05}), {"Valet button: Released"});
  assertLines(decodeVehicleEventResponse({8}), {"Valet button: unknown"});
  // Count is appended independently of the press state (the app gates it on
  // size >= 4 alone): a Released frame can carry one, and a Pressed frame can
  // lack one. Pinning both off-diagonal cells guards against a future refactor
  // wrongly nesting the count under the Pressed branch.
  assertLines(decodeVehicleEventResponse({8, 0, 0x02, 0x01}),
              {"Valet button: Released (count 258)"});
  assertLines(decodeVehicleEventResponse({8, 1}), {"Valet button: Pressed"});
}

void test_vehicle_event_detail_free_sources(void) {
  assertLines(decodeVehicleEventResponse({13}), {"Bus active"});
  assertLines(decodeVehicleEventResponse({12}), {"Bus sleep"});
  assertLines(decodeVehicleEventResponse({4}), {"Arm"});
  assertLines(decodeVehicleEventResponse({2, 0xFF}), {"Disarm"});
}

void test_vehicle_event_named_and_unknown_sources(void) {
  assertLines(decodeVehicleEventResponse({3}), {"Disarm 2"});
  assertLines(decodeVehicleEventResponse({5}), {"Disarm inhibit"});
  assertLines(decodeVehicleEventResponse({6}), {"Arm inhibit"});
  assertLines(decodeVehicleEventResponse({9}), {"Trunk shunt"});
  assertLines(decodeVehicleEventResponse({10}), {"Tilt"});
  assertLines(decodeVehicleEventResponse({11}), {"Remote start"});
  assertLines(decodeVehicleEventResponse({14}), {"GSM test result"});
  assertLines(decodeVehicleEventResponse({15}), {"GPS test result"});
  assertLines(decodeVehicleEventResponse({16}), {"Server test result"});
  assertLines(decodeVehicleEventResponse({17}), {"GPS position update"});
  assertLines(decodeVehicleEventResponse({0xC8}), {"Unknown event source (0xC8)"});
}

void test_remote_learnt_hex_dump(void) {
  // Synthetic bytes: surfaced raw, never read as a serial.
  assertLines(decodeRemoteLearntResponse({0x00, 0x0A, 0xFF}),
              {"A remote was learned - raw payload 00 0A FF (undecoded)."});
}

void test_remote_learnt_no_payload(void) {
  assertLines(decodeRemoteLearntResponse({}),
              {"A remote was learned - raw payload (no payload) (undecoded)."});
}

void test_remote_test_received_ignores_payload(void) {
  assertLines(decodeRemoteTestReceivedResponse({}), {"Test remote detected"});
  assertLines(decodeRemoteTestReceivedResponse({0x01, 0x02}), {"Test remote detected"});
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_mode_too_short);
  RUN_TEST(test_mode_installer_disarmed_dr1);
  RUN_TEST(test_mode_armed_and_masking);
  RUN_TEST(test_mode_unknown_type);
  RUN_TEST(test_state_empty);
  RUN_TEST(test_state_single_byte);
  RUN_TEST(test_state_two_bytes);
  RUN_TEST(test_state_battery);
  RUN_TEST(test_state_extended_position);
  RUN_TEST(test_battery_decode);
  RUN_TEST(test_battery_too_short);
  RUN_TEST(test_firmware_decode);
  RUN_TEST(test_firmware_too_short);
  RUN_TEST(test_violations_too_short);
  RUN_TEST(test_violations_empty_history);
  RUN_TEST(test_violations_one_event);
  RUN_TEST(test_violations_empty_slot_skipped_and_future);
  RUN_TEST(test_violation_inhibit_too_short);
  RUN_TEST(test_violation_inhibit_empty_mask);
  RUN_TEST(test_violation_inhibit_known_mask);
  RUN_TEST(test_violation_inhibit_door_bit_by_model);
  RUN_TEST(test_violation_inhibit_unmapped_and_extra_bytes);
  RUN_TEST(test_settings_too_short);
  RUN_TEST(test_settings_qt6_can_and_dr1);
  RUN_TEST(test_settings_qt6_blue_optional_byte);
  RUN_TEST(test_settings_qt6_green_and_red);
  RUN_TEST(test_settings_unconfirmed_model);
  RUN_TEST(test_settings_unknown_values);
  RUN_TEST(test_can_read_flag_set_and_clear);
  RUN_TEST(test_can_read_flag_empty);
  RUN_TEST(test_can_errors_healthy);
  RUN_TEST(test_can_errors_fault_byte_order);
  RUN_TEST(test_can_errors_too_short);
  RUN_TEST(test_remotes_serial_and_battery);
  RUN_TEST(test_remotes_skip_inactive_slots);
  RUN_TEST(test_remotes_too_short);
  RUN_TEST(test_specific_setting_dr1);
  RUN_TEST(test_specific_setting_without_model_is_raw);
  RUN_TEST(test_specific_setting_too_short);
  RUN_TEST(test_mode_armed_bit7_only);
  RUN_TEST(test_mode_armed_bit3_only);
  RUN_TEST(test_mode_disarmed_neither_bit);
  RUN_TEST(test_specific_setting_dr1_values_and_labels);
  RUN_TEST(test_specific_setting_dr1_unmapped_selector);
  RUN_TEST(test_specific_setting_unknown_selector);
  RUN_TEST(test_remotes_all_inactive);
  RUN_TEST(test_remotes_capped_at_eight_slots);
  RUN_TEST(test_remotes_partial_list_text);
  RUN_TEST(test_can_read_flag_raw_value_and_trailing_bytes);
  RUN_TEST(test_can_errors_trailing_bytes);
  RUN_TEST(test_vehicle_event_empty);
  RUN_TEST(test_vehicle_event_ignition);
  RUN_TEST(test_vehicle_event_doors);
  RUN_TEST(test_vehicle_event_bump);
  RUN_TEST(test_vehicle_event_valet);
  RUN_TEST(test_vehicle_event_detail_free_sources);
  RUN_TEST(test_vehicle_event_named_and_unknown_sources);
  RUN_TEST(test_remote_learnt_hex_dump);
  RUN_TEST(test_remote_learnt_no_payload);
  RUN_TEST(test_remote_test_received_ignores_payload);
  return UNITY_END();
}
