#ifndef KARR_AUTH_H
#define KARR_AUTH_H

// Port of DeviceAuthentication.kt (KarrDeviceMode + LegacyDeviceAuthenticator)
// and KarrAuthenticationSession.kt. Framework-free C++ -- see protocol.h's
// comment for why that matters.
//
// Key provisioning itself (reading/storing the per-unit key, PLAN.md
// section 7) is key_store.h's job in a later stage. This module only
// consumes an already-selected 16-byte key for whichever DeviceKeyPurpose
// a KarrDeviceMode maps to, supplied through the KeyLookup callback below
// -- the same seam DeviceKeyProvider is in the Kotlin source, just without
// needing that interface's coroutine/Result machinery.

#include <array>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "protocol.h"

namespace karr {

// Port of KarrDeviceMode.kt. Only the `code` values and `keyPurpose` are
// ported -- `displayName`/`effectDescription` are UI copy for a desktop/
// Android app and have no bearing on the wire protocol this stage covers.
enum class KarrDeviceMode : uint8_t {
  Installer = 0,
  Dealer = 1,
  User = 2,
  NoSale = 3,
  Bca = 4,
  Valet = 5,
  Bootload = 6,
  Unconfigured = 7,
};

// Port of DeviceKeyPurpose (PER_UNIT_ENCRYPTION is omitted -- it's only
// used for the ENCRYPTED packet mode, out of scope per PLAN.md section 10).
enum class DeviceKeyPurpose : uint8_t {
  Customer,
  Dealer,
};

// Port of KarrDeviceMode.keyPurpose: CUSTOMER only for USER/VALET, DEALER
// for everything else.
DeviceKeyPurpose keyPurposeForMode(KarrDeviceMode mode);

// Port of KarrDeviceMode.fromStatusByte(): masks to the low 3 bits. All 8
// KarrDeviceMode codes occupy 0..7, so every masked value is valid (no
// null/throw case to port, unlike the Kotlin `entries.first { ... }`,
// which would throw NoSuchElementException if it ever mismatched -- it
// can't, for the same reason).
KarrDeviceMode modeFromStatusByte(uint8_t value);

// Port of LegacyDeviceAuthenticator.answerChallenge(). `key` must already
// be the 16-byte key for `mode`'s DeviceKeyPurpose -- dealer-vs-customer
// key selection happens one layer up (key_store.h in a later stage, or a
// test double here), same as the Kotlin DeviceKeyProvider seam.
struct LegacyAuthResult {
  bool ok = false;
  std::array<uint8_t, 32> response{};
  std::string error;
};

LegacyAuthResult legacyAnswerChallenge(const std::string& unitSerial,
                                        const std::vector<uint8_t>& challenge,
                                        KarrDeviceMode mode,
                                        const std::vector<uint8_t>& key);

// ---- Auth session state machine (port of KarrAuthenticationSession.kt) ----

// Port of the sealed AuthenticationAction interface, flattened to one
// struct + a type tag since C++ has no sealed-interface sugar.
enum class AuthActionType {
  None,
  Send,
  Authenticated,
  Failed,
};

struct AuthAction {
  AuthActionType type = AuthActionType::None;

  // Valid when type == Send.
  QtCommand command = QtCommand::None;
  std::vector<uint8_t> payload;

  // Valid when type == Authenticated.
  KarrDeviceMode unitMode = KarrDeviceMode::Unconfigured;
  // Stage 2 simplification, flagged for stage 3/4: this is the raw model
  // type byte from READ_MODE's payload[1], unvalidated. Kotlin's
  // `KarrUnitModel.fromTypeByte` can map an unexpected byte to "unrecognized
  // model" instead of trusting it; `KarrUnitModel` itself is out of scope
  // until a later stage, so don't treat `unitModel` as a validated model id
  // yet -- port `fromTypeByte`'s validation when `KarrUnitModel` is ported,
  // rather than assuming every observed byte is already a known model.
  bool hasUnitModel = false;
  uint8_t unitModel = 0;

  // Valid when type == Failed.
  std::string failureReason;
};

// Supplies the already-selected 16-byte key for a mode's DeviceKeyPurpose.
// Returns false if no key is available (mirrors the Kotlin
// `keyProvider.keyForUnit(...).getOrThrow()` failure path turning into a
// Result.failure that KarrAuthenticationSession.answer() catches).
using KeyLookup = std::function<bool(KarrDeviceMode mode, std::vector<uint8_t>& outKey)>;

// Port of KarrAuthenticationSession.kt. The Kotlin class tracks state
// implicitly through nullable fields (`challenge`, `awaitingResult`); this
// port makes the state explicit via the `State` enum below, but preserves
// the exact same transitions and failure conditions.
class KarrAuthenticationSession {
 public:
  explicit KarrAuthenticationSession(KeyLookup keyLookup);

  // Port of KarrAuthenticationSession.onPacket().
  AuthAction onPacket(const std::string& unitSerial, const QtPacket& packet);

  // Port of KarrAuthenticationSession.reset().
  void reset();

 private:
  enum class State {
    Idle,            // no challenge pending, not awaiting PROVIDE_AUTH result
    AwaitingMode,     // REQUEST_AUTH seen, READ_MODE sent, challenge held
    AwaitingResult,   // PROVIDE_AUTH sent, waiting for AUTH_SUCCESS/AUTH_FAILED
  };

  AuthAction begin(const std::vector<uint8_t>& payload);
  AuthAction answer(const std::string& unitSerial, const std::vector<uint8_t>& payload);
  AuthAction complete();
  AuthAction reject();

  KeyLookup keyLookup_;
  State state_ = State::Idle;
  std::vector<uint8_t> challenge_;
  bool hasUnitMode_ = false;
  KarrDeviceMode unitMode_ = KarrDeviceMode::Unconfigured;
  bool hasUnitModel_ = false;
  uint8_t unitModel_ = 0;
};

}  // namespace karr

#endif  // KARR_AUTH_H
