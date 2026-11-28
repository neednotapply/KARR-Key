#ifndef KARR_KEY_COMMAND_H
#define KARR_KEY_COMMAND_H

// Stage 4 (PLAN.md section 7, pulled forward in minimal form). Reads
// Serial lines, non-blockingly, recognizing two commands and storing
// whatever they provide via KeyStore (key_store.h):
//   KEY <CUSTOMER|DEALER> <hex>   -- one key, typed by hand.
//   KEYFILE <json>                -- the real app's own key-delivery
//                                    file format, pasted as one line:
//                                    {"Customer_Key": "<hex>",
//                                     "Dealer_Key": "<hex>"}, either
//                                    field optional. Added after
//                                    real-hardware testing showed the
//                                    user has keys in that format, not as
//                                    bare hex -- see key_store_naming.h's
//                                    header comment for the full story.
// Call poll() every loop() iteration -- main.cpp already polls
// Ui::update() on the same ~10ms cadence; this must not block that
// cadence, so poll() only ever drains whatever bytes are ALREADY
// buffered in Serial::available() and returns, never waiting for more to
// arrive.

namespace KeyCommand {

// Drains currently-buffered Serial bytes into a line buffer; on a
// complete line (terminated by '\n', with an optional trailing '\r'
// trimmed), parses and stores a KEY/KEYFILE command, printing a
// confirmation or error to Serial. Never prints a key's actual bytes, in
// either the success or error path (PLAN.md section 7's non-negotiable
// security rule; see key_command.cpp).
void poll();

}  // namespace KeyCommand

#endif  // KARR_KEY_COMMAND_H
