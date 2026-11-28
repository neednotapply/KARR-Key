#include <Arduino.h>

#include "ble_client.h"
#include "key_command.h"
#include "ui.h"

// Stage 1 (PLAN.md §11.1): bootable skeleton.
// Stage 3 (PLAN.md §11 step 3): wires in BleClient's scan/classify
// (ble_client.h/.cpp, ble_classify.h/.cpp) -- scan + classify + scrollable
// list only, no connect yet (that's stage 4, PLAN.md §6 item 3 onward).
// Stage 4 (PLAN.md §11 step 4 / §6 items 3-5 / §7 pulled forward): adds
// KeyCommand::poll() below for the `KEY ...` serial provisioning command
// (key_command.h/.cpp, key_store.h/.cpp) -- connect/auth itself is driven
// from ui.cpp's button handling (Ui::update()), not from here.
//
// Post-stage-6 update (user request, after real-hardware testing):
// karr::BleClient::startScan() no longer runs unconditionally here --
// scanning used to start the instant setup() finished, before the user
// ever saw or asked for it. Ui::begin() now leaves the UI on a new idle
// screen (ScreenState::Idle, ui.cpp) and Ui::update() itself calls
// startScan() on the user's first Button A press -- see that state's own
// declaration comment in ui.cpp for the full picture, including why this
// is only a gate on the very first scan after boot and doesn't touch any
// later disconnect's existing auto-resume-scanning behavior.
// karr::BleClient::begin() still runs unconditionally, unchanged -- it
// only initializes NimBLEDevice and installs the scan callback (see
// ble_client.h), it does not itself start the radio scanning that was
// moved above.

void setup() {
  Serial.begin(115200);
  delay(500);

  Ui::begin();

  karr::BleClient::begin();

  Serial.println("KARR M5StickC Plus firmware booting");
}

void loop() {
  Ui::update();
  // Non-blocking: only drains bytes already buffered in Serial, so this
  // keeps the same ~10ms loop() cadence Ui::update() relies on (see
  // key_command.h's header comment).
  KeyCommand::poll();
  delay(10);
}
