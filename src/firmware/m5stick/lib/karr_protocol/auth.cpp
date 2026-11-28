#include "auth.h"

#include <algorithm>
#include <cctype>

namespace karr {

namespace {

constexpr size_t kLegacyChallengeBytes = 8;
constexpr size_t kLegacyKeyBytes = 16;
constexpr size_t kMinCustomerSerialLength = 10;
constexpr uint32_t kHashMultiplier = 33u;

// Port of `unitSerial.trim().uppercase(Locale.US)`. This codebase only
// ever deals with ASCII unit serials (e.g. "DR 12345678"), so a byte-wise
// std::toupper is equivalent to Kotlin's locale-aware uppercase here.
std::string normalizeSerial(const std::string& serial) {
  const size_t begin = serial.find_first_not_of(" \t\r\n\f\v");
  if (begin == std::string::npos) {
    return "";
  }
  const size_t end = serial.find_last_not_of(" \t\r\n\f\v");
  std::string trimmed = serial.substr(begin, end - begin + 1);
  std::transform(trimmed.begin(), trimmed.end(), trimmed.begin(),
                  [](unsigned char c) { return static_cast<char>(std::toupper(c)); });
  return trimmed;
}

}  // namespace

DeviceKeyPurpose keyPurposeForMode(KarrDeviceMode mode) {
  if (mode == KarrDeviceMode::User || mode == KarrDeviceMode::Valet) {
    return DeviceKeyPurpose::Customer;
  }
  return DeviceKeyPurpose::Dealer;
}

KarrDeviceMode modeFromStatusByte(uint8_t value) {
  return static_cast<KarrDeviceMode>(value & 0x07);
}

LegacyAuthResult legacyAnswerChallenge(const std::string& unitSerial,
                                        const std::vector<uint8_t>& challenge,
                                        KarrDeviceMode mode,
                                        const std::vector<uint8_t>& key) {
  LegacyAuthResult result;

  if (challenge.size() != kLegacyChallengeBytes) {
    result.error = "Legacy authentication requires an 8-byte challenge.";
    return result;
  }

  const std::string normalizedSerial = normalizeSerial(unitSerial);

  if (key.size() != kLegacyKeyBytes) {
    result.error = "The provisioned legacy key must contain exactly 16 bytes.";
    return result;
  }

  const DeviceKeyPurpose purpose = keyPurposeForMode(mode);
  if (purpose == DeviceKeyPurpose::Customer && normalizedSerial.size() < kMinCustomerSerialLength) {
    result.error = "Customer authentication requires a recovered unit serial.";
    return result;
  }

  for (size_t index = 0; index < kLegacyKeyBytes; ++index) {
    uint32_t hash;
    if (purpose != DeviceKeyPurpose::Customer) {
      hash = key[index];
    } else if (index == 3) {
      hash = static_cast<uint8_t>(normalizedSerial[7]);
    } else if (index == 6) {
      hash = static_cast<uint8_t>(normalizedSerial[8]);
    } else if (index == 9) {
      hash = static_cast<uint8_t>(normalizedSerial[9]);
    } else {
      hash = key[index];
    }

    for (const uint8_t challengeByte : challenge) {
      // uint32_t arithmetic wraps on overflow, same as Kotlin's UInt.
      hash = hash * kHashMultiplier + challengeByte;
    }

    result.response[index * 2] = static_cast<uint8_t>(hash & 0xff);
    result.response[index * 2 + 1] = static_cast<uint8_t>((hash >> 8) & 0xff);
  }

  result.ok = true;
  return result;
}

KarrAuthenticationSession::KarrAuthenticationSession(KeyLookup keyLookup)
    : keyLookup_(std::move(keyLookup)) {}

void KarrAuthenticationSession::reset() {
  std::fill(challenge_.begin(), challenge_.end(), uint8_t{0});
  challenge_.clear();
  state_ = State::Idle;
  hasUnitMode_ = false;
  unitMode_ = KarrDeviceMode::Unconfigured;
  hasUnitModel_ = false;
  unitModel_ = 0;
}

AuthAction KarrAuthenticationSession::onPacket(const std::string& unitSerial, const QtPacket& packet) {
  QtCommand command;
  if (!packet.command(command)) {
    return AuthAction{};  // AuthenticationAction.None
  }
  switch (command) {
    case QtCommand::RequestAuth:
      return begin(packet.payload);
    case QtCommand::ReadMode:
      return answer(unitSerial, packet.payload);
    case QtCommand::AuthSuccess:
      return complete();
    case QtCommand::AuthFailed:
      return reject();
    default:
      return AuthAction{};
  }
}

AuthAction KarrAuthenticationSession::begin(const std::vector<uint8_t>& payload) {
  reset();
  if (payload.size() != kLegacyChallengeBytes) {
    AuthAction action;
    action.type = AuthActionType::Failed;
    action.failureReason =
        "This unit requested unsupported " + std::to_string(payload.size()) +
        "-byte authentication. The locally provisioned legacy flow requires an 8-byte challenge.";
    return action;
  }
  challenge_ = payload;
  state_ = State::AwaitingMode;
  AuthAction action;
  action.type = AuthActionType::Send;
  action.command = QtCommand::ReadMode;
  return action;
}

AuthAction KarrAuthenticationSession::answer(const std::string& unitSerial,
                                              const std::vector<uint8_t>& payload) {
  if (state_ != State::AwaitingMode) {
    // Mirrors `val activeChallenge = challenge ?: return AuthenticationAction.None`.
    return AuthAction{};
  }
  if (payload.empty()) {
    reset();
    AuthAction action;
    action.type = AuthActionType::Failed;
    action.failureReason = "The unit returned an empty mode response during authentication.";
    return action;
  }

  const KarrDeviceMode mode = modeFromStatusByte(payload[0]);
  unitMode_ = mode;
  hasUnitMode_ = true;
  if (payload.size() > 1) {
    unitModel_ = payload[1];
    hasUnitModel_ = true;
  } else {
    hasUnitModel_ = false;
  }

  std::vector<uint8_t> key;
  if (!keyLookup_ || !keyLookup_(mode, key)) {
    reset();
    AuthAction action;
    action.type = AuthActionType::Failed;
    action.failureReason = "The local challenge response could not be generated.";
    return action;
  }

  const LegacyAuthResult authResult = legacyAnswerChallenge(unitSerial, challenge_, mode, key);
  if (!authResult.ok) {
    reset();
    AuthAction action;
    action.type = AuthActionType::Failed;
    action.failureReason = authResult.error;
    return action;
  }

  std::fill(challenge_.begin(), challenge_.end(), uint8_t{0});
  challenge_.clear();
  state_ = State::AwaitingResult;

  AuthAction action;
  action.type = AuthActionType::Send;
  action.command = QtCommand::ProvideAuth;
  action.payload.assign(authResult.response.begin(), authResult.response.end());
  return action;
}

AuthAction KarrAuthenticationSession::complete() {
  if (state_ != State::AwaitingResult) {
    return AuthAction{};
  }
  if (!hasUnitMode_) {
    // Unreachable in practice (answer() always sets hasUnitMode_ before
    // reaching AwaitingResult), but ported for fidelity with the Kotlin
    // `unitMode ?: return Failed(...).also { reset() }` defensive branch.
    AuthAction action;
    action.type = AuthActionType::Failed;
    action.failureReason = "The unit operating mode was unavailable after authentication.";
    reset();
    return action;
  }
  AuthAction action;
  action.type = AuthActionType::Authenticated;
  action.unitMode = unitMode_;
  action.hasUnitModel = hasUnitModel_;
  action.unitModel = unitModel_;
  reset();
  return action;
}

AuthAction KarrAuthenticationSession::reject() {
  if (state_ == State::Idle) {
    // Mirrors `if (challenge == null && !awaitingResult) return None`.
    return AuthAction{};
  }
  reset();
  AuthAction action;
  action.type = AuthActionType::Failed;
  action.failureReason = "KARR application authentication was rejected.";
  return action;
}

}  // namespace karr
