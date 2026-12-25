#include "command_menu.h"

namespace karr {

const char* const kCategories[] = {
    "Status",       "Settings",   "Violations", "Lock & doors", "Mode",
    "Remotes",      "Output tests", "Door learn", "CAN & diag",  "Maintenance",
};
const size_t kCategoryCount = sizeof(kCategories) / sizeof(kCategories[0]);

// The full recovered 49-operation catalog. Each row's command+payload is
// derived from RecoveredWorkflowCatalog.kt; each opcode is an exact
// (name, code) pair from QtCommand.kt. See the task's provenance report for
// the per-row citation (every row below was independently verified against
// both Kotlin sources before this table was written).
//
// SnowMode's payload is SnowMode.kt's MIN_HOURS (1), cited at that row.
const CommandMenuItem kCommandMenu[] = {
    // Status
    {"Status", "State", karr::QtCommand::ReadState, false, false, {}, true},
    {"Status", "Mode", karr::QtCommand::ReadMode, false, false, {}, true},
    {"Status", "Battery", karr::QtCommand::ReadVehicleBatteryVoltage, false, false, {}, true},
    {"Status", "Firmware", karr::QtCommand::ReadFirmwareVersion, false, false, {}, true},
    {"Status", "VIN", karr::QtCommand::ReadVin, false, false, {}, true},
    {"Status", "Serial", karr::QtCommand::ReadSerial, false, false, {}, true},
    // Settings
    {"Settings", "Settings", karr::QtCommand::ReadAllSettings, false, false, {}, true},
    {"Settings", "Setting #", karr::QtCommand::ReadSpecificSetting, false, false, {0x00}, false},
    {"Settings", "Inhibits", karr::QtCommand::ReadViolationInhibit, false, false, {}, true},
    // Violations
    {"Violations", "Violations", karr::QtCommand::ReadViolations, false, false, {}, true},
    {"Violations", "Clear viol", karr::QtCommand::ClearViolations, true, false, {}, true},
    // Lock & doors
    {"Lock & doors", "Lock", karr::QtCommand::LockDoors, true, false, {0x00}, true},
    {"Lock & doors", "Unlock", karr::QtCommand::UnlockDoors, true, false, {0x00}, true},
    {"Lock & doors", "Silent lk", karr::QtCommand::SilentLock, true, false, {0x00}, true},
    {"Lock & doors", "Silent unlk", karr::QtCommand::SilentUnlock, true, false, {0x00}, true},
    {"Lock & doors", "Trunk", karr::QtCommand::VehicleControl, true, false, {0x0A}, true},
    // Mode
    {"Mode", "User", karr::QtCommand::ChangeMode, true, false, {0x02}, false},
    {"Mode", "Valet", karr::QtCommand::ChangeMode, true, false, {0x05}, false},
    {"Mode", "Install", karr::QtCommand::ChangeMode, true, false, {0x00}, false},
    {"Mode", "Dealer", karr::QtCommand::ChangeMode, true, false, {0x01}, false},
    {"Mode", "No sale", karr::QtCommand::ChangeMode, true, false, {0x03}, false},
    {"Mode", "BCA", karr::QtCommand::ChangeMode, true, false, {0x04}, false},
    // Remotes
    {"Remotes", "Read rem", karr::QtCommand::ReadRemotes, false, false, {}, true},
    {"Remotes", "Learn on", karr::QtCommand::RemoteLearn, true, false, {0x01}, true},
    {"Remotes", "Learn off", karr::QtCommand::RemoteLearn, true, false, {0x00}, true},
    {"Remotes", "Clear rem", karr::QtCommand::ClearRemotes, true, false, {}, true},
    {"Remotes", "Test on", karr::QtCommand::RemoteTestMode, true, false, {0x01}, true},
    {"Remotes", "Test off", karr::QtCommand::RemoteTestMode, true, false, {0x00}, true},
    // Output tests
    {"Output tests", "OEM disarm", karr::QtCommand::VehicleControl, true, false, {0x00}, true},
    {"Output tests", "Horn", karr::QtCommand::VehicleControl, true, false, {0x01}, true},
    {"Output tests", "Park lts", karr::QtCommand::VehicleControl, true, false, {0x03}, true},
    {"Output tests", "OEM trig", karr::QtCommand::VehicleControl, true, false, {0x04}, true},
    {"Output tests", "Alarm", karr::QtCommand::VehicleControl, true, false, {0x07}, false},
    {"Output tests", "Immob", karr::QtCommand::VehicleControl, true, true, {0x02}, false},
    {"Output tests", "Bump test", karr::QtCommand::BumpTest, true, false, {0x01}, true},
    // Door learn
    {"Door learn", "Wired drs", karr::QtCommand::LearnDoors, true, false, {0x00}, false},
    {"Door learn", "Trunk lrn", karr::QtCommand::LearnDoors, true, false, {0x01}, false},
    {"Door learn", "Dome fade", karr::QtCommand::LearnDoors, true, false, {0x03}, false},
    {"Door learn", "Arm/disarm", karr::QtCommand::LearnDoors, true, false, {0x04}, false},
    // CAN & diag
    {"CAN & diag", "CAN flag", karr::QtCommand::CanReadFlag, false, false, {}, true},
    {"CAN & diag", "CAN errs", karr::QtCommand::CheckCanErrors, false, false, {}, true},
    {"CAN & diag", "CAN file", karr::QtCommand::CanFilename, false, false, {}, true},
    {"CAN & diag", "CAN ver", karr::QtCommand::CanFileVersion, false, false, {}, true},
    {"CAN & diag", "IO prot", karr::QtCommand::ReadIoProtection, false, false, {}, true},
    {"CAN & diag", "Reset cse", karr::QtCommand::ReadResetCause, false, false, {}, true},
    {"CAN & diag", "Tilt", karr::QtCommand::GetTiltSensitivity, false, false, {}, true},
    {"CAN & diag", "Diag msg", karr::QtCommand::DebugMessage, false, false, {}, true},
    // Maintenance
    {"Maintenance", "Factory rst", karr::QtCommand::ResetToDefault, true, false, {}, true},
    // SnowMode payload: SnowMode.kt's MIN_HOURS (1) -- "const val MIN_HOURS = 1".
    {"Maintenance", "Snow mode", karr::QtCommand::SnowMode, true, false, {0x01}, false},
};
const size_t kCommandMenuCount = sizeof(kCommandMenu) / sizeof(kCommandMenu[0]);

size_t firstSweepableIndex() {
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    if (kCommandMenu[i].sweepable) {
      return i;
    }
  }
  return 0;  // unreachable while any row is sweepable.
}

