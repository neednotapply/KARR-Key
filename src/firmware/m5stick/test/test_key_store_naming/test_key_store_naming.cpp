// PlatformIO Unity test for the key-store naming/parsing helpers (PLAN.md
// section 7, pulled forward in minimal form -- see
// src/key_store_naming.h). Runs on [env:native] -- no hardware needed.
// Own test/<name> subdirectory, same reason test_ble_classify and
// test_protocol are split: this installed PlatformIO version needs each
// Unity suite in its own directory to avoid colliding main()/setUp()/
// tearDown() at link time.
//
// REWRITTEN after real-hardware testing surfaced an architecture mismatch
// (serial-keyed storage, which the real app never does -- see
// key_store_naming.h's header comment for the full account). Every test
// below targets the REVISED grammar (`KEY <CUSTOMER|DEALER> <hex>`, plus
// the new `KEYFILE <json>`), not the old serial-keyed one.

#include <unity.h>

#include <string>
#include <vector>

#include "key_store_naming.h"

using karr::DeviceKeyPurpose;
using karr::ParsedKeyCommand;
using karr::ParsedKeyFileCommand;

void setUp(void) {}
void tearDown(void) {}

const char* const kKeyHexA = "000102030405060708090a0b0c0d0e0f";
const char* const kKeyHexB = "0f0e0d0c0b0a09080706050403020100";
const std::vector<std::uint8_t> kKeyBytesA = {0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
                                               0x08, 0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f};
const std::vector<std::uint8_t> kKeyBytesB = {0x0f, 0x0e, 0x0d, 0x0c, 0x0b, 0x0a, 0x09, 0x08,
                                               0x07, 0x06, 0x05, 0x04, 0x03, 0x02, 0x01, 0x00};

// ---- purposeStorageKey() ----

void test_purpose_storage_key_differs_by_purpose(void) {
  TEST_ASSERT_EQUAL_STRING("customer_key", karr::purposeStorageKey(DeviceKeyPurpose::Customer));
  TEST_ASSERT_EQUAL_STRING("dealer_key", karr::purposeStorageKey(DeviceKeyPurpose::Dealer));
}

// ---- parseLenientHex() ----

void test_parse_lenient_hex_plain(void) {
  const karr::LenientHexResult result = karr::parseLenientHex(kKeyHexA, "the key");
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesA.data(), result.keyBytes.data(), 16);
}

void test_parse_lenient_hex_strips_colons(void) {
  const karr::LenientHexResult result =
      karr::parseLenientHex("00:01:02:03:04:05:06:07:08:09:0a:0b:0c:0d:0e:0f", "the key");
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesA.data(), result.keyBytes.data(), 16);
}

void test_parse_lenient_hex_strips_dashes_and_whitespace(void) {
  const karr::LenientHexResult result =
      karr::parseLenientHex("0001 0203-0405 0607 0809-0a0b 0c0d 0e0f", "the key");
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesA.data(), result.keyBytes.data(), 16);
}

void test_parse_lenient_hex_wrong_length_rejected(void) {
  const karr::LenientHexResult result = karr::parseLenientHex("0001020304", "the key");
  TEST_ASSERT_FALSE(result.ok);
  TEST_ASSERT_TRUE(result.error.find("0001020304") == std::string::npos);
}

void test_parse_lenient_hex_non_hex_rejected(void) {
  const karr::LenientHexResult result =
      karr::parseLenientHex("zz0102030405060708090a0b0c0d0e0f", "the key");
  TEST_ASSERT_FALSE(result.ok);
}

void test_parse_lenient_hex_error_names_field_not_value(void) {
  const karr::LenientHexResult result = karr::parseLenientHex("not-hex-at-all!!", "Customer_Key");
  TEST_ASSERT_FALSE(result.ok);
  TEST_ASSERT_TRUE(result.error.find("Customer_Key") != std::string::npos);
}

// ---- parseKeyCommand(): KEY <CUSTOMER|DEALER> <hex> ----

void test_parse_key_command_happy_path_dealer(void) {
  const ParsedKeyCommand result = karr::parseKeyCommand(std::string("KEY DEALER ") + kKeyHexA);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_EQUAL(static_cast<int>(DeviceKeyPurpose::Dealer), static_cast<int>(result.purpose));
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesA.data(), result.keyBytes.data(), 16);
}

