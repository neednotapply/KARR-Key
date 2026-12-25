#ifndef KARR_COMMAND_MENU_H
#define KARR_COMMAND_MENU_H

// Framework-free menu model: the full recovered 49-operation catalog,
// organized into category sub-menus, plus the pure sweepable-nav helpers
// AutoPick/AutoSweep use. Moved out of ui.cpp (which is Arduino/M5Unified/
// NimBLE-dependent and not natively testable) so this table and its
// provenance can be unit-tested on [env:native] (test/test_command_menu/
// test_command_menu.cpp) the same way lib/karr_protocol is.
//
// Framework-free constraint: only <cstdint>/<cstddef>/<vector> plus
// protocol.h -- no Arduino/M5/NimBLE types, so this compiles in the native
// test environment. ui.cpp (Arduino-dependent) consumes this model but is
// not itself part of it.
//
// Every row here is an exact (category, label, command, payload, mutating,
// confirm, sweepable) tuple whose command+payload is derived from
// RecoveredWorkflowCatalog.kt and whose opcode is an exact (name, code)
// pair from QtCommand.kt -- see this file's own header comment history /
// the task's provenance report for the per-row citation.

#include <cstddef>
#include <cstdint>
#include <vector>

#include "protocol.h"

namespace karr {

struct CommandMenuItem {
  const char* category;   // one of kCategories below, exact string.
  const char* label;      // terse, <= ~11 chars for the 135px screen.
  karr::QtCommand command;
  bool mutating;
  bool confirm;           // true => UI requires a confirm screen before sending.
  std::vector<uint8_t> payload;
  bool sweepable;          // AutoPick/AutoSweep eligibility.
};

// Display-order category labels. Exact strings used by kCommandMenu's own
// `category` field.
extern const char* const kCategories[];
extern const size_t kCategoryCount;

// The full 49-operation catalog, in category order. Not constexpr: payload
// is a std::vector<uint8_t>, which isn't a literal type -- see ui.cpp's
// original kCommandMenu doc comment for the same reasoning, carried over
// here unchanged.
extern const CommandMenuItem kCommandMenu[];
extern const size_t kCommandMenuCount;

// ----- sweepable-nav helpers (moved from ui.cpp; operate only on
// kCommandMenu, so they belong in this framework-free model) ---------------

// First row (by index into kCommandMenu) with sweepable == true.
size_t firstSweepableIndex();

// Next sweepable row after `from`, wrapping.
size_t nextSweepableIndex(size_t from);

// Maps any index to a sweepable one (itself if already sweepable, else the
// first sweepable row).
size_t sanitizeSweepIndex(size_t index);

// Whether arming the auto-sweep with `item` as the picked operation must go
// through a one-time pre-arm confirmation first (ui.cpp's new
// ScreenState::SweepArmConfirm) rather than arming immediately. A read
// (mutating == false) is harmless to fire at every unit in range, so this is
// exactly `item.mutating` -- but ui.cpp must call this, not inline
// `item.mutating` itself, so this one function stays the single source of
// truth for the sweep-arm safety gate (see test_command_menu.cpp's
// exhaustive-over-kCommandMenu test, which pins that equivalence).
bool sweepArmNeedsConfirm(const CommandMenuItem& item);

// ----- 2-level category/operation nav helpers -------------------------------

// Number of categories (== kCategoryCount).
size_t categoryCount();

// Display label for category `categoryIndex` (0-based, in display order).
const char* categoryLabel(size_t categoryIndex);

// Number of kCommandMenu rows belonging to category `categoryIndex`.
size_t operationCountInCategory(size_t categoryIndex);

// Maps (categoryIndex, nthInCategory) -- the nth row (0-based) within that
// category, in kCommandMenu's own relative order -- to its absolute index
// into kCommandMenu.
size_t masterIndexForCategoryOp(size_t categoryIndex, size_t nthInCategory);

}  // namespace karr

#endif  // KARR_COMMAND_MENU_H
