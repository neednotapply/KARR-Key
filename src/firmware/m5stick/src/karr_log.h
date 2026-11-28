#ifndef KARR_LOG_H
#define KARR_LOG_H

// PLAN.md section 7: "Add a compile-time-removable logging macro before
// this stage, not after, so it's structurally easy to keep the key entry
// path off of it rather than relying on remembering not to add a stray
// Serial.println near the key bytes." Scoped to the key-handling files
// (key_command.cpp, key_store.cpp) that section's caveat is actually
// about -- ui.cpp/ble_client.cpp's existing debug Serial.printf calls
// (scan/connect progress, never key material) are unaffected; retrofitting
// them to this macro too would be reasonable hygiene but isn't what
// section 7 asked for.
//
// Default ON (KARR_KEY_LOGGING_ENABLED=1) so the normal bench-testing
// workflow still sees "[key] stored ..."/"[key] rejected: ..." lines. To
// build a variant where the key path NEVER writes to Serial at all --
// e.g. for a unit tester who wants to confirm by construction, not just by
// code review, that nothing on this path can reach the wire -- add
// `-DKARR_KEY_LOGGING_ENABLED=0` to platformio.ini's build_flags.
#ifndef KARR_KEY_LOGGING_ENABLED
#define KARR_KEY_LOGGING_ENABLED 1
#endif

#if KARR_KEY_LOGGING_ENABLED
#define KARR_KEY_LOG(...) Serial.printf(__VA_ARGS__)
#else
#define KARR_KEY_LOG(...) \
  do {                    \
  } while (0)
#endif

#endif  // KARR_LOG_H
