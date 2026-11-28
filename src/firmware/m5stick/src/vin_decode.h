#ifndef KARR_VIN_DECODE_H
#define KARR_VIN_DECODE_H

// Offline VIN decoding: model year and manufacturer only.
//
// The real Android app decodes VIN -> make/model by calling the NHTSA vPIC
// web service (VpicVinDecoder.kt). The M5StickC Plus has no network, so that
// is not portable; this module covers the bounded subset that can be derived
// from the VIN string alone:
//   - model year, from the 10th character (ISO 3779 year code), with the
//     30-year cycle disambiguated by the 7th character (digit => 1980-2009,
//     letter => 2010-2039);
//   - manufacturer, from the WMI (first 3 characters) via a CURATED
//     common-makes table in vin_decode.cpp. The table is deliberately
//     non-exhaustive and easy to extend; an unknown WMI simply yields no
//     manufacturer (the year can still be shown).
//
// Framework-free (plain std::string only; no Arduino/M5Unified/NimBLE types)
// so it is natively unit-testable, same pattern as ble_classify.* and
// key_store_naming.*.

#include <string>

namespace karr {

// 4-digit model year as a string (e.g. "2015"), or empty if `vin` is not
// 17 characters long or its year code / 7th character is unusable.
std::string decodeVinModelYear(const std::string& vin);

// Manufacturer name for the VIN's WMI, or empty if `vin` is not 17
// characters long or the WMI isn't in the embedded table.
std::string decodeVinManufacturer(const std::string& vin);

// "<year> <make>" -- each part omitted if undecodable; empty if both are.
std::string decodeVinSummary(const std::string& vin);

}  // namespace karr

#endif  // KARR_VIN_DECODE_H
