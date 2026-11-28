#include "ble_classify.h"

#include <algorithm>
#include <cctype>

namespace karr {

namespace {

std::string trim(const std::string& s) {
  const size_t start = s.find_first_not_of(" \t\r\n");
  if (start == std::string::npos) {
    return "";
  }
  const size_t end = s.find_last_not_of(" \t\r\n");
  return s.substr(start, end - start + 1);
}

std::string toUpper(const std::string& s) {
  std::string out = s;
  std::transform(out.begin(), out.end(), out.begin(), [](unsigned char c) {
    return static_cast<char>(std::toupper(c));
  });
  return out;
}

// Review correction (stage 3 review): the Kotlin reference does NOT
// uppercase before its plain "DR "/"QT " prefix check -- that check runs on
// the trimmed, ORIGINAL-case name (CompatibleKarrDevice.kt's `trimmedName`),
// which is deliberately case-sensitive so a look-alike like "Dr Pepper
// Speaker" or "Drone Controller" is rejected. Uppercasing only happens for
// the SEPARATE exact-serial-format regex (`^(DR|QT) [A-F0-9]{7,8}$` against
// the uppercased name), which is why a lowercase-but-well-formed serial like
// "dr 12345678" still counts as a match in the original app: not through
// the prefix check, but through that regex. This port reproduces both
// paths instead of one looser merged check, since the merged version
// matched a strictly larger set of names (any case) than the real app does.
bool matchesExactSerialShape(const std::string& upper) {
  // "DR "/"QT " (3 chars) + 7 or 8 uppercase hex digits, nothing else.
  if (upper.size() < 3) {
    return false;
  }
  const std::string family = upper.substr(0, 2);
  if (family != "DR" && family != "QT") {
    return false;
  }
  if (upper[2] != ' ') {
    return false;
  }
  const std::string rest = upper.substr(3);
  if (rest.size() != 7 && rest.size() != 8) {
    return false;
  }
  return std::all_of(rest.begin(), rest.end(), [](unsigned char c) {
    return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F');
  });
}

} // namespace

BleClassification classify(const std::string& name, bool hasUartService) {
  BleClassification result;

  const std::string trimmed = trim(name);

  // Case-sensitive prefix check (Kotlin's `trimmedName.startsWith("DR ")`),
  // deliberately rejecting case look-alikes.
  const bool strictPrefixMatch =
      trimmed.rfind("DR ", 0) == 0 || trimmed.rfind("QT ", 0) == 0;

  // Separately, a well-formed serial matches case-insensitively, since the
  // real app uppercases before testing this one against the exact-format
  // regex.
  const bool exactSerialMatch = matchesExactSerialShape(toUpper(trimmed));

  result.nameMatched = strictPrefixMatch || exactSerialMatch;
  result.serviceMatched = hasUartService;

  return result;
}

} // namespace karr
