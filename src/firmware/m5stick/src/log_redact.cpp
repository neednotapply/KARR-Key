#include "log_redact.h"

namespace karr {

namespace {

bool isHexDigit(char c) {
  return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
}

// A MAC occupies exactly 17 characters: HH:HH:HH:HH:HH:HH, with hex digits at
// every position except the five colons at offsets 2, 5, 8, 11 and 14.
bool matchesMacAt(const std::string& s, size_t i) {
  if (i + 17 > s.size()) {
    return false;
  }
  for (size_t p = 0; p < 17; ++p) {
    const char c = s[i + p];
    if (p % 3 == 2) {
      if (c != ':') return false;
    } else if (!isHexDigit(c)) {
      return false;
    }
  }
  // Must start on a real octet boundary: a preceding hex digit or colon would
  // mean this is the tail of a longer address-like run, not its start.
  if (i > 0) {
    const char before = s[i - 1];
    if (isHexDigit(before) || before == ':') return false;
  }
  // A trailing hex digit (with no separating colon) would likewise mean the
  // 17 chars are only part of a longer hex token. A trailing ':' is allowed --
  // it is the "<label>: <detail>" separator the sweep result strings use.
  const size_t after = i + 17;
  if (after < s.size() && isHexDigit(s[after])) {
    return false;
  }
  return true;
}

}  // namespace

std::string redactMacForLog(const std::string& text) {
  std::string out;
  out.reserve(text.size());
  size_t i = 0;
  while (i < text.size()) {
    if (matchesMacAt(text, i)) {
      out += "**:**:**:**:**:";
      out += text[i + 15];
      out += text[i + 16];
      i += 17;
    } else {
      out += text[i];
      ++i;
    }
  }
  return out;
}

}  // namespace karr
