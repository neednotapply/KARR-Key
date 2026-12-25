#include "protocol.h"

#include <algorithm>

namespace karr {

namespace {

constexpr uint8_t kOriginalMarker = 0xAA;
constexpr size_t kMaxPayload = 65534;  // Port of QtProtocolCodec.MAX_PAYLOAD.

// Port of QtProtocolCodec.checksum(): the byte that makes
// sum(bytes[startInclusive..endExclusive)) mod 256 == 0.
uint8_t checksum(const std::vector<uint8_t>& bytes, size_t startInclusive, size_t endExclusive) {
  int sum = 0;
  for (size_t i = startInclusive; i < endExclusive; ++i) {
    sum = (sum + bytes[i]) & 0xff;
  }
  return static_cast<uint8_t>((-sum) & 0xff);
}

// Port of QtProtocolCodec.hasValidChecksum().
bool hasValidChecksum(const std::vector<uint8_t>& bytes, size_t startInclusive, size_t endExclusive) {
  int sum = 0;
  for (size_t i = startInclusive; i < endExclusive; ++i) {
    sum = (sum + bytes[i]) & 0xff;
  }
  return sum == 0;
}

}  // namespace

bool qtErrorCodeFromAckErrorPayload(const std::vector<uint8_t>& payload, QtErrorCode& out) {
  if (payload.size() != 1) {
    return false;
  }
  switch (static_cast<QtErrorCode>(payload[0])) {
    case QtErrorCode::CommandOk:
    case QtErrorCode::InvalidCommand:
    case QtErrorCode::InvalidParameter:
    case QtErrorCode::InvalidMode:
    case QtErrorCode::InvalidSetting:
    case QtErrorCode::InvalidVin:
    case QtErrorCode::ErrorNone:
      out = static_cast<QtErrorCode>(payload[0]);
      return true;
    default:
      return false;
  }
}

std::string qtErrorCodeDisplayName(QtErrorCode code) {
  switch (code) {
    case QtErrorCode::CommandOk:
      return "Command OK";
    case QtErrorCode::InvalidCommand:
      return "Invalid command";
    case QtErrorCode::InvalidParameter:
      return "Invalid parameter";
    case QtErrorCode::InvalidMode:
      return "Invalid mode";
    case QtErrorCode::InvalidSetting:
      return "Invalid setting";
    case QtErrorCode::InvalidVin:
      return "Invalid VIN";
    case QtErrorCode::ErrorNone:
      return "No error";
  }
  return "Unknown error";
}

bool qtCommandFromCode(uint8_t code, QtCommand& out) {
  switch (static_cast<QtCommand>(code)) {
    case QtCommand::AckOk:
    case QtCommand::ReadAllSettings:
    case QtCommand::ReadSpecificSetting:
    case QtCommand::ChangeMode:
    case QtCommand::LockDoors:
    case QtCommand::UnlockDoors:
    case QtCommand::VehicleEvent:
    case QtCommand::RequestAuth:
    case QtCommand::ProvideAuth:
    case QtCommand::AuthSuccess:
    case QtCommand::AuthFailed:
    case QtCommand::CanFilename:
    case QtCommand::CanReadFlag:
    case QtCommand::CanFileVersion:
    case QtCommand::ResetToDefault:
    case QtCommand::VehicleControl:
    case QtCommand::ReadFirmwareVersion:
    case QtCommand::ReadViolations:
    case QtCommand::ClearViolations:
    case QtCommand::ReadState:
    case QtCommand::ReadMode:
    case QtCommand::ReadVin:
    case QtCommand::SilentLock:
    case QtCommand::SilentUnlock:
    case QtCommand::ReadSerial:
    case QtCommand::ReadViolationInhibit:
    case QtCommand::CheckCanErrors:
    case QtCommand::LearnDoors:
    case QtCommand::ReadVehicleBatteryVoltage:
    case QtCommand::DebugMessage:
    case QtCommand::BumpTest:
    case QtCommand::GetTiltSensitivity:
    case QtCommand::RemoteLearn:
    case QtCommand::RemoteLearnt:
    case QtCommand::ClearRemotes:
    case QtCommand::ReadRemotes:
    case QtCommand::RemoteTestMode:
    case QtCommand::RemoteTestReceived:
    case QtCommand::ReadResetCause:
    case QtCommand::ReadIoProtection:
    case QtCommand::SnowMode:
    case QtCommand::AlarmTrigger:
    case QtCommand::None:
    case QtCommand::AckError:
      out = static_cast<QtCommand>(code);
      return true;
    default:
      return false;
  }
}

namespace QtProtocolCodec {

std::vector<uint8_t> generateOriginal(QtCommand command, const std::vector<uint8_t>& payload) {
  if (payload.size() > kMaxPayload) {
    // Mirrors the Kotlin `require(payload.size <= MAX_PAYLOAD)`. No caller
    // in this firmware gets anywhere near this size; an empty packet is an
    // adequate "shouldn't happen" guard without pulling exceptions into a
    // native-tested, framework-free module.
    return {};
  }
  const size_t length = payload.size() + 1;
  std::vector<uint8_t> packet(payload.size() + 5);
  packet[0] = kOriginalMarker;
  packet[1] = static_cast<uint8_t>((length >> 8) & 0xff);
  packet[2] = static_cast<uint8_t>(length & 0xff);
  packet[3] = static_cast<uint8_t>(command);
  std::copy(payload.begin(), payload.end(), packet.begin() + 4);
  packet.back() = checksum(packet, 1, packet.size() - 1);
  return packet;
}

PacketParseResult parseOriginal(const std::vector<uint8_t>& incoming) {
  if (incoming.size() < 5) {
    return PacketParseResult::failure("Original packet is too short.");
  }
  const int length = (static_cast<int>(incoming[1]) << 8) | static_cast<int>(incoming[2]);
  if (length < 1) {
    return PacketParseResult::failure("Original packet length is invalid.");
  }
  const size_t total = static_cast<size_t>(length) + 4;
  if (incoming.size() != total) {
    return PacketParseResult::failure("Original packet length does not match its frame.");
  }
  if (!hasValidChecksum(incoming, 1, total)) {
    return PacketParseResult::failure("Original packet checksum mismatch.");
  }
  QtPacket packet;
  packet.commandCode = incoming[3];
  packet.payload.assign(incoming.begin() + 4, incoming.begin() + static_cast<long>(total - 1));
  return PacketParseResult::success(std::move(packet));
}

PacketParseResult parse(const std::vector<uint8_t>& incoming) {
  if (incoming.empty()) {
    return PacketParseResult::failure("Packet is empty.");
  }
  if (incoming[0] == kOriginalMarker) {
    return parseOriginal(incoming);
  }
  // COUNTER (0xBB) / ENCRYPTED (0x55) markers, or anything else, are not
  // supported by this firmware (PLAN.md section 10).
  return PacketParseResult::failure("Unknown or unsupported packet marker.");
}

}  // namespace QtProtocolCodec

}  // namespace karr