size_t nextSweepableIndex(size_t from) {
  for (size_t step = 1; step <= kCommandMenuCount; ++step) {
    const size_t candidate = (from + step) % kCommandMenuCount;
    if (kCommandMenu[candidate].sweepable) {
      return candidate;
    }
  }
  return from;
}

size_t sanitizeSweepIndex(size_t index) {
  if (index < kCommandMenuCount && kCommandMenu[index].sweepable) {
    return index;
  }
  return firstSweepableIndex();
}

bool sweepArmNeedsConfirm(const CommandMenuItem& item) { return item.mutating; }

size_t categoryCount() { return kCategoryCount; }

const char* categoryLabel(size_t categoryIndex) {
  if (categoryIndex >= kCategoryCount) {
    return "";
  }
  return kCategories[categoryIndex];
}

namespace {
// True if kCommandMenu[row].category textually matches kCategories[categoryIndex].
// A plain pointer-equality check would be wrong here: kCommandMenu rows
// store their own string literals, which the compiler is not guaranteed to
// fold to the same address as kCategories' literals (even though today's
// typical string-literal pooling often does).
bool rowInCategory(size_t row, size_t categoryIndex) {
  const char* rowCategory = kCommandMenu[row].category;
  const char* wantCategory = categoryLabel(categoryIndex);
  size_t i = 0;
  for (; rowCategory[i] != '\0' && wantCategory[i] != '\0'; ++i) {
    if (rowCategory[i] != wantCategory[i]) {
      return false;
    }
  }
  return rowCategory[i] == '\0' && wantCategory[i] == '\0';
}
}  // namespace

size_t operationCountInCategory(size_t categoryIndex) {
  size_t count = 0;
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    if (rowInCategory(i, categoryIndex)) {
      ++count;
    }
  }
  return count;
}

size_t masterIndexForCategoryOp(size_t categoryIndex, size_t nthInCategory) {
  size_t seen = 0;
  for (size_t i = 0; i < kCommandMenuCount; ++i) {
    if (rowInCategory(i, categoryIndex)) {
      if (seen == nthInCategory) {
        return i;
      }
      ++seen;
    }
  }
  return 0;  // defensive fallback; callers keep nthInCategory in range.
}

}  // namespace karr
