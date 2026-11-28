#include "key_store_naming.h"

#include <algorithm>
#include <cctype>

namespace karr {

namespace {

int hexNibble(char c) {
  if (c >= '0' && c <= '9') {
    return c - '0';
  }
  if (c >= 'a' && c <= 'f') {
    return 10 + (c - 'a');
  }
  if (c >= 'A' && c <= 'F') {
    return 10 + (c - 'A');
  }
  return -1;
}

std::string toUpperAscii(const std::string& value) {
  std::string upper = value;
  std::transform(upper.begin(), upper.end(), upper.begin(),
                  [](unsigned char c) { return static_cast<char>(std::toupper(c)); });
  return upper;
}

bool isHexDisguiseSeparator(char c) {
  return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == ':' || c == '-';
}

}  // namespace

const char* purposeStorageKey(DeviceKeyPurpose purpose) {
  return purpose == DeviceKeyPurpose::Customer ? "customer_key" : "dealer_key";
}

LenientHexResult parseLenientHex(const std::string& value, const std::string& fieldLabel) {
  LenientHexResult result;

  // Port of ResearchKeyEncoding.parseLegacyHex(): strip whitespace/':'/
  // '-' first, THEN check length -- same order the real app uses, so
  // e.g. "00:01:02:...0f" (a real, expected input shape when copying a
  // byte-separated dump) strips down to 32 hex characters and passes,
  // not rejected for being "too long" before stripping.
  std::string stripped;
  stripped.reserve(value.size());
  for (char c : value) {
    if (!isHexDisguiseSeparator(c)) {
      stripped.push_back(c);
    }
  }

  if (stripped.size() != 32) {
    result.error = fieldLabel + " must decode to exactly 16 hex bytes.";
    return result;
  }
  if (!std::all_of(stripped.begin(), stripped.end(),
                    [](unsigned char c) { return std::isxdigit(c) != 0; })) {
    result.error = fieldLabel + " contains a non-hexadecimal character.";
    return result;
  }

  std::vector<std::uint8_t> bytes;
  bytes.reserve(16);
  for (size_t i = 0; i < stripped.size(); i += 2) {
    const int hi = hexNibble(stripped[i]);
    const int lo = hexNibble(stripped[i + 1]);
    // Already validated all-hex above; hi/lo can't be -1 here.
    bytes.push_back(static_cast<std::uint8_t>((hi << 4) | lo));
  }

  result.ok = true;
  result.keyBytes = std::move(bytes);
  return result;
}

ParsedKeyCommand parseKeyCommand(const std::string& line) {
  ParsedKeyCommand result;

  std::vector<std::string> tokens;
  {
    std::string token;
    for (char c : line) {
      if (std::isspace(static_cast<unsigned char>(c))) {
        if (!token.empty()) {
          tokens.push_back(token);
          token.clear();
        }
      } else {
        token.push_back(c);
      }
    }
    if (!token.empty()) {
      tokens.push_back(token);
    }
  }

  // Revision (real-hardware correction, see this header's comment):
  // `KEY <CUSTOMER|DEALER> <hex>` -- exactly 3 tokens. The unit serial
  // that used to be a 4th-or-more token is gone: the real app never keys
  // storage by serial, so there's nothing here for it to occupy.
  if (tokens.size() != 3 || tokens[0] != "KEY") {
    result.error = "Usage: KEY <CUSTOMER|DEALER> <32-hex-chars>";
    return result;
  }

  const std::string upperPurpose = toUpperAscii(tokens[1]);
  if (upperPurpose == "CUSTOMER") {
    result.purpose = DeviceKeyPurpose::Customer;
  } else if (upperPurpose == "DEALER") {
    result.purpose = DeviceKeyPurpose::Dealer;
  } else {
    result.error = "Expected purpose CUSTOMER or DEALER as the first argument.";
    return result;
  }

  const LenientHexResult hex = parseLenientHex(tokens[2], "The key");
  if (!hex.ok) {
    result.error = hex.error;
    return result;
  }

  result.ok = true;
  result.keyBytes = hex.keyBytes;
  return result;
}

namespace {

// Deliberately narrow JSON-object scanner (NOT a general JSON parser --
// see key_store_naming.h's header comment for why that's intentional):
// understands exactly `{ "key" : "value" , "key" : "value" ... }`, no
// nesting, no escapes, no non-string values. That's the entire shape
// ResearchKeyFile.kt's own format ever needs.
struct JsonScanner {
  const std::string& text;
  size_t pos = 0;

