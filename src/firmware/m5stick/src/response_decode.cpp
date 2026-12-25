#include "response_decode.h"

#include <algorithm>
#include <cstdio>

#include "auth.h"
#include "specific_setting_options.h"

namespace karr {

namespace {

constexpr size_t kModeResponseBytes = 3;
// Armed when bit 3 OR bit 7 of the mode status byte is set. QTAP's StartPage
// decodes Armed = ((Data[0] & 8) >> 3) | ((Data[0] & 0x80) >> 7); this any-bit
// mask reproduces that, so a unit that reports only the high bit is not
// mis-read as disarmed. Ported from QtResponseDecoder.kt MODE_ARMED_MASK (0x88).
constexpr uint8_t kModeArmedMask = 0x88;

constexpr uint8_t kFrontDriverMask = 0x01;
constexpr uint8_t kFrontPassengerMask = 0x02;
constexpr uint8_t kRearDriverMask = 0x04;
constexpr uint8_t kRearPassengerMask = 0x08;
constexpr uint8_t kHoodMask = 0x10;
constexpr uint8_t kTrunkMask = 0x20;
constexpr uint8_t kIgnitionMask = 0x40;
constexpr uint8_t kTrunkShuntMask = 0x80;

constexpr uint8_t kSecondaryArmedMask = 0x04;
constexpr uint8_t kArmInhibitMask = 0x08;
constexpr uint8_t kDisarmInhibitMask = 0x10;

constexpr size_t kStateBatteryOffset = 2;
constexpr size_t kExtendedStateBytes = 23;
constexpr size_t kLatOffset = 15;
constexpr size_t kLonOffset = 19;
constexpr double kPositionScale = 1e6;
constexpr double kLatOffsetDeg = 90.0;
constexpr double kLonOffsetDeg = 180.0;

const char* modeFriendlyLabel(KarrDeviceMode mode) {
  switch (mode) {
    case KarrDeviceMode::Installer: return "Installer";
    case KarrDeviceMode::Dealer: return "Dealer";
    case KarrDeviceMode::User: return "User";
    case KarrDeviceMode::NoSale: return "No sale";
    case KarrDeviceMode::Bca: return "BCA";
    case KarrDeviceMode::Valet: return "Valet";
    case KarrDeviceMode::Bootload: return "Bootload";
    case KarrDeviceMode::Unconfigured: return "Unconfigured";
  }
  return "Unknown";
}

std::string unitTypeName(uint8_t typeByte) {
  const uint8_t t = typeByte & 0x0F;
  switch (t) {
    case 0: return "QT6 CAN";
    case 1: return "QT6 BLUE";
    case 2: return "QT6 GREEN";
    case 3: return "QT6 RED";
    case 4: return "DR1 CAN";
    case 5: return "VW programmer";
    case 6: return "CIU";
    case 7: return "DR2 ESP";
    case 8: return "QT7 GREEN";
    default: break;
  }
  char buf[24];
  snprintf(buf, sizeof(buf), "Unknown type 0x%X", static_cast<unsigned>(t));
  return buf;
}

std::string openClosed(const char* label, bool open) {
  return std::string(label) + (open ? ": Open" : ": Closed");
}

std::string yesNo(const char* label, bool yes) {
  return std::string(label) + (yes ? ": Yes" : ": No");
}

uint32_t u32le(const std::vector<uint8_t>& p, size_t off) {
  return static_cast<uint32_t>(p[off]) | (static_cast<uint32_t>(p[off + 1]) << 8) |
         (static_cast<uint32_t>(p[off + 2]) << 16) | (static_cast<uint32_t>(p[off + 3]) << 24);
}

// Violation history layout (QtResponseDecoder.decodeViolations): a four-byte
// little-endian unit clock followed by up to twelve five-byte slots, each a
// four-byte event timestamp plus a one-byte trigger source. Source 0xFF marks
// an empty slot.
constexpr size_t kViolationHeaderBytes = 4;
constexpr size_t kViolationSlotBytes = 5;
constexpr size_t kMaxViolationSlots = 12;
constexpr uint8_t kNoViolationSource = 0xFF;
constexpr uint32_t kSecondsPerMinute = 60u;
constexpr uint32_t kSecondsPerHour = 60u * kSecondsPerMinute;
constexpr uint32_t kSecondsPerDay = 24u * kSecondsPerHour;

std::string triggerSourceName(uint8_t source) {
  switch (source) {
    case 0: return "Shock";
    case 1: return "Door";
    case 2: return "Hood";
    case 3: return "Trunk";
    case 4: return "Driver door";
    case 5: return "Front passenger door";
    case 6: return "Rear driver door";
    case 7: return "Rear passenger door";
    case 8: return "Tilt";
    case 9: return "App";
    case 10: return "Panic";
    case 11: return "Server";
    case 12: return "Crash";
    default: break;
  }
  char buf[28];
  snprintf(buf, sizeof(buf), "Unknown trigger 0x%02X", static_cast<unsigned>(source));
  return buf;
}

std::string formatElapsed(uint32_t totalSeconds) {
  const uint32_t days = totalSeconds / kSecondsPerDay;
  const uint32_t hours = (totalSeconds % kSecondsPerDay) / kSecondsPerHour;
  const uint32_t minutes = (totalSeconds % kSecondsPerHour) / kSecondsPerMinute;
  // Cast to unsigned int for the format: uint32_t is `unsigned long` on the
  // ESP32 target (a `%u`/`%lu` mismatch warning there) but `unsigned int`
  // natively. Every formatted value is small here (the bare-seconds branch
  // only runs when totalSeconds < 60), so the cast never truncates.
  char buf[24];
  if (days > 0) {
    snprintf(buf, sizeof(buf), "%ud %uh", static_cast<unsigned>(days), static_cast<unsigned>(hours));
  } else if (hours > 0) {
    snprintf(buf, sizeof(buf), "%uh %um", static_cast<unsigned>(hours),
             static_cast<unsigned>(minutes));
  } else if (minutes > 0) {
    snprintf(buf, sizeof(buf), "%um", static_cast<unsigned>(minutes));
  } else {
    snprintf(buf, sizeof(buf), "%us", static_cast<unsigned>(totalSeconds));
  }
  return buf;
}

// Violation inhibit mask (QtResponseDecoder.decodeViolationInhibit): a
// little-endian 16-bit mask. The door entry depends on the unit model.
constexpr size_t kViolationInhibitBytes = 2;
constexpr uint8_t kUnitTypeMask = 0x0F;
constexpr uint8_t kUnitTypeQt6Can = 0;
constexpr uint8_t kUnitTypeQt6Blue = 1;
constexpr uint8_t kUnitTypeQt6Green = 2;
constexpr uint8_t kUnitTypeQt6Red = 3;
constexpr uint8_t kUnitTypeDr1Can = 4;

struct InhibitFlag {
  unsigned bit;
  const char* label;
};

// Settings layout (QtResponseDecoder.decodeSettings): one byte per setting at a
// fixed offset. Offset 22 is optional and only read for QT6 BLUE.
constexpr size_t kSettingsResponseBytes = 22;
constexpr size_t kBlueParkingLightOffset = 22;

// A value's display text is its index into labels.
template <size_t N>
std::string choice(uint8_t value, const char* const (&labels)[N]) {
  if (value < N) {
    return labels[value];
  }
  return "Unknown value " + std::to_string(static_cast<unsigned>(value));
}

constexpr const char* kOnOff[] = {"Off", "On"};
constexpr const char* kNoYes[] = {"No", "Yes"};
constexpr const char* kUserArming[] = {"Passive after doors", "Active", "Passive after timer"};
constexpr const char* kLockPulse[] = {"3.5 seconds", "Short pulse", "Double unlock"};
constexpr const char* kShortPulse[] = {"600 ms", "400 ms", "800 ms"};
constexpr const char* kChirp[] = {"35 ms", "14 ms", "55 ms"};
constexpr const char* kDealerArming[] = {"Passive after doors", "Passive after timer"};
constexpr const char* kFactoryOutput[] = {"2 seconds", "1 second", "3 seconds", "Not available"};
constexpr const char* kPolarity[] = {"Active low", "Active high"};
constexpr const char* kAlarmOutput[] = {"Siren", "Horn"};
constexpr const char* kAlarmColor[] = {"Green", "Blue", "Red"};
constexpr const char* kShuntTrigger[] = {"Positive", "Negative"};
constexpr const char* kSensitivity[] = {"1.5", "3", "4.5", "6"};
constexpr const char* kInhibitInput[] = {"Automatic", "Active ground"};
constexpr const char* kDomeFade[] = {"Off", "5 seconds", "Learn"};
constexpr const char* kOemTrigger[] = {"1 second", "2 seconds", "3 seconds", "Not available"};

// Appends "label: value" for the byte at offset. The caller has checked that
// the payload reaches offset.
template <size_t N>
void addSetting(std::vector<std::string>& lines, const std::vector<uint8_t>& payload,
                size_t offset, const char* label, const char* const (&labels)[N]) {
  lines.push_back(std::string(label) + ": " + choice(payload[offset], labels));
}

void addCommonSettings(std::vector<std::string>& lines, const std::vector<uint8_t>& p) {
  addSetting(lines, p, 0, "Auto-lock with ignition", kOnOff);
  addSetting(lines, p, 1, "Auto-unlock with ignition", kOnOff);
  addSetting(lines, p, 2, "Passive arm locks doors", kNoYes);
  addSetting(lines, p, 4, "Lock / unlock pulse", kLockPulse);
  addSetting(lines, p, 5, "Short pulse duration", kShortPulse);
  addSetting(lines, p, 10, "Confirmation chirp duration", kChirp);
  lines.push_back("Shock sensor sensitivity: Level " +
                  std::to_string(static_cast<unsigned>(p[17])));
  lines.push_back("Borrowed Car Agreement (BCA) mode duration: " +
                  std::to_string(static_cast<unsigned>(p[18])) + " days");
  addSetting(lines, p, 20, "Dealer arming", kDealerArming);
  addSetting(lines, p, 21, "Auto-lock on Bluetooth disconnect", kOnOff);
}

// Shared by QT6 CAN and DR1 CAN, which word offset 7 differently.
void addCanOrDrSettings(std::vector<std::string>& lines, const std::vector<uint8_t>& p,
                        const char* parkLightLabel) {
  addSetting(lines, p, 3, "User arming", kUserArming);
  addSetting(lines, p, 6, "Arm / disarm tones", kOnOff);
  addSetting(lines, p, 7, parkLightLabel, kOnOff);
  addSetting(lines, p, 11, "Factory-alarm output duration", kFactoryOutput);
  addSetting(lines, p, 12, "Arm / disarm trigger polarity", kPolarity);
  addSetting(lines, p, 13, "User factory-alarm inhibit", kOnOff);
  addSetting(lines, p, 14, "Alarm output", kAlarmOutput);
  addSetting(lines, p, 16, "Unlock in user mode", kOnOff);
  addSetting(lines, p, 19, "Alarm color", kAlarmColor);
}

void addBlueSettings(std::vector<std::string>& lines, const std::vector<uint8_t>& p) {
  addSetting(lines, p, 3, "User arming", kUserArming);
  addSetting(lines, p, 6, "Arm / disarm tones", kOnOff);
  addSetting(lines, p, 7, "Active-low trunk input", kOnOff);
  addSetting(lines, p, 8, "Trunk shunt trigger", kShuntTrigger);
  addSetting(lines, p, 9, "Active-low door inputs", kOnOff);
  addSetting(lines, p, 11, "Arm / disarm sensitivity", kSensitivity);
  addSetting(lines, p, 12, "Arm / disarm trigger polarity", kPolarity);
  addSetting(lines, p, 13, "Inhibit input mode", kInhibitInput);
  addSetting(lines, p, 14, "Alarm output", kAlarmOutput);
  addSetting(lines, p, 15, "Dome-light fade", kDomeFade);
  addSetting(lines, p, 16, "Unlock in user mode", kOnOff);
  addSetting(lines, p, 19, "OEM trigger duration", kOemTrigger);
  if (p.size() > kBlueParkingLightOffset) {
    addSetting(lines, p, kBlueParkingLightOffset, "Parking lights as OEM trigger", kOnOff);
  }
}

void addGreenSettings(std::vector<std::string>& lines, const std::vector<uint8_t>& p) {
  addSetting(lines, p, 9, "Active-low door inputs", kOnOff);
  addSetting(lines, p, 11, "Factory-alarm output duration", kFactoryOutput);
}

void addRedSettings(std::vector<std::string>& lines, const std::vector<uint8_t>& p) {
  addSetting(lines, p, 3, "User arming", kUserArming);
  addSetting(lines, p, 6, "Arm / disarm tones", kOnOff);
  addSetting(lines, p, 7, "Active-low trunk input", kOnOff);
  addSetting(lines, p, 8, "Step unlock", kOnOff);
  addSetting(lines, p, 9, "Active-low door inputs", kOnOff);
  addSetting(lines, p, 14, "Alarm output", kAlarmOutput);
  addSetting(lines, p, 15, "Dome-light fade", kDomeFade);
}

// CAN-controller status (QtResponseDecoder.decodeCanErrors): four boolean bytes.
constexpr size_t kCanErrorFlagBytes = 4;

// Learned remotes (QtResponseDecoder.decodeRemotes): up to eight records of a
// little-endian uint32 serial followed by a flags byte.
constexpr size_t kRemoteRecordBytes = 5;
constexpr size_t kMaxRemoteSlots = 8;
constexpr size_t kRemoteFlagsOffset = 4;
constexpr uint8_t kRemoteActiveBit = 0x01;
constexpr uint8_t kRemoteBatteryLowBit = 0x02;

// Value text for a DR1 CAN unit (QtResponseDecoder.decodeDr1SpecificSetting);
// empty when the selector has no recovered mapping.
std::string decodeDr1SpecificSetting(uint8_t selector, uint8_t value) {
  switch (selector) {
    case 0x00:
    case 0x01:
    case 0x06:
    case 0x07:
    case 0x0D:
    case 0x10:
    case 0x15: return choice(value, kOnOff);
    case 0x02: return choice(value, kNoYes);
    case 0x03: return choice(value, kUserArming);
    case 0x04: return choice(value, kLockPulse);
    case 0x05: return choice(value, kShortPulse);
    case 0x0A: return choice(value, kChirp);
    case 0x0B: return choice(value, kFactoryOutput);
    case 0x0C: return choice(value, kPolarity);
    case 0x0E: return choice(value, kAlarmOutput);
    case 0x11: return "Level " + std::to_string(static_cast<unsigned>(value));
    case 0x12: return std::to_string(static_cast<unsigned>(value)) + " days";
    case 0x13: return choice(value, kAlarmColor);
    case 0x14: return choice(value, kDealerArming);
    default: return "";
  }
}

// Unsolicited-push helpers (QtResponseDecoder.decodeVehicleEvent and friends).
// VEHICLE_EVENT sources the dispatcher expands (the app's INPUT_* constants).
constexpr uint8_t kInputIgnition = 0;
constexpr uint8_t kInputDoors = 1;
constexpr uint8_t kInputDisarm = 2;
constexpr uint8_t kInputArm = 4;
constexpr uint8_t kInputBump = 7;
constexpr uint8_t kInputValet = 8;
constexpr uint8_t kInputBusSleep = 12;
constexpr uint8_t kInputBusActive = 13;
// Source byte, press state, and the little-endian u16 valet press count.
constexpr size_t kValetCountBytes = 4;

std::string hex2(uint8_t value) {
  char buf[4];
  snprintf(buf, sizeof(buf), "%02X", static_cast<unsigned>(value));
  return buf;
}

// The Kotlin helpers take a nullable Int; here a byte the frame did not carry
// is a null pointer (see byteAt()).
const uint8_t* byteAt(const std::vector<uint8_t>& payload, size_t index) {
  return index < payload.size() ? &payload[index] : nullptr;
}

// ignitionState / doorState / valetButton share one shape: two named values,
// "unknown" when absent, raw hex otherwise.
std::string twoState(const uint8_t* value, const char* zero, const char* one) {
  if (value == nullptr) return "unknown";
  if (*value == 0) return zero;
  if (*value == 1) return one;
  return "0x" + hex2(*value);
}

std::string bumpKind(const uint8_t* value) {
  if (value == nullptr) return "unknown";
  switch (*value) {
    case 0: return "Early warning";
    case 1: return "Test trigger";
    case 2: return "Full trigger";
    default: return "0x" + hex2(*value);
  }
}

std::string doorName(const uint8_t* value) {
  if (value == nullptr) return "Door";
  switch (*value) {
    case 0: return "Front left door";
    case 1: return "Front right door";
    case 2: return "Rear left door";
    case 3: return "Rear right door";
    case 4: return "Trunk";
    case 5: return "Hood";
    case 6: return "Door";
    case 14: return "Any door";
    default: return "Door 0x" + hex2(*value);
  }
}

// Names for the sources the dispatcher does not expand (the expanded ones are
// listed too, as in the Kotlin source, though they never reach here).
std::string inputName(uint8_t value) {
  switch (value) {
    case 0: return "Ignition";
    case 1: return "Doors";
    case 2: return "Disarm";
    case 3: return "Disarm 2";
    case 4: return "Arm";
    case 5: return "Disarm inhibit";
    case 6: return "Arm inhibit";
    case 7: return "Bump";
    case 8: return "Valet";
    case 9: return "Trunk shunt";
    case 10: return "Tilt";
    case 11: return "Remote start";
    case 12: return "Bus sleep";
    case 13: return "Bus active";
    case 14: return "GSM test result";
    case 15: return "GPS test result";
    case 16: return "Server test result";
    case 17: return "GPS position update";
    default: return "Unknown event source (0x" + hex2(value) + ")";
  }
}

}  // namespace

std::vector<std::string> decodeModeResponse(const std::vector<uint8_t>& payload) {
  if (payload.size() < kModeResponseBytes) {
    return {"Unable to decode: expected mode, unit type, and version bytes; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const bool armed = (payload[0] & kModeArmedMask) != 0;
  return {
      std::string("Mode: ") + modeFriendlyLabel(modeFromStatusByte(payload[0])),
      armed ? "Security: Armed" : "Security: Disarmed",
      "Unit type: " + unitTypeName(payload[1]),
      "Unit version: " + std::to_string(static_cast<unsigned>(payload[2])),
  };
}

std::vector<std::string> decodeStateResponse(const std::vector<uint8_t>& payload) {
  if (payload.empty()) {
    return {"Unable to decode: expected at least one state byte; received 0 payload bytes."};
  }
  const uint8_t primary = payload[0];
  const bool hasSecondary = payload.size() >= 2;
  const uint8_t secondary = hasSecondary ? payload[1] : 0;

  std::vector<std::string> lines;
  lines.push_back((primary & kIgnitionMask) ? "Ignition: On" : "Ignition: Off");
  if (hasSecondary) {
    lines.push_back((secondary & kSecondaryArmedMask) ? "Security: Armed" : "Security: Disarmed");
  } else {
    lines.push_back("Security: Not returned");
  }
  lines.push_back(openClosed("Front driver / wired doors", primary & kFrontDriverMask));
  lines.push_back(openClosed("Front passenger door", primary & kFrontPassengerMask));
  lines.push_back(openClosed("Rear driver door", primary & kRearDriverMask));
  lines.push_back(openClosed("Rear passenger door", primary & kRearPassengerMask));
  lines.push_back(openClosed("Hood", primary & kHoodMask));
  lines.push_back(openClosed("Trunk", primary & kTrunkMask));
  lines.push_back(openClosed("Trunk shunt input", primary & kTrunkShuntMask));
  if (hasSecondary) {
    lines.push_back(yesNo("Arm inhibit", secondary & kArmInhibitMask));
    lines.push_back(yesNo("Disarm inhibit", secondary & kDisarmInhibitMask));
  }
  if (payload.size() >= kStateBatteryOffset + 2) {
    const unsigned mv = static_cast<unsigned>(payload[kStateBatteryOffset]) |
                        (static_cast<unsigned>(payload[kStateBatteryOffset + 1]) << 8);
    char buf[24];
    snprintf(buf, sizeof(buf), "Battery: %u.%03u V", mv / 1000, mv % 1000);
    lines.push_back(buf);
  }
  if (payload.size() == kExtendedStateBytes) {
    const double lat = u32le(payload, kLatOffset) / kPositionScale - kLatOffsetDeg;
    const double lon = u32le(payload, kLonOffset) / kPositionScale - kLonOffsetDeg;
    if (lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0) {
      char buf[48];
      snprintf(buf, sizeof(buf), "Position: %.6f, %.6f", lat, lon);
      lines.push_back(buf);
    }
  }
  return lines;
}

std::vector<std::string> decodeBatteryResponse(const std::vector<uint8_t>& payload) {
  if (payload.size() < 2) {
    return {"Unable to decode: expected two voltage bytes; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const unsigned mv =
      static_cast<unsigned>(payload[0]) | (static_cast<unsigned>(payload[1]) << 8);
  char volts[24];
  snprintf(volts, sizeof(volts), "Battery: %u.%03u V", mv / 1000, mv % 1000);
  return {volts, "Raw: " + std::to_string(mv) + " mV"};
}

std::vector<std::string> decodeFirmwareResponse(const std::vector<uint8_t>& payload) {
  if (payload.size() < 2) {
    return {"Unable to decode: expected a firmware selector and version byte; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  char selector[20];
  snprintf(selector, sizeof(selector), "Selector: 0x%02X", static_cast<unsigned>(payload[0]));
  return {"Firmware version: " + std::to_string(static_cast<unsigned>(payload[1])), selector};
}

std::vector<std::string> decodeViolationsResponse(const std::vector<uint8_t>& payload) {
  if (payload.size() < kViolationHeaderBytes) {
    return {"Unable to decode: expected a four-byte unit timestamp; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const uint32_t nowStamp = u32le(payload, 0);
  const size_t availableSlots = (payload.size() - kViolationHeaderBytes) / kViolationSlotBytes;
  const size_t slotCount = std::min(availableSlots, kMaxViolationSlots);

  std::vector<std::string> events;
  for (size_t slot = 0; slot < slotCount; ++slot) {
    const size_t offset = kViolationHeaderBytes + slot * kViolationSlotBytes;
    const uint32_t eventStamp = u32le(payload, offset);
    const uint8_t sourceCode = payload[offset + 4];
    if (sourceCode == kNoViolationSource) {
      continue;
    }
    std::string line = "Slot " + std::to_string(slot + 1) + ": " + triggerSourceName(sourceCode);
    if (nowStamp >= eventStamp) {
      line += " - " + formatElapsed(nowStamp - eventStamp) + " ago";
    } else {
      line += " - timestamp is ahead of the unit clock";
    }
    events.push_back(line);
  }

  std::vector<std::string> lines;
  lines.push_back("Stored triggers: " + std::to_string(events.size()));
  if (events.empty()) {
    lines.push_back("No triggers are stored in the returned history.");
  } else {
    lines.insert(lines.end(), events.begin(), events.end());
  }
  if (availableSlots < kMaxViolationSlots) {
    lines.push_back("Partial history: " + std::to_string(availableSlots) + " of " +
                    std::to_string(kMaxViolationSlots) + " slots returned.");
  }
  return lines;
}

std::vector<std::string> decodeViolationInhibitResponse(const std::vector<uint8_t>& payload,
                                                        bool hasUnitModel, uint8_t unitModel) {
  if (payload.size() < kViolationInhibitBytes) {
    return {"Unable to decode: expected a two-byte inhibit mask; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const unsigned mask =
      static_cast<unsigned>(payload[0]) | (static_cast<unsigned>(payload[1]) << 8);
  const bool qt6Can = hasUnitModel && (unitModel & kUnitTypeMask) == kUnitTypeQt6Can;
  const InhibitFlag flags[] = {
      {0, "Shock sensor"},
      qt6Can ? InhibitFlag{4, "Driver door"} : InhibitFlag{1, "Door input"},
      {2, "Hood"},
      {3, "Trunk"},
      {5, "Front passenger door"},
      {6, "Rear driver door"},
      {7, "Rear passenger door"},
      {8, "Tilt sensor"},
  };

  std::string inhibited;
  unsigned knownMask = 0;
  for (const InhibitFlag& flag : flags) {
    knownMask |= 1u << flag.bit;
    if (mask & (1u << flag.bit)) {
      if (!inhibited.empty()) {
        inhibited += ", ";
      }
      inhibited += flag.label;
    }
  }

  std::vector<std::string> lines;
  lines.push_back("Inhibited triggers: " + (inhibited.empty() ? std::string("None") : inhibited));
  const unsigned unmapped = mask & ~knownMask & 0xFFFFu;
  if (unmapped != 0) {
    char buf[40];
    snprintf(buf, sizeof(buf), "Unmapped inhibit flags: 0x%04X", unmapped);
    lines.push_back(buf);
  }
  if (payload.size() > kViolationInhibitBytes) {
    lines.push_back(std::to_string(payload.size() - kViolationInhibitBytes) +
                    " additional payload bytes were not mapped.");
  }
  return lines;
}

std::vector<std::string> decodeSettingsResponse(const std::vector<uint8_t>& payload,
                                                bool hasUnitModel, uint8_t unitModel) {
  if (payload.size() < kSettingsResponseBytes) {
    return {"Unable to decode: expected at least " + std::to_string(kSettingsResponseBytes) +
            " settings bytes; received " + std::to_string(payload.size()) + " payload bytes."};
  }

  std::vector<std::string> lines;
  addCommonSettings(lines, payload);

  const std::string unconfirmed =
      "Some model-specific fields are hidden because this settings layout "
      "has not been confirmed for ";
  if (!hasUnitModel) {
    lines.push_back(unconfirmed + "this unit.");
    return lines;
  }
  switch (unitModel & kUnitTypeMask) {
    case kUnitTypeQt6Can:
      addCanOrDrSettings(lines, payload, "Parking lights as OEM trigger");
      break;
    case kUnitTypeDr1Can:
      addCanOrDrSettings(lines, payload, "Parking-light OEM trigger");
      break;
    case kUnitTypeQt6Blue: addBlueSettings(lines, payload); break;
    case kUnitTypeQt6Green: addGreenSettings(lines, payload); break;
    case kUnitTypeQt6Red: addRedSettings(lines, payload); break;
    default: lines.push_back(unconfirmed + unitTypeName(unitModel) + "."); break;
  }
  return lines;
}

std::vector<std::string> decodeCanReadFlagResponse(const std::vector<uint8_t>& payload) {
  if (payload.empty()) {
    return {"Unable to decode: expected a single flag byte; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const uint8_t flag = payload[0];
  char raw[20];
  snprintf(raw, sizeof(raw), "Raw value: 0x%02X", static_cast<unsigned>(flag));

  std::vector<std::string> lines;
  lines.push_back(std::string("Flag: ") + (flag != 0 ? "Set (non-zero)" : "Clear (zero)"));
  lines.push_back(raw);
  if (payload.size() > 1) {
    lines.push_back(std::to_string(payload.size() - 1) +
                    " additional payload bytes were not mapped.");
  }
  return lines;
}

std::vector<std::string> decodeCanErrorsResponse(const std::vector<uint8_t>& payload) {
  if (payload.size() < kCanErrorFlagBytes) {
    return {"Unable to decode: expected four CAN-controller status bytes; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const char* const faultLabels[kCanErrorFlagBytes] = {"Bus off", "RX passive", "TX passive",
                                                       "Transmit error"};
  std::string faults;
  for (size_t i = 0; i < kCanErrorFlagBytes; ++i) {
    if (payload[i] != 0) {
      if (!faults.empty()) {
        faults += ", ";
      }
      faults += faultLabels[i];
    }
  }

  std::vector<std::string> lines;
  lines.push_back(faults.empty()
                      ? std::string("Bus status: healthy - no CAN-controller faults reported")
                      : "Bus faults: " + faults);
  if (payload.size() > kCanErrorFlagBytes) {
    lines.push_back(std::to_string(payload.size() - kCanErrorFlagBytes) +
                    " additional payload bytes were not mapped.");
  }
  return lines;
}

std::vector<std::string> decodeRemotesResponse(const std::vector<uint8_t>& payload) {
  if (payload.size() < kRemoteRecordBytes) {
    return {"Unable to decode: expected at least one 5-byte remote record; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const size_t availableSlots = payload.size() / kRemoteRecordBytes;
  const size_t slotCount = std::min(availableSlots, kMaxRemoteSlots);

  std::vector<std::string> active;
  for (size_t slot = 0; slot < slotCount; ++slot) {
    const size_t offset = slot * kRemoteRecordBytes;
    const uint8_t flags = payload[offset + kRemoteFlagsOffset];
    if (flags & kRemoteActiveBit) {
      const uint32_t serial = u32le(payload, offset);
      const char* battery = (flags & kRemoteBatteryLowBit) ? "battery low" : "battery OK";
      active.push_back("Remote " + std::to_string(slot + 1) + ": serial " +
                       std::to_string(serial) + ", " + battery);
    }
  }

  std::vector<std::string> lines;
  lines.push_back("Learned remotes: " + std::to_string(active.size()));
  if (active.empty()) {
    lines.push_back("No active remotes are stored in the returned records.");
  } else {
    lines.insert(lines.end(), active.begin(), active.end());
  }
  if (availableSlots < kMaxRemoteSlots) {
    lines.push_back("Partial list: " + std::to_string(availableSlots) + " of " +
                    std::to_string(kMaxRemoteSlots) + " slots returned.");
  }
  return lines;
}

std::vector<std::string> decodeSpecificSettingResponse(const std::vector<uint8_t>& payload,
                                                       bool hasUnitModel, uint8_t unitModel) {
  if (payload.size() < 2) {
    return {"Unable to decode: expected a setting selector and value byte; received " +
            std::to_string(payload.size()) + " payload bytes."};
  }
  const uint8_t selector = payload[0];
  const uint8_t value = payload[1];

  const char* label = "Unknown selector";
  for (size_t i = 0; i < kSpecificSettingOptionCount; ++i) {
    const SpecificSettingOption& option = kSpecificSettingOptions[i];
    if (option.selector == selector) {
      label = option.label;
      break;
    }
  }

  const bool isDr1 = hasUnitModel && (unitModel & kUnitTypeMask) == kUnitTypeDr1Can;
  const std::string decodedValue =
      isDr1 ? decodeDr1SpecificSetting(selector, value) : std::string("");
  const std::string valueStr =
      decodedValue.empty() ? "Raw value " + std::to_string(static_cast<unsigned>(value))
                           : decodedValue;

  char selectorLine[20];
  snprintf(selectorLine, sizeof(selectorLine), "Selector: 0x%02X",
           static_cast<unsigned>(selector));
  return {std::string("Setting: ") + label, "Value: " + valueStr, selectorLine};
}

std::vector<std::string> decodeVehicleEventResponse(const std::vector<uint8_t>& payload) {
  if (payload.empty()) {
    return {"Unable to decode: expected at least one event-source byte; received 0 payload bytes."};
  }
  const uint8_t source = payload[0];
  switch (source) {
    case kInputIgnition:
      return {"Ignition: " + twoState(byteAt(payload, 1), "Off", "On")};
    case kInputDoors:
      // Door state is Data[1]; the door id is Data[2].
      return {doorName(byteAt(payload, 2)) + ": " +
              twoState(byteAt(payload, 1), "Closed", "Open")};
    case kInputBump:
      return {"Bump: " + bumpKind(byteAt(payload, 1))};
    case kInputValet: {
      std::string line = "Valet button: " + twoState(byteAt(payload, 1), "Released", "Pressed");
      if (payload.size() >= kValetCountBytes) {
        const unsigned count =
            static_cast<unsigned>(payload[2]) | (static_cast<unsigned>(payload[3]) << 8);
        line += " (count " + std::to_string(count) + ")";
      }
      return {line};
    }
    case kInputBusActive: return {"Bus active"};
    case kInputBusSleep: return {"Bus sleep"};
    case kInputArm: return {"Arm"};
    case kInputDisarm: return {"Disarm"};
    default: return {inputName(source)};
  }
}

std::vector<std::string> decodeRemoteLearntResponse(const std::vector<uint8_t>& payload) {
  std::string hex;
  for (const uint8_t value : payload) {
    if (!hex.empty()) {
      hex += " ";
    }
    hex += hex2(value);
  }
  if (payload.empty()) {
    hex = "(no payload)";
  }
  // ASCII " - " for the app's em dash (see response_decode.h).
  return {"A remote was learned - raw payload " + hex + " (undecoded)."};
}

std::vector<std::string> decodeRemoteTestReceivedResponse(const std::vector<uint8_t>& payload) {
  (void)payload;  // the app never reads message.Data for this push.
  return {"Test remote detected"};
}

}  // namespace karr
