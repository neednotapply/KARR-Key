// PlatformIO Unity test for the stage-2 protocol/auth port (PLAN.md
// section 11, step 2). Runs on [env:native] -- no hardware needed.
//
// Vectors are carried over verbatim from the Kotlin test suite, per
// PLAN.md section 5/section 11:
//   - QtProtocolCodecTest.kt (ORIGINAL/0xAA framing; COUNTER/ENCRYPTED
//     vectors are skipped -- out of scope per PLAN.md section 10)
//   - DeviceAuthenticationTest.kt (dealerChallengeMatchesIndependentLegacyVector,
//     customerChallengeUsesRecoveredSerialPositions)

#include <unity.h>

#include <string>
#include <vector>

#include "auth.h"
#include "protocol.h"

using karr::AuthAction;
using karr::AuthActionType;
using karr::DeviceKeyPurpose;
using karr::KarrAuthenticationSession;
using karr::KarrDeviceMode;
using karr::LegacyAuthResult;
using karr::PacketParseResult;
using karr::QtCommand;
using karr::QtPacket;
using karr::legacyAnswerChallenge;

void setUp(void) {}
void tearDown(void) {}

// ---------------------------------------------------------------------------
// Packet framing (QtProtocolCodecTest.kt)
// ---------------------------------------------------------------------------

// Port of parsesCapturedVehicleAuthenticationChallenges().
void test_parses_captured_vehicle_authentication_challenges(void) {
  const std::vector<std::vector<uint8_t>> captures = {
      {0xAA, 0x00, 0x09, 0x0E, 0xD9, 0x5A, 0xBC, 0x77, 0xA9, 0x87, 0x3A, 0x8F, 0x8A},
      {0xAA, 0x00, 0x09, 0x0E, 0xD5, 0x63, 0x08, 0xB0, 0xDA, 0xFE, 0x42, 0x52, 0x8D},
  };

  for (const auto& capture : captures) {
    const PacketParseResult parsed = karr::QtProtocolCodec::parse(capture);
    TEST_ASSERT_TRUE(parsed.ok);
    QtCommand command;
    TEST_ASSERT_TRUE(parsed.packet.command(command));
    TEST_ASSERT_EQUAL(static_cast<int>(QtCommand::RequestAuth), static_cast<int>(command));
    TEST_ASSERT_EQUAL_UINT32(8u, parsed.packet.payload.size());
  }
}

// Port of originalAckMatchesRecoveredWireFormat().
void test_original_ack_matches_recovered_wire_format(void) {
  const std::vector<uint8_t> expected = {0xAA, 0x00, 0x01, 0x00, 0xFF};
  const std::vector<uint8_t> actual = karr::QtProtocolCodec::generateOriginal(QtCommand::AckOk);
  TEST_ASSERT_EQUAL_UINT32(expected.size(), actual.size());
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expected.data(), actual.data(), expected.size());
}

// Port of originalPayloadMatchesRecoveredChecksumRule().
void test_original_payload_matches_recovered_checksum_rule(void) {
  const std::vector<uint8_t> payload = {0x01, 0x02};
  const std::vector<uint8_t> packet = karr::QtProtocolCodec::generateOriginal(QtCommand::LockDoors, payload);

  const std::vector<uint8_t> expected = {0xAA, 0x00, 0x03, 0x0B, 0x01, 0x02, 0xEF};
  TEST_ASSERT_EQUAL_UINT32(expected.size(), packet.size());
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expected.data(), packet.data(), expected.size());

  const PacketParseResult parsed = karr::QtProtocolCodec::parse(packet);
  TEST_ASSERT_TRUE(parsed.ok);
  QtCommand command;
  TEST_ASSERT_TRUE(parsed.packet.command(command));
  TEST_ASSERT_EQUAL(static_cast<int>(QtCommand::LockDoors), static_cast<int>(command));
  TEST_ASSERT_EQUAL_UINT32(payload.size(), parsed.packet.payload.size());
  TEST_ASSERT_EQUAL_UINT8_ARRAY(payload.data(), parsed.packet.payload.data(), payload.size());
}

// Port of rejectsBadChecksum().
void test_rejects_bad_checksum(void) {
  std::vector<uint8_t> packet = karr::QtProtocolCodec::generateOriginal(QtCommand::ReadMode);
  packet.back() = 0;

  const PacketParseResult result = karr::QtProtocolCodec::parse(packet);
  TEST_ASSERT_FALSE(result.ok);
}