void test_parse_key_command_happy_path_customer_case_insensitive(void) {
  const ParsedKeyCommand result = karr::parseKeyCommand(std::string("KEY customer ") + kKeyHexB);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_EQUAL(static_cast<int>(DeviceKeyPurpose::Customer),
                     static_cast<int>(result.purpose));
}

void test_parse_key_command_wrong_leading_word_rejected(void) {
  const ParsedKeyCommand result = karr::parseKeyCommand(std::string("SET DEALER ") + kKeyHexA);
  TEST_ASSERT_FALSE(result.ok);
}

// No serial argument exists in the revised grammar at all -- a line with
// one extra token (what used to be the serial) is simply the wrong token
// count now, not a "serial" to classify.
void test_parse_key_command_old_serial_shaped_line_rejected(void) {
  const ParsedKeyCommand result =
      karr::parseKeyCommand(std::string("KEY DR 12345678 DEALER ") + kKeyHexA);
  TEST_ASSERT_FALSE(result.ok);
}

void test_parse_key_command_too_few_tokens_rejected(void) {
  const ParsedKeyCommand result = karr::parseKeyCommand("KEY DEALER");
  TEST_ASSERT_FALSE(result.ok);
}

void test_parse_key_command_bad_purpose_word_rejected(void) {
  const ParsedKeyCommand result = karr::parseKeyCommand(std::string("KEY OWNER ") + kKeyHexA);
  TEST_ASSERT_FALSE(result.ok);
  TEST_ASSERT_TRUE(result.error.find("CUSTOMER") != std::string::npos ||
                    result.error.find("DEALER") != std::string::npos);
}

void test_parse_key_command_short_hex_rejected(void) {
  const ParsedKeyCommand result = karr::parseKeyCommand("KEY DEALER 0001020304");
  TEST_ASSERT_FALSE(result.ok);
}

void test_parse_key_command_non_hex_characters_rejected(void) {
  const ParsedKeyCommand result =
      karr::parseKeyCommand("KEY DEALER zz0102030405060708090a0b0c0d0e0f");
  TEST_ASSERT_FALSE(result.ok);
}

// Hex tolerant of the same separators parseLenientHex() accepts.
void test_parse_key_command_accepts_colon_separated_hex(void) {
  const ParsedKeyCommand result = karr::parseKeyCommand(
      "KEY DEALER 00:01:02:03:04:05:06:07:08:09:0a:0b:0c:0d:0e:0f");
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesA.data(), result.keyBytes.data(), 16);
}

// Error messages must never contain the (even if malformed) key bytes.
void test_parse_key_command_error_never_echoes_key_bytes(void) {
  const std::string suspiciousHex = "deadbeefdeadbeefdeadbeefdeadbee0";  // 32 chars, decodes fine
  const ParsedKeyCommand badPurpose = karr::parseKeyCommand("KEY OWNER " + suspiciousHex);
  TEST_ASSERT_FALSE(badPurpose.ok);
  TEST_ASSERT_TRUE(badPurpose.error.find("deadbeef") == std::string::npos);
  TEST_ASSERT_TRUE(badPurpose.error.find("OWNER") == std::string::npos);
}

// ---- parseKeyFileCommand(): the real app's own {"Customer_Key": "...",
// "Dealer_Key": "..."} format (ResearchKeyFile.kt) ----

void test_parse_key_file_both_keys(void) {
  const std::string json =
      "{\"Customer_Key\": \"" + std::string(kKeyHexA) + "\", \"Dealer_Key\": \"" + kKeyHexB + "\"}";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_TRUE(result.hasCustomer);
  TEST_ASSERT_TRUE(result.hasDealer);
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesA.data(), result.customerKey.data(), 16);
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesB.data(), result.dealerKey.data(), 16);
}

void test_parse_key_file_customer_only(void) {
  const std::string json = "{\"Customer_Key\": \"" + std::string(kKeyHexA) + "\"}";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_TRUE(result.hasCustomer);
  TEST_ASSERT_FALSE(result.hasDealer);
}

void test_parse_key_file_dealer_only(void) {
  const std::string json = "{\"Dealer_Key\": \"" + std::string(kKeyHexB) + "\"}";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_FALSE(result.hasCustomer);
  TEST_ASSERT_TRUE(result.hasDealer);
}

// Key name matching is case-insensitive and ignores non-letter characters
// (ResearchKeyFile.parse()'s own rule: "Customer_Key", "customerkey",
// "CUSTOMER-KEY", "Customer Key" all match).
void test_parse_key_file_key_name_matching_is_lenient(void) {
  const std::string json = "{\"customerkey\": \"" + std::string(kKeyHexA) + "\"}";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_TRUE(result.hasCustomer);
}

