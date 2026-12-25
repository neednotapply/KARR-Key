#include "mode_change.h"

namespace karr {

ModeChangeOutcome classifyModeChange(KarrDeviceMode requestedMode, bool readOk,
                                     bool readHasPayload, KarrDeviceMode actualMode) {
  if (!readOk) return ModeChangeOutcome::Unverified;
  if (!readHasPayload) return ModeChangeOutcome::NoModeByte;
  return actualMode == requestedMode ? ModeChangeOutcome::Confirmed
                                     : ModeChangeOutcome::Mismatch;
}

} // namespace karr