  explicit JsonScanner(const std::string& t) : text(t) {}

  void skipWhitespace() {
    while (pos < text.size() && std::isspace(static_cast<unsigned char>(text[pos]))) {
      ++pos;
    }
  }

  bool consume(char expected) {
    skipWhitespace();
    if (pos < text.size() && text[pos] == expected) {
      ++pos;
      return true;
    }
    return false;
  }

  // Reads a quoted string starting at the current (already
  // whitespace-skipped) position. No escape handling: this schema's
  // field names and hex values never legitimately contain a `"` or `\`,
  // so a literal scan to the next quote is sufficient and keeps this
  // scanner small.
  bool readString(std::string& out) {
    skipWhitespace();
    if (pos >= text.size() || text[pos] != '"') {
      return false;
    }
    ++pos;
    const size_t start = pos;
    while (pos < text.size() && text[pos] != '"') {
      ++pos;
    }
    if (pos >= text.size()) {
      return false;  // unterminated string
    }
    out = text.substr(start, pos - start);
    ++pos;  // closing quote
    return true;
  }
};

// Port of ResearchKeyFile.parse()'s key-name matching: keep only letters,
// lowercase them. So "Customer_Key", "customerkey", "CUSTOMER-KEY" and
// "Customer Key" all normalize to "customerkey".
std::string letterSlug(const std::string& name) {
  std::string slug;
  slug.reserve(name.size());
  for (char c : name) {
    if (std::isalpha(static_cast<unsigned char>(c))) {
      slug.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(c))));
    }
  }
  return slug;
}

}  // namespace

ParsedKeyFileCommand parseKeyFileCommand(const std::string& json) {
  ParsedKeyFileCommand result;

  // Port of ResearchKeyFile.parse()'s `json.trimStart('﻿')` -- strip
  // a leading UTF-8 BOM (EF BB BF) if the pasted file happened to carry
  // one, same reason the real app strips it.
  std::string text = json;
  if (text.size() >= 3 && static_cast<unsigned char>(text[0]) == 0xEF &&
      static_cast<unsigned char>(text[1]) == 0xBB && static_cast<unsigned char>(text[2]) == 0xBF) {
    text.erase(0, 3);
  }

  JsonScanner scanner(text);
  if (!scanner.consume('{')) {
    result.error = "Expected a JSON object starting with '{'.";
    return result;
  }

  std::string customerText;
  std::string dealerText;
  bool sawCustomer = false;
  bool sawDealer = false;

  scanner.skipWhitespace();
  if (scanner.pos < text.size() && text[scanner.pos] != '}') {
    while (true) {
      std::string key;
      if (!scanner.readString(key)) {
        result.error = "Expected a quoted field name.";
        return result;
      }
      if (!scanner.consume(':')) {
        result.error = "Expected ':' after a field name.";
        return result;
      }
      std::string value;
      if (!scanner.readString(value)) {
        result.error = key + " must be a quoted hex string.";
        return result;
      }

      const std::string slug = letterSlug(key);
      if (slug == "customerkey") {
        customerText = value;
        sawCustomer = true;
      } else if (slug == "dealerkey") {
        dealerText = value;
        sawDealer = true;
      }
      // Any other field name is silently ignored, same as
      // ResearchKeyFile.parse()'s `return@forEach` for an unrecognized
      // key.

      if (scanner.consume(',')) {
        continue;
      }
      break;
    }
  }

  if (!scanner.consume('}')) {
    result.error = "Expected '}' to close the JSON object.";
    return result;
  }

  if (!sawCustomer && !sawDealer) {
    result.error = "No Customer_Key or Dealer_Key field found.";
    return result;
  }

  if (sawCustomer) {
    const LenientHexResult hex = parseLenientHex(customerText, "Customer_Key");
    if (!hex.ok) {
      result.error = hex.error;
      return result;
    }
    result.hasCustomer = true;
    result.customerKey = hex.keyBytes;
  }
  if (sawDealer) {
    const LenientHexResult hex = parseLenientHex(dealerText, "Dealer_Key");
    if (!hex.ok) {
      result.error = hex.error;
      return result;
    }
    result.hasDealer = true;
    result.dealerKey = hex.keyBytes;
  }

  result.ok = true;
  return result;
}

}  // namespace karr
