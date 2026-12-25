#ifndef KARR_RESPONSE_DECODE_H
#define KARR_RESPONSE_DECODE_H

// Human-readable decode of KARR read-response payloads.
//
// Port of QtResponseDecoder.kt (decodeMode / decodeState / decodeBattery /
// decodeFirmware / decodeViolations /
// decodeViolationInhibit / decodeSettings / decodeCanReadFlag /
// decodeCanErrors / decodeRemotes / decodeSpecificSetting +
// decodeDr1SpecificSetting, with the selector labels of QtSpecificSetting.kt;
// plus the unsolicited-push decoders decodeVehicleEvent / decodeRemoteLearnt /
// decodeRemoteTestReceived)
// and the type-byte -> name map of KarrUnitModel.kt. Each function returns display lines in the same order as
// the Kotlin decoder; a payload too short to decode yields a single
// "Unable to decode: ..." line.
//
// Display adaptation for the 135px screen and embedded glyph font: where the
// Kotlin decoder uses an em dash ("—") the firmware uses an ASCII " - ", and
// a couple of labels are shortened. The decoded VALUES are byte-exact against
// the shared decoder; only the surrounding wording differs where noted.
//
// Framework-free (std only plus the protocol lib) so it is natively
// unit-testable, same pattern as vin_decode.*.

#include <cstdint>
#include <string>
#include <vector>

namespace karr {

std::vector<std::string> decodeModeResponse(const std::vector<uint8_t>& payload);
std::vector<std::string> decodeStateResponse(const std::vector<uint8_t>& payload);
std::vector<std::string> decodeBatteryResponse(const std::vector<uint8_t>& payload);
std::vector<std::string> decodeFirmwareResponse(const std::vector<uint8_t>& payload);
std::vector<std::string> decodeViolationsResponse(const std::vector<uint8_t>& payload);
// hasUnitModel/unitModel are the auth handshake's raw type byte: QT6 CAN
// reports the door inhibit on a different bit than every other unit.
std::vector<std::string> decodeViolationInhibitResponse(const std::vector<uint8_t>& payload,
                                                        bool hasUnitModel, uint8_t unitModel);
// READ_ALL_SETTINGS: the common fields, then the fields of the layout the unit
// model selects (or a note that the model's layout is not confirmed).
std::vector<std::string> decodeSettingsResponse(const std::vector<uint8_t>& payload,
                                                bool hasUnitModel, uint8_t unitModel);
std::vector<std::string> decodeCanReadFlagResponse(const std::vector<uint8_t>& payload);
std::vector<std::string> decodeCanErrorsResponse(const std::vector<uint8_t>& payload);
std::vector<std::string> decodeRemotesResponse(const std::vector<uint8_t>& payload);
std::vector<std::string> decodeSpecificSettingResponse(const std::vector<uint8_t>& payload,
                                                       bool hasUnitModel, uint8_t unitModel);

// Unsolicited pushes (the unit sends these spontaneously; they are never
// requested). Each returns the lines of the app decoder's QtDecodedResponse
// (without its heading) -- always exactly one line.
// VEHICLE_EVENT: Data[0] is the event source, later bytes per-source detail.
std::vector<std::string> decodeVehicleEventResponse(const std::vector<uint8_t>& payload);
// REMOTE_LEARNT: the payload layout is not established, so it is only
// hex-dumped and labelled undecoded.
std::vector<std::string> decodeRemoteLearntResponse(const std::vector<uint8_t>& payload);
// REMOTE_TEST_RECEIVED: recognition only; the payload is never interpreted.
std::vector<std::string> decodeRemoteTestReceivedResponse(const std::vector<uint8_t>& payload);

}  // namespace karr

#endif  // KARR_RESPONSE_DECODE_H