// ORIGINAL-mode analogue of rejectsTruncatedFrame() (that Kotlin test uses
// generateCounter(), which is out of scope here -- see PLAN.md section 10).
void test_rejects_truncated_frame(void) {
  const std::vector<uint8_t> packet = karr::QtProtocolCodec::generateOriginal(QtCommand::ReadSerial);
  const std::vector<uint8_t> truncated(packet.begin(), packet.begin() + 4);

  const PacketParseResult result = karr::QtProtocolCodec::parse(truncated);
  TEST_ASSERT_FALSE(result.ok);
}

// ---------------------------------------------------------------------------
// QtErrorCode (stage 5 addition -- Opus review of sendCommand()'s response
// matching, see ble_client.cpp)
// ---------------------------------------------------------------------------

void test_qt_error_code_decodes_known_single_byte_payloads(void) {
  karr::QtErrorCode code;
  TEST_ASSERT_TRUE(karr::qtErrorCodeFromAckErrorPayload({0x02}, code));
  TEST_ASSERT_EQUAL(static_cast<int>(karr::QtErrorCode::InvalidParameter), static_cast<int>(code));
  TEST_ASSERT_EQUAL_STRING("Invalid parameter", karr::qtErrorCodeDisplayName(code).c_str());
}

void test_qt_error_code_rejects_wrong_length_payload(void) {
  karr::QtErrorCode code;
  TEST_ASSERT_FALSE(karr::qtErrorCodeFromAckErrorPayload({}, code));
  TEST_ASSERT_FALSE(karr::qtErrorCodeFromAckErrorPayload({0x01, 0x02}, code));
}

void test_qt_error_code_0xff_is_no_error(void) {
  karr::QtErrorCode code;
  TEST_ASSERT_TRUE(karr::qtErrorCodeFromAckErrorPayload({0xFF}, code));
  TEST_ASSERT_EQUAL(static_cast<int>(karr::QtErrorCode::ErrorNone), static_cast<int>(code));
}

// ---------------------------------------------------------------------------
// LegacyDeviceAuthenticator known-answer vectors (DeviceAuthenticationTest.kt)
// ---------------------------------------------------------------------------

// Port of dealerChallengeMatchesIndependentLegacyVector().
void test_dealer_challenge_matches_independent_legacy_vector(void) {
  std::vector<uint8_t> key(16);
  for (size_t i = 0; i < key.size(); ++i) key[i] = static_cast<uint8_t>(i);

  const std::vector<uint8_t> challenge = {0, 1, 2, 3, 4, 5, 6, 7};
  const LegacyAuthResult result =
      legacyAnswerChallenge("DR 12345678", challenge, KarrDeviceMode::Dealer, key);

  TEST_ASSERT_TRUE(result.ok);
  const uint8_t expected[32] = {0x1C, 0x1F, 0x1D, 0x90, 0x1E, 0x01, 0x1F, 0x72, 0x20, 0xE3, 0x21,
                                 0x54, 0x22, 0xC5, 0x23, 0x36, 0x24, 0xA7, 0x25, 0x18, 0x26, 0x89,
                                 0x27, 0xFA, 0x28, 0x6B, 0x29, 0xDC, 0x2A, 0x4D, 0x2B, 0xBE};
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expected, result.response.data(), 32);
}

// Port of customerChallengeUsesRecoveredSerialPositions().
void test_customer_challenge_uses_recovered_serial_positions(void) {
  std::vector<uint8_t> key(16);
  for (size_t i = 0; i < key.size(); ++i) key[i] = static_cast<uint8_t>(i + 16);

  const std::vector<uint8_t> challenge = {0, 1, 2, 3, 4, 5, 6, 7};
  // Lowercase input exercises trim()+uppercase() normalization same as the
  // Kotlin test ("dr 12345678").
  const LegacyAuthResult result =
      legacyAnswerChallenge("dr 12345678", challenge, KarrDeviceMode::User, key);

  TEST_ASSERT_TRUE(result.ok);
  const uint8_t expected[32] = {0x2C, 0x2F, 0x2D, 0xA0, 0x2E, 0x11, 0x51, 0x84, 0x30, 0xF3, 0x31,
                                 0x64, 0x52, 0xF5, 0x33, 0x46, 0x34, 0xB7, 0x53, 0x66, 0x36, 0x99,
                                 0x37, 0x0A, 0x38, 0x7B, 0x39, 0xEC, 0x3A, 0x5D, 0x3B, 0xCE};
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expected, result.response.data(), 32);
}

// Port of rejectsWrongChallengeOrKeySize() (the 7-byte-challenge half).
void test_rejects_wrong_challenge_size(void) {
  std::vector<uint8_t> key(16, 0);
  const std::vector<uint8_t> shortChallenge(7, 0);
  const LegacyAuthResult result =
      legacyAnswerChallenge("DR 12345678", shortChallenge, KarrDeviceMode::Dealer, key);
  TEST_ASSERT_FALSE(result.ok);
}

