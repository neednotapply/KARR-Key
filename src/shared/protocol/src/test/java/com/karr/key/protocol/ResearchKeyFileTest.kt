package com.karr.key.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchKeyFileTest {
    private val customerHex = "00 11 22 33 44 55 66 77 88 99 aa bb cc dd ee ff"
    private val dealerHex = "ff ee dd cc bb aa 99 88 77 66 55 44 33 22 11 00"

    @Test
    fun resolvesBothKeys() {
        val file = ResearchKeyFile.fromEntries(
            listOf("Customer_Key" to customerHex, "Dealer_Key" to dealerHex),
        ).getOrThrow()
        val customer = file.customer!!
        val dealer = file.dealer!!
        assertEquals(0x00.toByte(), customer[0])
        assertEquals(0xFF.toByte(), customer[15])
        assertEquals(0xFF.toByte(), dealer[0])
        assertEquals(0x00.toByte(), dealer[15])
    }

    @Test
    fun matchesLooseKeyNamesCaseInsensitively() {
        val file = ResearchKeyFile.fromEntries(
            listOf("customer-key" to customerHex, "DEALERKEY" to dealerHex),
        ).getOrThrow()
        assertNotNull(file.customer)
        assertNotNull(file.dealer)
    }

    @Test
    fun acceptsOneKeyAndIgnoresUnknownNames() {
        val file = ResearchKeyFile.fromEntries(
            listOf("note" to "ignored", "dealer_key" to dealerHex),
        ).getOrThrow()
        assertNull(file.customer)
        assertNotNull(file.dealer)
    }

    @Test
    fun ignoresUnknownNameEvenWithNonStringValue() {
        // A non-matching name is skipped before its value is examined, so a null (non-string)
        // value on an unrelated key does not fail the parse.
        val file = ResearchKeyFile.fromEntries(
            listOf("count" to null, "customer_key" to customerHex),
        ).getOrThrow()
        assertNotNull(file.customer)
    }

    @Test
    fun rejectsMatchedNameWithNonStringValue() {
        val result = ResearchKeyFile.fromEntries(listOf("Customer_Key" to null))
        assertTrue(result.isFailure)
        assertTrue(
            result.exceptionOrNull()!!.message!!.contains("must be a hex string"),
        )
    }

    @Test
    fun rejectsShortHex() {
        assertTrue(ResearchKeyFile.fromEntries(listOf("Customer_Key" to "00 11")).isFailure)
    }

    @Test
    fun rejectsWhenNoKeyPresent() {
        assertTrue(ResearchKeyFile.fromEntries(emptyList()).isFailure)
        assertTrue(ResearchKeyFile.fromEntries(listOf("something" to "else")).isFailure)
    }

    @Test
    fun lastValueWinsForRepeatedSlot() {
        val file = ResearchKeyFile.fromEntries(
            listOf("Customer_Key" to customerHex, "customerkey" to dealerHex),
        ).getOrThrow()
        // The second entry replaces the first; the earlier array is wiped, not leaked.
        assertArrayEquals(
            ResearchKeyEncoding.parseLegacyHex(dealerHex).getOrThrow(),
            file.customer,
        )
    }

    @Test
    fun wipeZeroesKeyMaterial() {
        val file = ResearchKeyFile.fromEntries(
            listOf("Customer_Key" to customerHex, "Dealer_Key" to dealerHex),
        ).getOrThrow()
        file.wipe()
        assertArrayEquals(ByteArray(16), file.customer)
        assertArrayEquals(ByteArray(16), file.dealer)
    }
}
