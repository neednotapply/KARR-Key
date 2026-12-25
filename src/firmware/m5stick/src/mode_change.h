#pragma once

#include "auth.h"  // karr::KarrDeviceMode

namespace karr {

// Outcome of verifying a CHANGE_MODE by reading the unit's mode back.
enum class ModeChangeOutcome {
  Confirmed,   // READ_MODE returned a mode byte equal to the requested mode
  Mismatch,    // READ_MODE returned a different mode than requested
  NoModeByte,  // READ_MODE succeeded but carried no mode byte
  Unverified,  // the follow-up READ_MODE did not return (timeout / link drop)
};

// Classifies the verification. `actualMode` is only consulted when
// readOk && readHasPayload. Mirrors the apps' CHANGE_MODE flow, which marks
// anything but a confirmed match as not-confirmed and never repeats the
// change.
ModeChangeOutcome classifyModeChange(KarrDeviceMode requestedMode, bool readOk,
                                     bool readHasPayload, KarrDeviceMode actualMode);

} // namespace karr
