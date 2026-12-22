// Native tests for src/response_decode.* (READ_MODE / READ_STATE decode).

#include <unity.h>

#include <string>
#include <vector>

#include "response_decode.h"

using karr::decodeBatteryResponse;
using karr::decodeFirmwareResponse;
using karr::decodeModeResponse;
using karr::decodeStateResponse;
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
  return UNITY_END();
}
