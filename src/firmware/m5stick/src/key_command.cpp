#include "key_command.h"

#include <Arduino.h>

#include <algorithm>
#include <cctype>
#include <string>

#include "karr_log.h"
#include "key_store.h"
#include "key_store_naming.h"

namespace {

std::string g_lineBuffer;
KeyStore g_keyStore;

// Defensive cap so a stuck/noisy serial line (no newline ever arriving)
// can't grow g_lineBuffer without bound. A KEYFILE line is the longest
// realistic command (a small JSON object with two 32-char hex fields);
// comfortably larger than that so a real Customer_Key+Dealer_Key file
// isn't truncated, while still bounding worst-case memory use.
constexpr size_t kMaxLineLength = 512;

const char* purposeDisplayName(karr::DeviceKeyPurpose purpose) {
  return purpose == karr::DeviceKeyPurpose::Customer ? "Customer" : "Dealer";
}

// Stores one decoded key and logs a SAFE confirmation (purpose name only,
// never the bytes, never anything derived from user-controlled text --
// unlike the pre-revision version, there's no serial argument left to
// even consider echoing).
void storeAndLog(karr::DeviceKeyPurpose purpose, std::vector<uint8_t>& keyBytes) {
  const bool stored = g_keyStore.store(purpose, keyBytes);
  std::fill(keyBytes.begin(), keyBytes.end(), uint8_t{0});
  if (stored) {
    KARR_KEY_LOG("[key] stored %s key.\n", purposeDisplayName(purpose));
  } else {
    KARR_KEY_LOG("[key] failed to store %s key (NVS write error).\n", purposeDisplayName(purpose));
  }
}

void handleKeyFile(const std::string& line) {
  // Everything after "KEYFILE" and its following whitespace is the JSON
  // payload verbatim -- NOT whitespace-tokenized the way the KEY command
  // is, since JSON syntax itself relies on spaces/colons/braces a
  // generic tokenizer would mangle.
  size_t jsonStart = 7;  // strlen("KEYFILE")
  while (jsonStart < line.size() &&
         std::isspace(static_cast<unsigned char>(line[jsonStart]))) {
    ++jsonStart;
  }
  const std::string json = line.substr(jsonStart);

  karr::ParsedKeyFileCommand parsed = karr::parseKeyFileCommand(json);
  if (!parsed.ok) {
    // parsed.error never contains a key value -- see key_store_naming.cpp.
    KARR_KEY_LOG("[key] rejected: %s\n", parsed.error.c_str());
    return;
  }

  if (parsed.hasCustomer) {
    storeAndLog(karr::DeviceKeyPurpose::Customer, parsed.customerKey);
  }
  if (parsed.hasDealer) {
    storeAndLog(karr::DeviceKeyPurpose::Dealer, parsed.dealerKey);
  }
}

void handleKey(const std::string& line) {
  karr::ParsedKeyCommand parsed = karr::parseKeyCommand(line);
  if (!parsed.ok) {
    // parsed.error never contains the key value -- see key_store_naming.cpp.
    KARR_KEY_LOG("[key] rejected: %s\n", parsed.error.c_str());
    return;
  }
  storeAndLog(parsed.purpose, parsed.keyBytes);
}

void handleLine(const std::string& line) {
  if (line.empty()) {
    return;
  }
  // KEYFILE is checked BEFORE the plain KEY prefix check below -- "KEY"
  // is itself a prefix of "KEYFILE", so checking the shorter one first
  // would misroute every KEYFILE line into handleKey()'s 3-token parser,
  // which would then just reject it as malformed (harmless, but wrong
  // command handled). Only recognize these two commands -- this Serial
  // console is shared with this firmware's existing debug logging
  // (ble_client.cpp/ui.cpp's Serial.printf calls), so anything else typed
  // here is silently ignored rather than spammed back as "rejected".
  if (line.rfind("KEYFILE", 0) == 0) {
    handleKeyFile(line);
    return;
  }
  if (line.rfind("KEY", 0) == 0) {
    handleKey(line);
    return;
  }
}

}  // namespace

namespace KeyCommand {

void poll() {
  // Only drains what's ALREADY buffered -- Serial.available()/.read()
  // never block, so this returns promptly even if no bytes (or a
  // half-typed line) are waiting, keeping loop()'s ~10ms cadence intact.
  while (Serial.available() > 0) {
    const int c = Serial.read();
    if (c < 0) {
      break;
    }
    // Both '\r' and '\n' are treated as line terminators (handles a
    // CR-only terminal, and CRLF fires handleLine() once on the real
    // content then once more on an empty line, which is a no-op).
    if (c == '\n' || c == '\r') {
      handleLine(g_lineBuffer);
      g_lineBuffer.clear();
      continue;
    }
    if (g_lineBuffer.size() < kMaxLineLength) {
      g_lineBuffer.push_back(static_cast<char>(c));
    }
    // Past kMaxLineLength: drop extra characters until the line
    // terminator arrives rather than growing without bound. The
    // resulting truncated line will simply fail validation.
  }
}

}  // namespace KeyCommand
