#ifndef KARR_KEY_STORE_NAMING_H
#define KARR_KEY_STORE_NAMING_H

// Stage 4 (PLAN.md section 7, pulled forward in minimal form), REVISED
// after real-hardware testing surfaced an architecture mismatch: pure,
// framework-free helper functions for KeyStore's NVS-key-name derivation
// and for parsing the `KEY <CUSTOMER|DEALER> <hex>` / `KEYFILE <json>`
// serial commands. No Preferences/Arduino/Serial types here, same reason
// ble_classify.h stayed framework-free (PLAN.md section 4) -- natively
// unit-testable from test/test_key_store_naming/test_key_store_naming.cpp
// without hardware.
//
// REVISION, real-hardware correction: the original design keyed every
// stored key by (unit serial, purpose) -- a faithful-looking port of
// DeviceAuthenticator.keyForUnit(serial, purpose)'s SIGNATURE, but wrong
// about what the real app actually does with `serial`. Reading the real
// app's storage implementation
// (../../shared/persistence/src/main/java/com/karr/key/data/
// EncryptedDeviceKeyStore.kt) shows `serial` is only ever checked for
// non-blank -- it is NEVER used to select among multiple stored keys.
// The real app provisions exactly one Customer key and one Dealer key,
// globally, full stop (SettingsScreen.kt's provisionKey()/importKeyFile()
// both call `deviceKeys.provision(purpose, key)` -- no serial parameter
// even exists at that call site). Requiring an exact serial match here
// was a real bug, not a stricter-but-equivalent design: on the first
// real-hardware test, authentication failed outright ("the local
// challenge response could not be generated") because nothing the user
// could type would ever match the unit's own advertised name closely
// enough through a lookup the real app never performs in the first
// place. Fixed by dropping the serial from storage/lookup entirely, to
// genuinely match EncryptedDeviceKeyStore.kt rather than a plausible-
// looking guess at it. (The unit's serial is still used elsewhere,
// correctly and unchanged -- auth.cpp's legacyAnswerChallenge() still
// takes it to compute the CUSTOMER-purpose response's serial-substitution
// bytes, which is a completely different mechanism from key STORAGE and
// was never the bug.)
//
// Three separate pure concerns live here:
//  (a) purposeStorageKey(): the fixed NVS entry name per purpose (just
//      "customer_key"/"dealer_key" -- no truncation/collision concerns
//      now that there's no serial to encode).
//  (b) parseLenientHex(): mirrors the real app's ResearchKeyEncoding.
//      parseLegacyHex() exactly -- strips whitespace/':'/'-' separators,
//      then requires exactly 32 remaining hex characters. Shared by both
//      commands below, since the real app's own hex tolerance is uniform
//      across manual entry and JSON-embedded values.
//  (c) ParsedKeyCommand / parseKeyCommand(): the simplified `KEY
//      <CUSTOMER|DEALER> <hex>` command (serial removed -- see the
//      revision note above). Also removes the entire "does this token
//      look like smuggled key material" heuristic stage 4's original
//      review had to add: with no serial argument for a key to hide
//      inside, that whole attack surface is gone by construction, not
//      patched over.
//  (d) ParsedKeyFileCommand / parseKeyFileCommand(): a minimal,
//      deliberately narrow JSON-object parser for the real app's actual
//      key-delivery file format (../../android/app/src/main/java/com/
//      karr/key/ui/ResearchKeyFile.kt): `{"Customer_Key": "<hex>",
//      "Dealer_Key": "<hex>"}`, either key optional, key names matched
//      case-insensitively and ignoring non-letter characters (so
//      "Customer_Key", "customerkey", "CUSTOMER-KEY" all match) -- ported
//      from ResearchKeyFile.parse()'s own matching rule, not
//      independently invented. This is NOT a general JSON parser: it
//      only understands a single flat object of string:string pairs,
//      which is all this schema ever needs, and deliberately doesn't
//      pull in a JSON library for that.

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "auth.h"  // karr::DeviceKeyPurpose

namespace karr {

// The fixed NVS entry name for a purpose -- "customer_key"/"dealer_key".
// No serial component (see this header's revision note): the real app
// provisions one key per purpose, globally, and this firmware now matches
// that exactly.
const char* purposeStorageKey(DeviceKeyPurpose purpose);

// Port of ResearchKeyEncoding.parseLegacyHex(): strips whitespace, ':',
// and '-' from `value`, then requires exactly 32 hex characters remain.
// `outKey` is resized to 16 bytes and filled on success; left untouched
// on failure. `fieldLabel` (e.g. "Customer_Key", "the key") is used ONLY
// to name which field was wrong in `error` -- never the value itself.
struct LenientHexResult {
  bool ok = false;
  std::vector<std::uint8_t> keyBytes;  // exactly 16 bytes when ok == true
  std::string error;                    // never contains the input value
};
LenientHexResult parseLenientHex(const std::string& value, const std::string& fieldLabel);

// Result of parsing one `KEY <CUSTOMER|DEALER> <hex>` command line.
struct ParsedKeyCommand {
  bool ok = false;
  DeviceKeyPurpose purpose = DeviceKeyPurpose::Dealer;
  std::vector<std::uint8_t> keyBytes;  // exactly 16 bytes when ok == true
  std::string error;                    // never contains the key value
};
ParsedKeyCommand parseKeyCommand(const std::string& line);

// Result of parsing one `KEYFILE <json>` command line, where `<json>` is
// everything after the first space (NOT whitespace-tokenized the way
// parseKeyCommand() is, since JSON syntax itself uses spaces, colons, and
// braces that a generic tokenizer would mangle).
struct ParsedKeyFileCommand {
  bool ok = false;
  bool hasCustomer = false;
  std::vector<std::uint8_t> customerKey;  // valid when hasCustomer
  bool hasDealer = false;
  std::vector<std::uint8_t> dealerKey;    // valid when hasDealer
  std::string error;                       // never contains a key value
};
ParsedKeyFileCommand parseKeyFileCommand(const std::string& json);

}  // namespace karr

#endif  // KARR_KEY_STORE_NAMING_H
