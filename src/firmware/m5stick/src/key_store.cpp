#include "key_store.h"

#include <Preferences.h>

#include "key_store_naming.h"

namespace {

// Single NVS namespace for every provisioned key (PLAN.md section 7) --
// individual entries are disambiguated by karr::purposeStorageKey()'s
// fixed per-purpose name ("customer_key"/"dealer_key"), not by one
// namespace per unit. Revision (real-hardware correction, see key_store.h):
// previously disambiguated by a derived (serial, purpose) name; the real
// app's own storage never varies by serial, so there is nothing left to
// disambiguate beyond purpose.
constexpr const char* kNamespace = "karr_keys";
constexpr size_t kKeyBytes = 16;

}  // namespace

bool KeyStore::store(karr::DeviceKeyPurpose purpose, const std::vector<uint8_t>& key) {
  if (key.size() != kKeyBytes) {
    return false;
  }
  const char* nvsKeyName = karr::purposeStorageKey(purpose);

  Preferences preferences;
  if (!preferences.begin(kNamespace, /*readOnly=*/false)) {
    return false;
  }
  // putBytes() returns the number of bytes actually written -- compared
  // against kKeyBytes rather than just truthiness, so a partial write
  // (e.g. NVS partition almost full) is reported as a failure instead of
  // silently accepted.
  const size_t written = preferences.putBytes(nvsKeyName, key.data(), key.size());
  preferences.end();

  // NEVER log `key` here, on either the success or failure path -- see
  // key_store.h's header comment.
  return written == kKeyBytes;
}

bool KeyStore::lookup(karr::DeviceKeyPurpose purpose, std::vector<uint8_t>& outKey) {
  const char* nvsKeyName = karr::purposeStorageKey(purpose);

  Preferences preferences;
  // readOnly=true: this path never provisions, only reads. begin() with
  // readOnly=true also simply fails (returns false) if the "karr_keys"
  // namespace has never been created yet (nothing provisioned at all) --
  // treated as "not found" below, not an error worth distinguishing for
  // this stage's callers.
  if (!preferences.begin(kNamespace, /*readOnly=*/true)) {
    return false;
  }

  bool found = false;
  if (preferences.isKey(nvsKeyName) && preferences.getBytesLength(nvsKeyName) == kKeyBytes) {
    outKey.resize(kKeyBytes);
    const size_t read = preferences.getBytes(nvsKeyName, outKey.data(), kKeyBytes);
    found = (read == kKeyBytes);
    if (!found) {
      outKey.clear();
    }
  }

  preferences.end();
  return found;
}
