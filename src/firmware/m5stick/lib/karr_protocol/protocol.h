#ifndef KARR_PROTOCOL_H
#define KARR_PROTOCOL_H

// Port of QtProtocolCodec.kt / QtPacket.kt / QtCommand.kt -- ORIGINAL (0xAA)
// packet mode only. COUNTER (0xBB) and ENCRYPTED (0x55) modes are explicitly
// out of scope for this device (PLAN.md section 10); only the handful of
// QtCommand codes actually used by this firmware (PLAN.md section 8's v1
// catalog plus the auth-handshake commands) are ported, but with the exact
// numeric codes from QtCommand.kt so a real unit's bytes decode correctly.
//
// Framework-free: no Arduino/NimBLE/M5Unified types, so this header/
// translation unit can be built and unit-tested on a plain host (see
// ../../test/test_protocol.cpp, run via `pio test -e native`).

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace karr {

// Subset of QtCommand.kt's ~70 entries: PLAN.md section 8's v1 command catalog
// (READ_STATE, READ_MODE, READ_FIRMWARE_VERSION,
// READ_VEHICLE_BATTERY_VOLTAGE, READ_VIN, READ_SERIAL, READ_VIOLATIONS,
// READ_VIOLATION_INHIBIT, READ_ALL_SETTINGS,
// LOCK_DOORS, UNLOCK_DOORS) plus the auth-handshake commands (REQUEST_AUTH,
// READ_MODE, PROVIDE_AUTH, AUTH_SUCCESS, AUTH_FAILED). ACK_OK/ACK_ERROR/NONE
// are kept too since they're used by the framing known-answer vectors and are
// handy generic responses. Numeric codes are copied verbatim from QtCommand.kt.
enum class QtCommand : uint8_t {
  AckOk = 0,
  ReadAllSettings = 1,
  ReadSpecificSetting = 2,
  ChangeMode = 5,
  LockDoors = 11,
  UnlockDoors = 12,
  // Unsolicited push (unit -> phone only; never sent by this firmware).
  VehicleEvent = 13,
  RequestAuth = 14,
  ProvideAuth = 15,
  AuthSuccess = 16,
  AuthFailed = 17,
  CanFilename = 18,
  CanReadFlag = 19,
  CanFileVersion = 20,
  ResetToDefault = 23,
  VehicleControl = 24,
  ReadFirmwareVersion = 30,
  ReadViolations = 31,
  ClearViolations = 32,
  ReadState = 33,
  ReadMode = 34,
  ReadVin = 35,
  SilentLock = 37,
  SilentUnlock = 38,
  ReadSerial = 39,
  ReadViolationInhibit = 40,
  CheckCanErrors = 42,
  LearnDoors = 43,
  ReadVehicleBatteryVoltage = 44,
  DebugMessage = 47,
  BumpTest = 48,
  GetTiltSensitivity = 50,
  RemoteLearn = 53,
  // Unsolicited push: the unit reports that a remote was learned.
  RemoteLearnt = 54,
  ClearRemotes = 56,
  ReadRemotes = 57,
  RemoteTestMode = 58,
  // Unsolicited push: the unit reports that a test remote was pressed.
  RemoteTestReceived = 60,
  ReadResetCause = 64,
  ReadIoProtection = 65,
  SnowMode = 71,
  AlarmTrigger = 75,
  None = 254,
  AckError = 255,
};

// Port of QtErrorCode.kt (stage 5 addition, PLAN.md section 11 step 5 /
// Opus review: ACK_ERROR's payload byte should be decoded, not just
// reported as a bare "the unit rejected this"). All 6 entries from the
// Kotlin source are ported -- it's small enough that there's no reason to
// subset it the way QtCommand's ~70 entries were.
enum class QtErrorCode : uint8_t {
  CommandOk = 0,
  InvalidCommand = 1,
  InvalidParameter = 2,
  InvalidMode = 3,
  InvalidSetting = 4,
  InvalidVin = 5,
  ErrorNone = 0xff,
};

// Port of QtErrorCode.fromAckError(): true (with `out` set) only if
// `payload` is exactly 1 byte and that byte is one of the 6 known codes
// above -- mirrors the Kotlin source's `payload.size != 1` guard and
// `byCode[code]` lookup (which can miss for a code this firmware's smaller
// enum doesn't happen to include, though all 6 real values are ported, so
// that can only happen for a code the real unit itself never sends).
bool qtErrorCodeFromAckErrorPayload(const std::vector<uint8_t>& payload, QtErrorCode& out);

// Port of QtErrorCode.displayName -- UI-ready text, never anything secret
// (just a fixed label per code).
std::string qtErrorCodeDisplayName(QtErrorCode code);

// Port of QtCommand.fromCode(): returns false if `code` is not one of the
// entries ported above. Unlike the Kotlin source (which maps all ~70
// codes), a code outside this firmware's ported subset is reported as
// "unknown" here -- harmless for every call site in this codebase, since
// KarrAuthenticationSession::onPacket() only distinguishes the five
// commands above and treats everything else identically (no-op), whether
// or not the Kotlin original recognized the code too.
bool qtCommandFromCode(uint8_t code, QtCommand& out);

// Port of QtPacket.kt (ProtocolMode::ORIGINAL only -- no `mode`/`counter`
// fields, since those only matter for COUNTER/ENCRYPTED packets, which are
// out of scope here).
struct QtPacket {
  uint8_t commandCode = 0;
  std::vector<uint8_t> payload;

  // Port of QtPacket.command: the mapped QtCommand, if `commandCode` is one
  // of the values this firmware ported. Returns false otherwise (mirrors a
  // null `command` property).
  bool command(QtCommand& out) const { return qtCommandFromCode(commandCode, out); }
};

// Port of the sealed PacketParseResult interface, flattened to one struct
// since C++ has no sealed-interface sugar.
struct PacketParseResult {
  bool ok = false;
  QtPacket packet;
  std::string reason;

  static PacketParseResult success(QtPacket p) {
    PacketParseResult result;
    result.ok = true;
    result.packet = std::move(p);
    return result;
  }

  static PacketParseResult failure(std::string why) {
    PacketParseResult result;
    result.ok = false;
    result.reason = std::move(why);
    return result;
  }
};

namespace QtProtocolCodec {

// Port of QtProtocolCodec.generateOriginal():
// [0xAA][lenHi][lenLo][cmd][payload...][checksum]
// length = payload.size() + 1 (covers the cmd byte, not the checksum).
// Returns an empty vector if payload exceeds the protocol's max payload
// size (mirrors the Kotlin `require()` guard; no caller in this firmware
// gets anywhere near that size).
std::vector<uint8_t> generateOriginal(QtCommand command, const std::vector<uint8_t>& payload = {});

// Port of QtProtocolCodec's private parseOriginal().
PacketParseResult parseOriginal(const std::vector<uint8_t>& incoming);

// Port of QtProtocolCodec.parse(), restricted to the ORIGINAL (0xAA)
// marker -- the only mode this firmware supports (PLAN.md SS10). Any other
// marker byte, or an empty packet, is reported as a parse failure, same as
// an unsupported marker would be upstream (PLAN.md section 10).
PacketParseResult parse(const std::vector<uint8_t>& incoming);

}  // namespace QtProtocolCodec

}  // namespace karr

#endif  // KARR_PROTOCOL_H