void test_parse_key_file_unrecognized_field_ignored(void) {
  const std::string json =
      "{\"Note\": \"exported today\", \"Dealer_Key\": \"" + std::string(kKeyHexB) + "\"}";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_TRUE(result.hasDealer);
  TEST_ASSERT_FALSE(result.hasCustomer);
}

void test_parse_key_file_not_json_rejected(void) {
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand("not json at all");
  TEST_ASSERT_FALSE(result.ok);
}

void test_parse_key_file_no_keys_rejected(void) {
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand("{\"Note\": \"nothing useful\"}");
  TEST_ASSERT_FALSE(result.ok);
}

void test_parse_key_file_bad_hex_value_rejected_without_echo(void) {
  const ParsedKeyFileCommand result =
      karr::parseKeyFileCommand("{\"Customer_Key\": \"not-a-real-key\"}");
  TEST_ASSERT_FALSE(result.ok);
  TEST_ASSERT_TRUE(result.error.find("not-a-real-key") == std::string::npos);
}

// Colon/whitespace tolerance applies to JSON-embedded hex too, same
// parseLenientHex() both commands share.
void test_parse_key_file_tolerates_colon_separated_hex(void) {
  const std::string json = "{\"Dealer_Key\": \"0f:0e:0d:0c:0b:0a:09:08:07:06:05:04:03:02:01:00\"}";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_EQUAL_UINT8_ARRAY(kKeyBytesB.data(), result.dealerKey.data(), 16);
}

void test_parse_key_file_strips_leading_bom(void) {
  const std::string json =
      "\xEF\xBB\xBF{\"Dealer_Key\": \"" + std::string(kKeyHexB) + "\"}";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_TRUE(result.hasDealer);
}

void test_parse_key_file_whitespace_around_braces_tolerated(void) {
  const std::string json =
      "  {  \"Dealer_Key\"   :   \"" + std::string(kKeyHexB) + "\"   }  ";
  const ParsedKeyFileCommand result = karr::parseKeyFileCommand(json);
  TEST_ASSERT_TRUE(result.ok);
  TEST_ASSERT_TRUE(result.hasDealer);
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_purpose_storage_key_differs_by_purpose);
  RUN_TEST(test_parse_lenient_hex_plain);
  RUN_TEST(test_parse_lenient_hex_strips_colons);
  RUN_TEST(test_parse_lenient_hex_strips_dashes_and_whitespace);
  RUN_TEST(test_parse_lenient_hex_wrong_length_rejected);
  RUN_TEST(test_parse_lenient_hex_non_hex_rejected);
  RUN_TEST(test_parse_lenient_hex_error_names_field_not_value);
  RUN_TEST(test_parse_key_command_happy_path_dealer);
  RUN_TEST(test_parse_key_command_happy_path_customer_case_insensitive);
  RUN_TEST(test_parse_key_command_wrong_leading_word_rejected);
  RUN_TEST(test_parse_key_command_old_serial_shaped_line_rejected);
  RUN_TEST(test_parse_key_command_too_few_tokens_rejected);
  RUN_TEST(test_parse_key_command_bad_purpose_word_rejected);
  RUN_TEST(test_parse_key_command_short_hex_rejected);
  RUN_TEST(test_parse_key_command_non_hex_characters_rejected);
  RUN_TEST(test_parse_key_command_accepts_colon_separated_hex);
  RUN_TEST(test_parse_key_command_error_never_echoes_key_bytes);
  RUN_TEST(test_parse_key_file_both_keys);
  RUN_TEST(test_parse_key_file_customer_only);
  RUN_TEST(test_parse_key_file_dealer_only);
  RUN_TEST(test_parse_key_file_key_name_matching_is_lenient);
  RUN_TEST(test_parse_key_file_unrecognized_field_ignored);
  RUN_TEST(test_parse_key_file_not_json_rejected);
  RUN_TEST(test_parse_key_file_no_keys_rejected);
  RUN_TEST(test_parse_key_file_bad_hex_value_rejected_without_echo);
  RUN_TEST(test_parse_key_file_tolerates_colon_separated_hex);
  RUN_TEST(test_parse_key_file_strips_leading_bom);
  RUN_TEST(test_parse_key_file_whitespace_around_braces_tolerated);
  return UNITY_END();
}