// ---------------------------------------------------------------------------
// KarrAuthenticationSession state machine
// ---------------------------------------------------------------------------

namespace {

// Key lookup used by the happy-path test: hands back the same dealer key
// used in the known-answer vector above for DEALER-purpose lookups, and
// fails for CUSTOMER-purpose lookups (not needed by these tests).
bool dealerOnlyKeyLookup(KarrDeviceMode mode, std::vector<uint8_t>& outKey) {
  if (karr::keyPurposeForMode(mode) != DeviceKeyPurpose::Dealer) {
    return false;
  }
  outKey.assign(16, 0);
  for (size_t i = 0; i < outKey.size(); ++i) outKey[i] = static_cast<uint8_t>(i);
  return true;
}

}  // namespace

// Happy path: REQUEST_AUTH -> READ_MODE -> PROVIDE_AUTH -> AUTH_SUCCESS.
void test_session_happy_path_reaches_authenticated(void) {
  KarrAuthenticationSession session(dealerOnlyKeyLookup);
  const std::string serial = "DR 12345678";

  QtPacket requestAuth;
  requestAuth.commandCode = static_cast<uint8_t>(QtCommand::RequestAuth);
  requestAuth.payload = {0, 1, 2, 3, 4, 5, 6, 7};
  AuthAction action = session.onPacket(serial, requestAuth);
  TEST_ASSERT_EQUAL(static_cast<int>(AuthActionType::Send), static_cast<int>(action.type));
  TEST_ASSERT_EQUAL(static_cast<int>(QtCommand::ReadMode), static_cast<int>(action.command));

  QtPacket readMode;
  readMode.commandCode = static_cast<uint8_t>(QtCommand::ReadMode);
  readMode.payload = {static_cast<uint8_t>(KarrDeviceMode::Dealer)};
  action = session.onPacket(serial, readMode);
  TEST_ASSERT_EQUAL(static_cast<int>(AuthActionType::Send), static_cast<int>(action.type));
  TEST_ASSERT_EQUAL(static_cast<int>(QtCommand::ProvideAuth), static_cast<int>(action.command));

  // Response must match the same dealer known-answer vector as above, since
  // the session is driving the exact same authenticator with the exact
  // same inputs (key 0..15, serial "DR 12345678", challenge 0..7).
  const uint8_t expected[32] = {0x1C, 0x1F, 0x1D, 0x90, 0x1E, 0x01, 0x1F, 0x72, 0x20, 0xE3, 0x21,
                                 0x54, 0x22, 0xC5, 0x23, 0x36, 0x24, 0xA7, 0x25, 0x18, 0x26, 0x89,
                                 0x27, 0xFA, 0x28, 0x6B, 0x29, 0xDC, 0x2A, 0x4D, 0x2B, 0xBE};
  TEST_ASSERT_EQUAL_UINT32(32u, action.payload.size());
  TEST_ASSERT_EQUAL_UINT8_ARRAY(expected, action.payload.data(), 32);

  QtPacket authSuccess;
  authSuccess.commandCode = static_cast<uint8_t>(QtCommand::AuthSuccess);
  action = session.onPacket(serial, authSuccess);
  TEST_ASSERT_EQUAL(static_cast<int>(AuthActionType::Authenticated), static_cast<int>(action.type));
  TEST_ASSERT_EQUAL(static_cast<int>(KarrDeviceMode::Dealer), static_cast<int>(action.unitMode));
  TEST_ASSERT_FALSE(action.hasUnitModel);

  // A spurious AUTH_SUCCESS after the session is back at IDLE must be a
  // no-op (the `awaitingResult` guard in the Kotlin source).
  action = session.onPacket(serial, authSuccess);
  TEST_ASSERT_EQUAL(static_cast<int>(AuthActionType::None), static_cast<int>(action.type));
}

// Failure path 1: wrong challenge size on REQUEST_AUTH.
void test_session_rejects_wrong_challenge_size(void) {
  KarrAuthenticationSession session(dealerOnlyKeyLookup);

  QtPacket requestAuth;
  requestAuth.commandCode = static_cast<uint8_t>(QtCommand::RequestAuth);
  requestAuth.payload = {0, 1, 2, 3, 4, 5, 6};  // 7 bytes, not 8.
  const AuthAction action = session.onPacket("DR 12345678", requestAuth);

  TEST_ASSERT_EQUAL(static_cast<int>(AuthActionType::Failed), static_cast<int>(action.type));
  TEST_ASSERT_TRUE(action.failureReason.find("8-byte") != std::string::npos);
}

