#include "vin_decode.h"

#include <cctype>
#include <cstddef>
#include <cstring>

namespace karr {

namespace {

constexpr size_t kVinLength = 17;

struct WmiEntry {
  const char* prefix;  // 2 or 3 uppercase characters
  const char* maker;
};

// Curated, non-exhaustive common-makes table. Longest prefix wins (3-char
// entries are consulted before 2-char region/maker fallbacks). Add rows here
// to extend coverage; nothing else needs to change.
const WmiEntry kWmiTable[] = {
    // Toyota / Lexus
    {"JT", "Toyota"}, {"2T", "Toyota"}, {"4T", "Toyota"}, {"5TD", "Toyota"}, {"5TF", "Toyota"},
    {"JTH", "Lexus"}, {"2T2", "Lexus"},
    // Honda / Acura
    {"1HG", "Honda"}, {"2HG", "Honda"}, {"JHM", "Honda"}, {"19X", "Honda"}, {"5FN", "Honda"},
    {"5J6", "Honda"}, {"19U", "Acura"}, {"JH4", "Acura"},
    // Ford
    {"1FA", "Ford"}, {"1FB", "Ford"}, {"1FC", "Ford"}, {"1FD", "Ford"}, {"1FM", "Ford"},
    {"1FT", "Ford"}, {"2FA", "Ford"}, {"3FA", "Ford"},
    // GM: Chevrolet / GMC / Cadillac / Buick
    {"1G1", "Chevrolet"}, {"1GC", "Chevrolet"}, {"1GN", "Chevrolet"}, {"2G1", "Chevrolet"},
    {"KL", "Chevrolet"}, {"3G", "General Motors"}, {"1GT", "GMC"},
    {"1GK", "GMC"}, {"2GK", "GMC"}, {"3GK", "GMC"},
    {"1GY", "Cadillac"}, {"1G6", "Cadillac"},
    {"1G4", "Buick"}, {"KL4", "Buick"},
    // Nissan / Infiniti
    {"1N4", "Nissan"}, {"1N6", "Nissan"}, {"JN1", "Nissan"}, {"JN8", "Nissan"}, {"3N1", "Nissan"},
    {"5N1", "Nissan"}, {"JNK", "Infiniti"}, {"JNR", "Infiniti"},
    // Hyundai / Kia
    {"KMH", "Hyundai"}, {"5NP", "Hyundai"}, {"KM8", "Hyundai"},
    {"KND", "Kia"}, {"5XY", "Kia"}, {"KNA", "Kia"}, {"KNM", "Kia"},
    // Subaru / Mazda / Mitsubishi
    {"JF1", "Subaru"}, {"JF2", "Subaru"}, {"4S3", "Subaru"}, {"4S4", "Subaru"},
    {"JM1", "Mazda"}, {"JM3", "Mazda"}, {"4F", "Mazda"},
    {"JA3", "Mitsubishi"}, {"4A3", "Mitsubishi"}, {"ML", "Mitsubishi"},
    // Volkswagen / Audi
    {"WVW", "Volkswagen"}, {"3VW", "Volkswagen"}, {"1VW", "Volkswagen"}, {"WV1", "Volkswagen"},
    {"WV2", "Volkswagen"}, {"WAU", "Audi"}, {"WA1", "Audi"}, {"TRU", "Audi"},
    // BMW / Mercedes-Benz
    {"WBA", "BMW"}, {"WBS", "BMW"}, {"WBX", "BMW"}, {"4US", "BMW"}, {"5UX", "BMW"}, {"5YM", "BMW"},
    {"WDB", "Mercedes-Benz"}, {"WDD", "Mercedes-Benz"}, {"WDC", "Mercedes-Benz"},
    {"WDF", "Mercedes-Benz"}, {"4JG", "Mercedes-Benz"}, {"55S", "Mercedes-Benz"},
    // Tesla / Volvo
    {"5YJ", "Tesla"}, {"7SA", "Tesla"}, {"LRW", "Tesla"}, {"YV1", "Volvo"}, {"YV4", "Volvo"},
    // Stellantis / Chrysler group
    {"1J4", "Jeep"}, {"1J8", "Jeep"}, {"1C4", "Jeep"}, {"3C4", "Jeep"},
    {"1B3", "Dodge/RAM"}, {"2B3", "Dodge/RAM"}, {"3D7", "Dodge/RAM"}, {"1C6", "Dodge/RAM"},
    {"3C6", "Dodge/RAM"},
    {"1C3", "Chrysler"}, {"2C3", "Chrysler"}, {"3C3", "Chrysler"},
    // Others
    {"WP0", "Porsche"}, {"WP1", "Porsche"}, {"SAL", "Land Rover"}, {"SAJ", "Jaguar"},
};

// Year codes for VIN position 10 in year order starting at 1980 (30 codes);
// the 2010-2039 year is the same index + 30. I, O, Q, U, Z and 0 are never
// year codes, so they are absent here (-> no year).
int yearForCode(char c, bool secondCycle) {
  static const char kCodes[] = "ABCDEFGHJKLMNPRSTVWXY123456789";
  if (c == '\0') {
    return 0;
  }
  const char* hit = std::strchr(kCodes, c);
  if (hit == nullptr) {
    return 0;
  }
  const int offset = static_cast<int>(hit - kCodes);
  return 1980 + offset + (secondCycle ? 30 : 0);
}

}  // namespace

std::string decodeVinModelYear(const std::string& vin) {
  if (vin.length() != kVinLength) {
    return "";
  }
  const unsigned char pos7 = static_cast<unsigned char>(vin[6]);
  bool secondCycle;
  if (std::isdigit(pos7)) {
    secondCycle = false;
  } else if (std::isalpha(pos7)) {
    secondCycle = true;
  } else {
    return "";
  }
  const char code = static_cast<char>(std::toupper(static_cast<unsigned char>(vin[9])));
  const int year = yearForCode(code, secondCycle);
  return year == 0 ? "" : std::to_string(year);
}

std::string decodeVinManufacturer(const std::string& vin) {
  if (vin.length() != kVinLength) {
    return "";
  }
  char wmi[4] = {0, 0, 0, 0};
  for (size_t i = 0; i < 3; ++i) {
    wmi[i] = static_cast<char>(std::toupper(static_cast<unsigned char>(vin[i])));
  }
  // Longest prefix first: all 3-char entries, then 2-char fallbacks.
  for (size_t len = 3; len >= 2; --len) {
    for (const WmiEntry& entry : kWmiTable) {
      if (std::strlen(entry.prefix) == len && std::strncmp(entry.prefix, wmi, len) == 0) {
        return entry.maker;
      }
    }
  }
  return "";
}

std::string decodeVinSummary(const std::string& vin) {
  const std::string year = decodeVinModelYear(vin);
  const std::string maker = decodeVinManufacturer(vin);
  if (year.empty()) {
    return maker;
  }
  return maker.empty() ? year : year + " " + maker;
}

}  // namespace karr
