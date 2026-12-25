// Native tests for src/log_redact.* (MAC masking for Serial logs).

#include <unity.h>

#include <string>

#include "log_redact.h"

using karr::redactMacForLog;

void setUp(void) {}
void tearDown(void) {}

static void assertRedacts(const std::string& in, const std::string& want) {
  TEST_ASSERT_EQUAL_STRING(want.c_str(), redactMacForLog(in).c_str());
}

// A bare lowercase MAC keeps only its final octet.
void test_bare_mac_masked(void) {
  assertRedacts("a1:b2:c3:d4:e5:f6", "**:**:**:**:**:f6");
}

// Masking is case-preserving on the surviving octet and case-insensitive on
// the hex it matches.
void test_uppercase_mac_masked(void) {
  assertRedacts("A1:B2:C3:D4:E5:F6", "**:**:**:**:**:F6");
}

// The sweep result form is "<label>: <detail>", so a MAC label is immediately
// followed by a colon -- it must still be masked.
void test_mac_followed_by_colon_separator(void) {
  assertRedacts("a1:b2:c3:d4:e5:f6: Timeout", "**:**:**:**:**:f6: Timeout");
  assertRedacts("a1:b2:c3:d4:e5:f6: Lock OK", "**:**:**:**:**:f6: Lock OK");
}

// A MAC embedded mid-sentence (the connect / sweep log forms) is masked in
// place and the surrounding text is preserved.
void test_mac_embedded_in_text(void) {
  assertRedacts("connecting to a1:b2:c3:d4:e5:f6 now",
                "connecting to **:**:**:**:**:f6 now");
  assertRedacts("Sweep -> a1:b2:c3:d4:e5:f6", "Sweep -> **:**:**:**:**:f6");
}

// An advertised-name label (no MAC) passes through untouched.
void test_name_label_unchanged(void) {
  assertRedacts("KARR-DR1", "KARR-DR1");
  assertRedacts("KARR-DR1: Read mode OK", "KARR-DR1: Read mode OK");
}

// Colons that are not part of a MAC must not trigger masking.
void test_non_mac_colons_unchanged(void) {
  assertRedacts("mode=User: ok", "mode=User: ok");
  assertRedacts("ab:cd", "ab:cd");
  assertRedacts("", "");
}

// A 17-char window that is really the tail/head of a longer hex run is not a
// MAC and is left alone.
void test_longer_hex_run_not_masked(void) {
  assertRedacts("a1:b2:c3:d4:e5:f6f", "a1:b2:c3:d4:e5:f6f");
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_bare_mac_masked);
  RUN_TEST(test_uppercase_mac_masked);
  RUN_TEST(test_mac_followed_by_colon_separator);
  RUN_TEST(test_mac_embedded_in_text);
  RUN_TEST(test_name_label_unchanged);
  RUN_TEST(test_non_mac_colons_unchanged);
  RUN_TEST(test_longer_hex_run_not_masked);
  return UNITY_END();
}