// Failure path 2: unit rejects authentication (AUTH_FAILED) mid-handshake,
// and the session drops back to idle (no stale state left over).
void test_session_handles_auth_failed_and_resets(void) {
  KarrAuthenticationSession session(dealerOnlyKeyLookup);
  const std::string serial = "DR 12345678";

  QtPacket requestAuth;
  requestAuth.commandCode = static_cast<uint8_t>(QtCommand::RequestAuth);
  requestAuth.payload = {0, 1, 2, 3, 4, 5, 6, 7};
  session.onPacket(serial, requestAuth);

  QtPacket authFailed;
  authFailed.commandCode = static_cast<uint8_t>(QtCommand::AuthFailed);
  AuthAction action = session.onPacket(serial, authFailed);
  TEST_ASSERT_EQUAL(static_cast<int>(AuthActionType::Failed), static_cast<int>(action.type));

  // Session is back at IDLE: a fresh REQUEST_AUTH works normally again.
  action = session.onPacket(serial, requestAuth);
  TEST_ASSERT_EQUAL(static_cast<int>(AuthActionType::Send), static_cast<int>(action.type));
  TEST_ASSERT_EQUAL(static_cast<int>(QtCommand::ReadMode), static_cast<int>(action.command));
}

// Roundtrip + recognition for the three commands added for the trunk/alarm/
// mode-switch menu rows (codes from QtCommand.kt).
static void expectCommandRoundTrips(QtCommand command, uint8_t code, const std::vector<uint8_t>& payload) {
  QtCommand mapped = QtCommand::None;
  TEST_ASSERT_TRUE(karr::qtCommandFromCode(code, mapped));
  TEST_ASSERT_EQUAL(static_cast<int>(command), static_cast<int>(mapped));

  const std::vector<uint8_t> frame = karr::QtProtocolCodec::generateOriginal(command, payload);
  const PacketParseResult parsed = karr::QtProtocolCodec::parse(frame);
  TEST_ASSERT_TRUE(parsed.ok);
  TEST_ASSERT_EQUAL_UINT8(code, parsed.packet.commandCode);
  QtCommand parsedCommand = QtCommand::None;
  TEST_ASSERT_TRUE(parsed.packet.command(parsedCommand));
  TEST_ASSERT_EQUAL(static_cast<int>(command), static_cast<int>(parsedCommand));
  TEST_ASSERT_TRUE(parsed.packet.payload == payload);
}

void test_change_mode_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::ChangeMode, 5, {0x02});
}

void test_vehicle_control_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::VehicleControl, 24, {0x0A});
}

void test_alarm_trigger_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::AlarmTrigger, 75, {});
}

// Part 1 additions (PLAN.md menu-catalog expansion): spot-check a handful of
// the 20 newly-ported QtCommand.kt codes recognize correctly and round-trip.
void test_clear_violations_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::ClearViolations, 32, {});
}

void test_silent_lock_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::SilentLock, 37, {0x00});
}

void test_learn_doors_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::LearnDoors, 43, {0x00});
}

void test_remote_test_mode_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::RemoteTestMode, 58, {0x01});
}

void test_snow_mode_code_recognized_and_roundtrips(void) {
  expectCommandRoundTrips(QtCommand::SnowMode, 71, {0x01});
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_parses_captured_vehicle_authentication_challenges);
  RUN_TEST(test_original_ack_matches_recovered_wire_format);
  RUN_TEST(test_original_payload_matches_recovered_checksum_rule);
  RUN_TEST(test_rejects_bad_checksum);
  RUN_TEST(test_rejects_truncated_frame);
  RUN_TEST(test_qt_error_code_decodes_known_single_byte_payloads);
  RUN_TEST(test_qt_error_code_rejects_wrong_length_payload);
  RUN_TEST(test_qt_error_code_0xff_is_no_error);
  RUN_TEST(test_dealer_challenge_matches_independent_legacy_vector);
  RUN_TEST(test_customer_challenge_uses_recovered_serial_positions);
  RUN_TEST(test_rejects_wrong_challenge_size);
  RUN_TEST(test_session_happy_path_reaches_authenticated);
  RUN_TEST(test_session_rejects_wrong_challenge_size);
  RUN_TEST(test_session_handles_auth_failed_and_resets);
  RUN_TEST(test_change_mode_code_recognized_and_roundtrips);
  RUN_TEST(test_vehicle_control_code_recognized_and_roundtrips);
  RUN_TEST(test_alarm_trigger_code_recognized_and_roundtrips);
  RUN_TEST(test_clear_violations_code_recognized_and_roundtrips);
  RUN_TEST(test_silent_lock_code_recognized_and_roundtrips);
  RUN_TEST(test_learn_doors_code_recognized_and_roundtrips);
  RUN_TEST(test_remote_test_mode_code_recognized_and_roundtrips);
  RUN_TEST(test_snow_mode_code_recognized_and_roundtrips);
  return UNITY_END();
}
