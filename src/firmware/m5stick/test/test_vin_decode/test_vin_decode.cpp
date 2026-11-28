// Native tests for src/vin_decode.* (offline model-year + manufacturer decode).

#include <unity.h>

#include <string>

#include "vin_decode.h"

using karr::decodeVinManufacturer;
using karr::decodeVinModelYear;
using karr::decodeVinSummary;

void setUp(void) {}
void tearDown(void) {}

void test_year_first_cycle_when_position7_is_digit(void) {
  // 1HGCM82633A004352: pos7 '2' (digit), year code '3' => 2003.
  TEST_ASSERT_EQUAL_STRING("2003", decodeVinModelYear("1HGCM82633A004352").c_str());
  // Year code 'A' with a digit pos7 => 1980.
  TEST_ASSERT_EQUAL_STRING("1980", decodeVinModelYear("1HGCM8263AA004352").c_str());
}

void test_year_second_cycle_when_position7_is_letter(void) {
  // JTDKN3DU0A0123456: pos7 'D' (letter), year code 'A' => 2010.
  TEST_ASSERT_EQUAL_STRING("2010", decodeVinModelYear("JTDKN3DU0A0123456").c_str());
  // 5YJSA1E26FF000000: pos7 'E', year code 'F' => 2015.
  TEST_ASSERT_EQUAL_STRING("2015", decodeVinModelYear("5YJSA1E26FF000000").c_str());
  // Year code '9' with a letter pos7 => 2039.
  TEST_ASSERT_EQUAL_STRING("2039", decodeVinModelYear("5YJSA1E2699000000").c_str());
}

void test_year_digit_codes_map_across_cycles(void) {
  TEST_ASSERT_EQUAL_STRING("2001", decodeVinModelYear("1HGCM82611A004352").c_str());
  TEST_ASSERT_EQUAL_STRING("2031", decodeVinModelYear("1HGCM8E611A004352").c_str());
  TEST_ASSERT_EQUAL_STRING("2009", decodeVinModelYear("1HGCM82619A004352").c_str());
}

void test_year_invalid_codes_are_empty(void) {
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("1HGCM8263IA004352").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("1HGCM8263OA004352").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("1HGCM8263QA004352").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("1HGCM8263UA004352").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("1HGCM8263ZA004352").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("1HGCM82630A004352").c_str());
}

void test_non_17_char_input_is_empty(void) {
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinModelYear("1HGCM82633A00435").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinManufacturer("1HGCM82633A0043522").c_str());
  TEST_ASSERT_EQUAL_STRING("", decodeVinSummary("1HG").c_str());
}

void test_manufacturer_known_wmis(void) {
  TEST_ASSERT_EQUAL_STRING("Honda", decodeVinManufacturer("1HGCM82633A004352").c_str());
  TEST_ASSERT_EQUAL_STRING("Tesla", decodeVinManufacturer("5YJSA1E26FF000000").c_str());
  // 2-char fallback: 4T => Toyota.
  TEST_ASSERT_EQUAL_STRING("Toyota", decodeVinManufacturer("4T1BF1FK5FU123456").c_str());
  // 3-char entry beats the 2-char one: JTH => Lexus (not JT => Toyota).
  TEST_ASSERT_EQUAL_STRING("Lexus", decodeVinManufacturer("JTHBJ46G9B2123456").c_str());
  // Case-insensitive WMI.
  TEST_ASSERT_EQUAL_STRING("Honda", decodeVinManufacturer("1hgcm82633a004352").c_str());
}

void test_unknown_wmi_has_year_but_no_make(void) {
  const std::string vin = "9XXAB1C23DE456789";
  TEST_ASSERT_EQUAL_STRING("", decodeVinManufacturer(vin).c_str());
  TEST_ASSERT_EQUAL_STRING("2013", decodeVinModelYear(vin).c_str());
  TEST_ASSERT_EQUAL_STRING("2013", decodeVinSummary(vin).c_str());
}

void test_summary_combines_year_and_make(void) {
  TEST_ASSERT_EQUAL_STRING("2015 Toyota", decodeVinSummary("4T1BF1FK5FU123456").c_str());
  TEST_ASSERT_EQUAL_STRING("2003 Honda", decodeVinSummary("1HGCM82633A004352").c_str());
  // Make known, year undecodable ('I' year code): make only.
  TEST_ASSERT_EQUAL_STRING("Honda", decodeVinSummary("1HGCM8263IA004352").c_str());
  // Both undecodable (unknown WMI + 'I' year code).
  TEST_ASSERT_EQUAL_STRING("", decodeVinSummary("9XXAB1C23IE456789").c_str());
}

int main(int argc, char** argv) {
  (void)argc;
  (void)argv;
  UNITY_BEGIN();
  RUN_TEST(test_year_first_cycle_when_position7_is_digit);
  RUN_TEST(test_year_second_cycle_when_position7_is_letter);
  RUN_TEST(test_year_digit_codes_map_across_cycles);
  RUN_TEST(test_year_invalid_codes_are_empty);
  RUN_TEST(test_non_17_char_input_is_empty);
  RUN_TEST(test_manufacturer_known_wmis);
  RUN_TEST(test_unknown_wmi_has_year_but_no_make);
  RUN_TEST(test_summary_combines_year_and_make);
  return UNITY_END();
}
