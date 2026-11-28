#ifndef KARR_KEY_STORE_H
#define KARR_KEY_STORE_H

// Stage 4 (PLAN.md section 7, pulled forward into this stage in minimal
// form, by explicit user decision -- full on-device key-entry UI stays
// stage 7): a Preferences-backed (ESP32 NVS) key store. Looked up from
// ble_client.cpp to build the karr::KeyLookup callback
// karr::KarrAuthenticationSession's constructor takes (lib/karr_protocol/
// auth.h), and written to from key_command.cpp's `KEY ...`/`KEYFILE ...`
// serial command handlers.
//
// REVISION, real-hardware correction: this used to be keyed by (unit
// serial, purpose), a faithful-looking port of DeviceAuthenticator.
// keyForUnit(serial, purpose)'s signature that turned out to be wrong
// about what the real app's storage actually does with `serial` --
// nothing. Reading EncryptedDeviceKeyStore.kt (../../shared/persistence/
// src/main/java/com/karr/key/data/EncryptedDeviceKeyStore.kt) directly
// shows the real app provisions exactly one Customer key and one Dealer
// key, globally -- `serial` is only checked for non-blank, never used to
// select among multiple stored entries. The serial-keyed version failed
// outright on the first real-hardware test (no key the user could type
// would ever satisfy an exact-match lookup the real app never performs),
// which is what surfaced this. Fixed to match the real app exactly: one
// key per purpose, period. See key_store_naming.h's header comment for
// the fuller account.
//
// Arduino-only (uses the Preferences library internally, in key_store.cpp)
// -- unlike key_store_naming.h's pure helpers, this is not natively
// testable, same reason ble_client.h/.cpp aren't (see ble_client.h's
// header comment). NVS entry names come from key_store_naming.h's
// purposeStorageKey() -- a fixed "customer_key"/"dealer_key" string, no
// truncation/collision concerns now that there's no serial to encode.
//
// Security hygiene (PLAN.md section 7, non-negotiable): KeyStore itself
// never calls Serial.print/printf with the raw key bytes, in any success
// or error path -- see key_store.cpp's store()/lookup(). Note (document,
// don't try to work around, per this stage's brief): the local serial
// terminal's own character ECHO of what the user TYPES while entering a
// `KEY ...`/`KEYFILE ...` command (if the terminal program has local echo
// enabled) is outside this firmware's control -- this class only controls
// what the firmware itself prints back, not what a terminal echoes of the
// input line.
//
// Caveat carried over from PLAN.md section 7 itself, to flag to the user
// rather than silently work around: Preferences/NVS is unencrypted by
// default on a classic ESP32 -- anyone with physical USB access to this
// device can read the flash back out with `esptool read_flash` and
// recover a stored key. ESP32 flash encryption fixes this but permanently
// burns eFuses (irreversible, and affects the re-flashing workflow this
// project's stages 1-3 already relied on). That trade-off is explicitly
// deferred to stage 7 (PLAN.md section 7), not decided here.

#include <vector>

#include "auth.h"  // karr::DeviceKeyPurpose

class KeyStore {
 public:
  KeyStore() = default;
  ~KeyStore() = default;

  // Validates and stores `key` for `purpose`, globally -- overwriting
  // whatever was previously provisioned for that same purpose, same as
  // the real app's EncryptedDeviceKeyStore.provision(). Returns false
  // (and never touches NVS) if `key` isn't exactly 16 bytes.
  // key_command.cpp's command handlers are expected to have already
  // validated hex-length/purpose-word shape via karr::parseKeyCommand()/
  // karr::parseKeyFileCommand() (key_store_naming.h) before calling this,
  // but store() checks independently rather than trusting the caller.
  bool store(karr::DeviceKeyPurpose purpose, const std::vector<uint8_t>& key);

  // Looks up the previously stored key for `purpose` into `outKey`. False
  // if nothing is stored for that purpose (or the stored entry isn't
  // exactly 16 bytes, which shouldn't happen since store() only ever
  // writes 16-byte entries -- checked anyway rather than trusting NVS
  // content blindly).
  bool lookup(karr::DeviceKeyPurpose purpose, std::vector<uint8_t>& outKey);

 private:
  // Holds no member state (each call opens/closes its own Preferences
  // handle, see key_store.cpp) -- copying would be harmless, but there's
  // no reason for it either, so disabled for clarity.
  KeyStore(const KeyStore&) = delete;
  KeyStore& operator=(const KeyStore&) = delete;
};

#endif  // KARR_KEY_STORE_H
